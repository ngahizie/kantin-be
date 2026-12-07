package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.dto.laporan.BarisBarangMasuk;
import com.asqi.scholia_kantin_be.dto.laporan.BarisKerugianStok;
import com.asqi.scholia_kantin_be.dto.laporan.BarisStok;
import com.asqi.scholia_kantin_be.dto.laporan.KartuStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.MutasiStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanKerugianStok;
import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.helper.JamKantin;
import com.asqi.scholia_kantin_be.helper.UkuranHalaman;
import com.asqi.scholia_kantin_be.model.KategoriMenu;
import com.asqi.scholia_kantin_be.model.Menu;
import com.asqi.scholia_kantin_be.model.RiwayatStok;
import com.asqi.scholia_kantin_be.repository.katalog.KategoriMenuRepository;
import com.asqi.scholia_kantin_be.repository.katalog.MenuRepository;
import com.asqi.scholia_kantin_be.repository.stok.RiwayatStokRepository;
import com.asqi.scholia_kantin_be.repository.stok.RiwayatStokSpesifikasi;
import com.asqi.scholia_kantin_be.repository.stok.StokRepository;
import com.asqi.scholia_kantin_be.repository.projection.AgregatKerugianStok;
import com.asqi.scholia_kantin_be.repository.projection.BarisStokLaporan;
import com.asqi.scholia_kantin_be.service.stok.HppService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Laporan stok (PRD §9.5): posisi stok + nilai persediaan, kerugian stok,
 * ringkasan kerugian, barang masuk, dan kartu stok per item.
 *
 * <p>Semua query tenant-scoped dan baca-saja. Nama, kategori, dan stok minimum
 * dibaca dari katalog menu (PRD §7.1) — <code>stok.stok_minimum</code> tidak
 * disinkron dari menu sehingga tidak dipakai sebagai sumber kebenaran.
 */
@Service
@RequiredArgsConstructor
public class LaporanStokService {

    /** Batas maksimum baris kartu stok yang diterima dari klien. */
    private static final int MAKS_KARTU_STOK = 500;

    /** Jumlah baris kartu stok bila klien tidak mengirim/mengirim batas tak wajar. */
    private static final int BATAS_KARTU_STOK_DEFAULT = 200;

    /**
     * Ukuran halaman saat ekspor menjelajah <b>seluruh</b> kartu stok.
     *
     * <p>Ekspor tidak boleh memakai batas klien ({@link #MAKS_KARTU_STOK}) karena
     * berkas audit harus memuat semua mutasi, bukan 500 terbaru (issue #487).
     */
    private static final int UKURAN_HALAMAN_EKSPOR_KARTU_STOK = 500;

    /**
     * Jenis mutasi yang dihitung sebagai kerugian stok (PRD §9.5, #391):
     * opname keluar &amp; barang rusak.
     */
    private static final Set<JenisMutasiStok> JENIS_KERUGIAN =
            EnumSet.of(JenisMutasiStok.OPNAME_KELUAR, JenisMutasiStok.BARANG_RUSAK);

    private final RiwayatStokRepository mutasiStokRepo;
    private final StokRepository stokCacheRepo;
    private final MenuRepository menuRepo;
    private final KategoriMenuRepository kategoriRepo;
    private final HppService hppService;
    private final JamKantin jam;

    /**
     * Posisi stok sekarang + nilai persediaan (stok × HPP) untuk semua menu.
     *
     * @param sekolahId    tenant pemanggil
     * @param hanyaMenipis bila {@code true}, hanya baris dengan stok ≤ minimum
     * @return satu halaman baris stok (≤ {@code ukuran}) untuk menu yang punya
     *         cache stok di sekolah ini, beserta total baris untuk metadata
     */
    @Transactional(readOnly = true)
    public Page<BarisStok> laporanStok(Long sekolahId, boolean hanyaMenipis, int halaman, int ukuran) {
        // Issue #375: dulu seluruh menu + seluruh baris stok_cache tenant dimuat ke
        // memori lalu difilter di Java (uncapped result set → risiko heap exhaustion).
        // Sekarang paginasi dilakukan di database dan ukuran halaman divalidasi:
        // di luar rentang → 400, bukan di-clamp diam-diam (PRD §6.2, issue #257).
        int ukuranAman = UkuranHalaman.validasi(ukuran, UkuranHalaman.UKURAN_MAKS);
        int halamanAman = Math.max(0, halaman);
        return stokCacheRepo
                .halamanLaporanStok(sekolahId, hanyaMenipis, PageRequest.of(halamanAman, ukuranAman))
                .map(this::keBarisStok);
    }

    /** Proyeksi query → DTO kontrak FE (alias {@code namaMenu}/{@code stokBerjalan}, issue #98). */
    private BarisStok keBarisStok(BarisStokLaporan r) {
        int stok = r.getStok() == null ? 0 : r.getStok();
        int stokMinimum = r.getStokMinimum() == null ? 0 : r.getStokMinimum();
        Long hpp = r.getHpp();
        return new BarisStok(r.getMenuId(), r.getNama(), r.getKategoriId(), stok, stokMinimum, hpp,
                hppService.nilaiPersediaan(stok, hpp), stok <= stokMinimum,
                r.getNama(), stok, r.getKodeBarcode());
    }

    /**
     * Kerugian stok: opname keluar &amp; barang rusak pada periode (PRD §9.5).
     *
     * <p><b>SEC-03 (issue #391):</b> daftar dibatasi per halaman di database —
     * dulu satu periode penuh dimuat ke memori JVM tanpa batas atas. Ukuran di
     * luar rentang {@code 1..200} → 400 (PRD §6.2, pola sama dengan laporan
     * stok #375), bukan di-clamp diam-diam.
     *
     * @param halaman indeks halaman (0-based); negatif dinormalkan ke 0
     * @param ukuran  jumlah baris per halaman (1..{@link UkuranHalaman#UKURAN_MAKS})
     * @return satu halaman baris kerugian + total baris untuk metadata
     */
    @Transactional(readOnly = true)
    public Page<BarisKerugianStok> kerugianStok(Long sekolahId, LocalDate tanggal,
                                                OffsetDateTime dari, OffsetDateTime sampai,
                                                int halaman, int ukuran) {
        int ukuranAman = UkuranHalaman.validasi(ukuran, UkuranHalaman.UKURAN_MAKS);
        int halamanAman = Math.max(0, halaman);
        OffsetDateTime[] r = LaporanHelper.rentang(jam, tanggal, dari, sampai);

        Page<RiwayatStok> mutasi = mutasiStokRepo.kerugianRentang(sekolahId, JENIS_KERUGIAN,
                r[0], r[1], PageRequest.of(halamanAman, ukuranAman));

        // Nama menu & kategori diambil sekali per halaman (≤ 200 id) — bukan per baris.
        Map<Long, Menu> menuMap = petaMenu(sekolahId, mutasi.getContent());
        Map<Long, String> kategoriMap = petaKategori(sekolahId, menuMap.values());
        return mutasi.map(m -> keBarisKerugian(m, menuMap, kategoriMap));
    }

    /** Peta {@code menuId → menu} tenant-scoped untuk baris satu halaman. */
    private Map<Long, Menu> petaMenu(Long sekolahId, List<RiwayatStok> mutasi) {
        if (mutasi.isEmpty()) {
            return Map.of();
        }
        Set<Long> menuIds = mutasi.stream().map(RiwayatStok::getMenuId).collect(Collectors.toSet());
        return menuRepo.findAllById(menuIds).stream()
                .filter(m -> m.getSekolahId().equals(sekolahId))
                .collect(Collectors.toMap(Menu::getId, m -> m, (a, b) -> a));
    }

    /** Peta {@code kategoriId → nama} tenant-scoped untuk menu satu halaman. */
    private Map<Long, String> petaKategori(Long sekolahId, Collection<Menu> menus) {
        Set<Long> kategoriIds = menus.stream()
                .map(Menu::getKategoriId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (kategoriIds.isEmpty()) {
            return Map.of();
        }
        return kategoriRepo.findAllById(kategoriIds).stream()
                .filter(k -> k.getSekolahId().equals(sekolahId))
                .collect(Collectors.toMap(KategoriMenu::getId, KategoriMenu::getNama, (a, b) -> a));
    }

    /** Satu baris mutasi → DTO kontrak FE (nama menu/kategori dipetakan, fallback aman). */
    private BarisKerugianStok keBarisKerugian(RiwayatStok m, Map<Long, Menu> menuMap,
                                              Map<Long, String> kategoriMap) {
        Menu menu = menuMap.get(m.getMenuId());
        String namaMenu = menu != null ? menu.getNama() : "Menu #" + m.getMenuId();
        String kategoriNama = (menu != null && menu.getKategoriId() != null)
                ? kategoriMap.getOrDefault(menu.getKategoriId(), "Umum")
                : "Umum";
        long hpp = m.getHppSnapshot() != null ? m.getHppSnapshot() : 0L;
        long totalNilai = m.getQty() * hpp;
        String petugas = m.getAktorNama() != null ? m.getAktorNama() : "Petugas";

        return new BarisKerugianStok(
                m.getId(),
                m.getWaktu(),
                m.getMenuId(),
                namaMenu,
                kategoriNama,
                m.getJenis().name(),
                m.getQty(),
                hpp,
                totalNilai,
                m.getAlasan() != null ? m.getAlasan() : "-",
                m.getReferensiId() != null ? m.getReferensiId() : "-",
                petugas);
    }

    /**
     * Ringkasan kerugian stok pada periode yang sama dengan endpoint daftar (#226).
     *
     * <p><b>SEC-03 (issue #391):</b> dihitung lewat <b>agregasi SQL</b>
     * ({@code SUM(qty)}, {@code SUM(qty × hpp_snapshot)}, {@code COUNT}) — dulu
     * memanggil ulang daftar penuh lalu menjumlahkan di memori, sehingga satu
     * permintaan ringkasan (dipanggil paralel dengan daftar oleh FE) menggandakan
     * beban pemuatan entitas.
     *
     * @return total kerugian &amp; qty, dipecah opname keluar vs barang rusak
     */
    @Transactional(readOnly = true)
    public RingkasanKerugianStok ringkasanKerugianStok(Long sekolahId, LocalDate tanggal,
                                                       OffsetDateTime dari, OffsetDateTime sampai) {
        OffsetDateTime[] r = LaporanHelper.rentang(jam, tanggal, dari, sampai);
        long kerugianOpname = 0;
        long qtyOpname = 0;
        long kerugianRusak = 0;
        long qtyRusak = 0;
        long jumlahKejadian = 0;

        for (AgregatKerugianStok a : mutasiStokRepo.agregatKerugian(sekolahId, JENIS_KERUGIAN,
                r[0], r[1])) {
            long qty = a.getQty() == null ? 0 : a.getQty();
            long nilai = a.getNilai() == null ? 0 : a.getNilai();
            jumlahKejadian += a.getJumlah() == null ? 0 : a.getJumlah();
            if (a.getJenis() == JenisMutasiStok.OPNAME_KELUAR) {
                kerugianOpname = nilai;
                qtyOpname = qty;
            } else if (a.getJenis() == JenisMutasiStok.BARANG_RUSAK) {
                kerugianRusak = nilai;
                qtyRusak = qty;
            }
        }

        return new RingkasanKerugianStok(kerugianOpname + kerugianRusak, qtyOpname + qtyRusak,
                jumlahKejadian, kerugianOpname, qtyOpname, kerugianRusak, qtyRusak);
    }

    /**
     * Barang masuk pada periode (PRD §9.5).
     *
     * @return mutasi stok jenis barang masuk pada rentang
     */
    @Transactional(readOnly = true)
    public List<BarisBarangMasuk> barangMasuk(Long sekolahId, LocalDate tanggal,
                                              OffsetDateTime dari, OffsetDateTime sampai) {
        OffsetDateTime[] r = LaporanHelper.rentang(jam, tanggal, dari, sampai);
        return mutasiStokRepo.barangMasukRentang(sekolahId, r[0], r[1]).stream()
                .map(BarisBarangMasuk::dari)
                .toList();
    }

    /**
     * Kartu stok per item: riwayat mutasi satu menu (PRD §9.5), tanpa saldo berjalan.
     *
     * @param batas jumlah baris; {@code ≤0} atau {@code >500} dinormalkan ke 200
     * @return mutasi stok terbaru lebih dulu
     */
    @Transactional(readOnly = true)
    public List<BarisBarangMasuk> kartuStok(Long sekolahId, Long menuId, int batas) {
        int limit = (batas <= 0 || batas > MAKS_KARTU_STOK) ? BATAS_KARTU_STOK_DEFAULT : batas;
        return mutasiStokRepo.kartuStok(sekolahId, menuId, PageRequest.of(0, limit)).stream()
                .map(BarisBarangMasuk::dari)
                .toList();
    }

    /**
     * Laporan <b>Kartu stok per item</b> (PRD §9.5, issue #118): riwayat mutasi
     * satu menu + saldo stok berjalan. Menu divalidasi tenant-scoped — bila menu
     * bukan milik sekolah, kembalikan {@code null} (handler → 404).
     *
     * @param batas jumlah baris; {@code ≤0} atau {@code >500} dinormalkan ke 200
     * @return kartu stok, atau {@code null} bila menu tidak ada di sekolah ini
     */
    @Transactional(readOnly = true)
    public KartuStokItem kartuStokItem(Long sekolahId, Long menuId, int batas) {
        Menu menu = menuRepo.findByIdAndSekolahId(menuId, sekolahId).orElse(null);
        if (menu == null) {
            return null;
        }
        int limit = (batas <= 0 || batas > MAKS_KARTU_STOK) ? BATAS_KARTU_STOK_DEFAULT : batas;
        List<RiwayatStok> mutasi = mutasiStokRepo.kartuStok(sekolahId, menuId, PageRequest.of(0, limit));
        return susunKartuStok(sekolahId, menu, mutasi);
    }

    /**
     * Kartu stok <b>lengkap</b> untuk ekspor Excel (issue #487).
     *
     * <p>Berbeda dari {@link #kartuStokItem(Long, Long, int)} yang dibatasi
     * {@value #MAKS_KARTU_STOK} baris untuk respons JSON, method ini menjelajah
     * semua halaman sampai habis agar berkas audit tidak kehilangan histori lama
     * tanpa penanda. Pola yang sama dipakai ekspor stok, kerugian stok,
     * pembatalan, dan riwayat transaksi.
     *
     * @param sekolahId tenant pemanggil
     * @param menuId    menu yang dicetak
     * @return kartu stok berisi seluruh mutasi (terbaru dulu)
     * @throws NotFoundEntity bila menu tidak ada atau milik sekolah lain
     */
    @Transactional(readOnly = true)
    public KartuStokItem kartuStokItemLengkap(Long sekolahId, Long menuId) {
        Menu menu = menuRepo.findByIdAndSekolahId(menuId, sekolahId)
                .orElseThrow(() -> new NotFoundEntity("Menu tidak ditemukan"));

        List<RiwayatStok> mutasi = new ArrayList<>();
        int halaman = 0;
        List<RiwayatStok> batch;
        do {
            batch = mutasiStokRepo.kartuStok(sekolahId, menuId,
                    PageRequest.of(halaman, UKURAN_HALAMAN_EKSPOR_KARTU_STOK));
            mutasi.addAll(batch);
            halaman++;
        } while (batch.size() == UKURAN_HALAMAN_EKSPOR_KARTU_STOK);

        return susunKartuStok(sekolahId, menu, mutasi);
    }

    /**
     * Riwayat mutasi stok <b>lintas menu</b> untuk ekspor "Semua Menu" (issue #498).
     *
     * <p>Tenant-scoped dan berhalaman agar ekspor dapat mengalir per halaman tanpa
     * menahan seluruh histori di heap. {@code menuId}/{@code dari}/{@code sampai}
     * opsional; {@code null} berarti tanpa filter. Urutan stabil {@code id DESC}
     * (terbaru dulu) sama dengan {@code GET /api/stok/riwayat}.
     *
     * @param sekolahId tenant pemanggil
     * @param menuId    batasi ke satu menu bila tidak {@code null}
     * @param dari      batas bawah waktu (inklusif) bila tidak {@code null}
     * @param sampai    batas atas waktu (eksklusif) bila tidak {@code null}
     * @param halaman   indeks halaman (0-based); negatif dinormalkan ke 0
     * @param ukuran    jumlah baris per halaman; minimal 1
     * @return satu halaman mutasi lintas menu beserta nama menu
     */
    @Transactional(readOnly = true)
    public Page<MutasiStokItem> mutasiStokLintasMenu(Long sekolahId, Long menuId,
                                                     OffsetDateTime dari, OffsetDateTime sampai,
                                                     int halaman, int ukuran) {
        Pageable pageable = PageRequest.of(Math.max(0, halaman), Math.max(1, ukuran),
                Sort.by(Sort.Direction.DESC, "id"));
        Page<RiwayatStok> page = mutasiStokRepo.findAll(
                RiwayatStokSpesifikasi.filter(sekolahId, menuId, null, dari, sampai), pageable);
        Map<Long, String> namaMenu = namaMenuPerId(sekolahId, page.getContent());
        return page.map(m -> MutasiStokItem.dari(m, namaMenu.get(m.getMenuId())));
    }

    /**
     * Peta {@code menuId → nama} untuk satu halaman mutasi — satu query batch
     * (hindari N+1) dan hanya menu milik tenant pemanggil.
     */
    private Map<Long, String> namaMenuPerId(Long sekolahId, List<RiwayatStok> mutasi) {
        Set<Long> menuIds = mutasi.stream()
                .map(RiwayatStok::getMenuId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (menuIds.isEmpty()) {
            return Map.of();
        }
        return menuRepo.findAllById(menuIds).stream()
                .filter(m -> m.getSekolahId().equals(sekolahId))
                .collect(Collectors.toMap(Menu::getId, Menu::getNama, (a, b) -> a));
    }

    /**
     * Bentuk {@link KartuStokItem} dari menu + baris mutasi yang sudah dimuat.
     *
     * <p>Stok sekarang dibaca dari cache tenant-scoped, bukan dari baris terakhir
     * ledger, agar tetap benar bila belum ada mutasi sama sekali.
     *
     * @param sekolahId tenant pemanggil (penjaga cache stok)
     * @param menu      menu yang sudah diverifikasi milik tenant
     * @param mutasi    baris mutasi (sudah terurut terbaru dulu)
     * @return DTO kartu stok
     */
    private KartuStokItem susunKartuStok(Long sekolahId, Menu menu, List<RiwayatStok> mutasi) {
        int stokSekarang = stokCacheRepo.findByMenuId(menu.getId())
                .filter(s -> s.getSekolahId().equals(sekolahId))
                .map(s -> s.getStok() == null ? 0 : s.getStok())
                .orElse(0);
        return new KartuStokItem(menu.getId(), menu.getNama(),
                menu.getSatuan() == null ? null : menu.getSatuan().name(),
                stokSekarang,
                mutasi.stream().map(KartuStokItem.BarisMutasi::dari).toList());
    }
}