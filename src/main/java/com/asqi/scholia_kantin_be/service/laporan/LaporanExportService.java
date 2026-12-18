package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.dto.laporan.BarisBarangMasuk;
import com.asqi.scholia_kantin_be.dto.laporan.BarisKerugianStok;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPembatalanKasir;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualanDimensi;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualanKasir;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualan;
import com.asqi.scholia_kantin_be.dto.laporan.BarisStok;
import com.asqi.scholia_kantin_be.dto.laporan.KartuStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.MutasiStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.LaporanPerSiswa;
import com.asqi.scholia_kantin_be.dto.laporan.LaporanRiwayatKeseluruhanItem;
import com.asqi.scholia_kantin_be.dto.saldo.MutasiKoreksiItem;
import com.asqi.scholia_kantin_be.dto.umum.HalamanResponse;
import com.asqi.scholia_kantin_be.dto.umum.RekapSetoranItem;
import com.asqi.scholia_kantin_be.service.saldo.SaldoOperasiService;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanPenjualan;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanRekonsiliasi;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanSaldoMengendap;
import com.asqi.scholia_kantin_be.component.exception.InvalidOperationException;
import com.asqi.scholia_kantin_be.component.logging.AuditLogger;
import com.asqi.scholia_kantin_be.component.metrics.MetrikDatabaseSibuk;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import lombok.extern.slf4j.Slf4j;
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.helper.JamKantin;
import com.asqi.scholia_kantin_be.component.exception.ServerBusyException;
import com.asqi.scholia_kantin_be.helper.UkuranHalaman;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Page;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Menyusun laporan menjadi berkas Excel (PRD §9.5) memakai service agregasi per
 * domain ({@link LaporanPenjualanService}, {@link LaporanStokService},
 * {@link LaporanSaldoService}, {@link LaporanSiswaService},
 * {@link LaporanSetoranService}, {@link LaporanPembatalanService}) &amp;
 * {@link ExcelWriter} (tulis .xlsx).
 *
 * <p>Setiap {@link JenisLaporan} dipetakan ke header + baris; semua angka tetap
 * tenant-scoped karena diambil dari service domain yang sama dengan endpoint
 * JSON, sehingga isi ekspor selalu identik dengan tampilan di layar.
 */
@Service
@Slf4j
public class LaporanExportService {

    private static final DateTimeFormatter FMT =
            DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");

    /** Format tanggal saja untuk label periode — dibuat sekali (issue #362). */
    private static final DateTimeFormatter FMT_TANGGAL =
            DateTimeFormatter.ofPattern("dd-MM-yyyy");

    /** Format Tanggal Cetak pada metadata Excel (#450). */
    private static final DateTimeFormatter FMT_CETAK =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final LaporanPenjualanService penjualan;
    private final LaporanSaldoService saldo;
    private final LaporanStokService stok;
    private final LaporanPembatalanService pembatalan;
    private final LaporanSiswaService siswa;
    private final LaporanSetoranService setoran;
    private final ExcelWriter excel;
    private final JamKantin jam;
    private final JdbcTemplate jdbc;

    /**
     * Opsional: hanya dipakai ekspor {@code KOREKSI_SALDO} (issue #494).
     * Disuntik lewat setter supaya konstruktor yang sudah dipakai unit test
     * laporan lain tidak berubah.
     */
    private SaldoOperasiService saldoOperasi;

    /**
     * Batas {@code statement_timeout} khusus transaksi ekspor (durasi, issue #452).
     *
     * <p>Default 30 dtk; bisa dioverride lewat environment untuk laporan besar.
     * Formatnya sama dengan batas global ({@code 10s}, {@code 45s}, {@code 2m})
     * supaya operator tidak perlu mengingat mana yang milidetik. Default-nya
     * HANYA di {@code application.properties} — tidak diulang di sini.
     */
    @Value("${kantin.db.statement-timeout-laporan:30s}")
    private Duration batasWaktuLaporan = Duration.ofSeconds(30);

    /**
     * Batas jumlah ekspor yang berjalan bersamaan (issue #452).
     *
     * <p>Ekspor membangun workbook <b>di dalam</b> transaksi, jadi satu koneksi
     * kolam ditahan selama query + pembuatan berkas. Tanpa batas, beberapa ekspor
     * besar sekaligus bisa menghabiskan kolam dan memacetkan tap — persis
     * kegagalan yang ingin dicegah #435.
     */
    @Value("${kantin.laporan.ekspor-konkuren-maks:2}")
    private int eksporKonkurenMaks = 2;

    /**
     * Batas baris ekspor RIWAYAT_TRANSAKSI (issue #488).
     *
     * <p>Ekspor mengalir (SXSSF) dan tidak lagi menahan seluruh baris, tetapi
     * berkas hasil akhir tetap ditampung sebagai {@code byte[]} untuk respons.
     * Batas ini menjaga agar satu permintaan sah dengan rentang 366 hari tidak
     * menghasilkan berkas raksasa; di atas batas pemanggil diminta mempersempit
     * periode (400), bukan menerima berkas terpotong atau OOM.
     */
    @Value("${kantin.laporan.ekspor-baris-maks:100000}")
    private int eksporBarisMaks = 100_000;

    /**
     * Ukuran halaman saat menjelajah mutasi stok lintas menu (ekspor
     * {@code MUTASI_STOK}, issue #498). Lebih besar dari batas endpoint JSON
     * (200) karena berkas audit harus memuat seluruh histori; tetap berhalaman
     * agar memori tidak menahan seluruh hasil.
     */
    private static final int UKURAN_HALAMAN_EKSPOR_MUTASI = 500;

    private volatile Semaphore izinEkspor;

    @PostConstruct
    void siapkanIzinEkspor() {
        this.izinEkspor = new Semaphore(Math.max(1, eksporKonkurenMaks));
    }

    /** Lazy init: unit test memakai konstruktor langsung tanpa @PostConstruct. */
    private Semaphore izinEkspor() {
        Semaphore izin = izinEkspor;
        if (izin == null) {
            synchronized (this) {
                if (izinEkspor == null) {
                    izinEkspor = new Semaphore(Math.max(1, eksporKonkurenMaks));
                }
                izin = izinEkspor;
            }
        }
        return izin;
    }

    /** Opsional: dipakai mencatat audit ekspor laporan keuangan (SEC-06, #388). */
    private AuditLogger auditLogger;

    @Autowired(required = false)
    public void setAuditLogger(AuditLogger auditLogger) {
        this.auditLogger = auditLogger;
    }

    /** Konstruktor tanpa JDBC — dipakai unit test yang tidak butuh kop sekolah. */
    public LaporanExportService(LaporanPenjualanService penjualan, LaporanSaldoService saldo,
                                LaporanStokService stok, LaporanPembatalanService pembatalan,
                                LaporanSiswaService siswa, LaporanSetoranService setoran,
                                ExcelWriter excel, JamKantin jam) {
        this(penjualan, saldo, stok, pembatalan, siswa, setoran, excel, jam, null);
    }

    @Autowired
    public LaporanExportService(LaporanPenjualanService penjualan, LaporanSaldoService saldo,
                                LaporanStokService stok, LaporanPembatalanService pembatalan,
                                LaporanSiswaService siswa, LaporanSetoranService setoran,
                                ExcelWriter excel, JamKantin jam,
                                @Autowired(required = false) JdbcTemplate jdbc) {
        this.penjualan = penjualan;
        this.saldo = saldo;
        this.stok = stok;
        this.pembatalan = pembatalan;
        this.siswa = siswa;
        this.setoran = setoran;
        this.excel = excel;
        this.jam = jam;
        this.jdbc = jdbc;
    }

    /** Profil sekolah untuk kop laporan. */
    public record ProfilSekolah(String nama, String alamat) {
    }

    /**
     * Cari nama dan alamat sekolah untuk kop laporan resmi.
     * Fallback ke default bila tidak ditemukan / jdbc null.
     */
    public ProfilSekolah cariProfilSekolah(Long sekolahId) {
        if (jdbc != null && sekolahId != null) {
            try {
                List<ProfilSekolah> list = jdbc.query(
                        "SELECT nama, alamat FROM sekolah WHERE id = ?",
                        (rs, rowNum) -> {
                            String nama = rs.getString("nama");
                            String alamat = rs.getString("alamat");
                            return new ProfilSekolah(
                                    (nama != null && !nama.isBlank()) ? nama : "SMP NEGERI 1 SKOOLIA",
                                    (alamat != null && !alamat.isBlank()) ? alamat : "Jl. Merdeka No. 1, Lingkungan Pendidikan SKOOLIA"
                            );
                        },
                        sekolahId
                );
                if (!list.isEmpty()) {
                    return list.get(0);
                }
            } catch (Exception ignored) {
                // fallback bila tabel belum siap / mock environment
            }
        }
        return new ProfilSekolah("SMP NEGERI 1 SKOOLIA", "Jl. Merdeka No. 1, Lingkungan Pendidikan SKOOLIA");
    }

    /** Hasil ekspor: nama berkas + byte .xlsx. */
    public record HasilEkspor(String namaBerkas, byte[] isi) {
    }

    @Transactional
    public HasilEkspor ekspor(Long sekolahId, JenisLaporan jenis, LocalDate tanggal,
                              OffsetDateTime dari, OffsetDateTime sampai) {
        return ekspor(sekolahId, jenis, tanggal, dari, sampai, null, null);
    }

    /**
     * Ekspor laporan. {@code menuId} hanya dipakai laporan yang butuh satu item
     * (mis. {@link JenisLaporan#KARTU_STOK}); {@code subjekTipe}/{@code siswaId}
     * hanya untuk {@link JenisLaporan#PER_SISWA}. Laporan lain mengabaikannya.
     */
    @Transactional
    public HasilEkspor ekspor(Long sekolahId, JenisLaporan jenis, LocalDate tanggal,
                              OffsetDateTime dari, OffsetDateTime sampai, Long menuId) {
        return ekspor(sekolahId, jenis, tanggal, dari, sampai, menuId, null);
    }

    /**
     * Pasang batas waktu khusus untuk transaksi ekspor laporan.
     *
     * <p>Batas global (10 dtk) melindungi kolam koneksi, tetapi laporan setahun
     * bisa lebih lama. {@code SET LOCAL} hanya berlaku sampai transaksi
     * berakhir, jadi koneksi lain tetap memakai batas global. Nilai berasal dari
     * konfigurasi bertipe {@link Duration} (bukan input pengguna), dikonversi ke
     * milidetik sebelum dirangkai ke SQL.
     */
    void pasangBatasWaktuEkspor() {
        if (jdbc == null) {
            return;
        }
        long batasMs = batasWaktuLaporan == null || batasWaktuLaporan.isNegative()
                || batasWaktuLaporan.isZero()
                ? Duration.ofSeconds(30).toMillis()
                : batasWaktuLaporan.toMillis();
        jdbc.execute("SET LOCAL statement_timeout = " + batasMs);
    }

    /**
     * Ekspor laporan (bentuk lengkap). {@code menuId} untuk {@link JenisLaporan#KARTU_STOK};
     * {@code subjekTipe}/{@code siswaId} wajib untuk {@link JenisLaporan#PER_SISWA}
     * (divalidasi di sini → 400 bila kosong).
     *
     * <p><b>Ketahanan (issue #484):</b> seluruh pipeline dibungkus satu
     * {@code try/catch} yang mencatat konteks permintaan (sekolah, jenis,
     * periode) sebelum exception diteruskan. Dulu kegagalan di tengah pipeline
     * hanya muncul sebagai 500 tanpa jejak yang bisa ditelusuri. Exception tetap
     * diteruskan apa adanya supaya {@code GlobalExceptionHandler} memetakan
     * timeout/kunci DB → 503 dan kesalahan lain → 500; pipeline ini tidak
     * menelannya.
     */
    @Transactional
    public HasilEkspor ekspor(Long sekolahId, JenisLaporan jenis, LocalDate tanggal,
                              OffsetDateTime dari, OffsetDateTime sampai, Long menuId,
                              Long siswaId) {
        // Batasi ekspor bersamaan (issue #452) SEBELUM transaksi menyentuh kolam:
        // tanpa ini, beberapa laporan besar sekaligus menahan semua koneksi.
        Semaphore izin = izinEkspor();
        boolean dapat;
        try {
            dapat = izin.tryAcquire(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServerBusyException("Ekspor laporan terganggu. Silakan ulangi.");
        }
        if (!dapat) {
            throw new ServerBusyException(
                    "Terlalu banyak ekspor laporan berjalan bersamaan. Silakan ulangi beberapa saat lagi.");
        }
        String label = null;
        try {
            pasangBatasWaktuEkspor();
            label = (jenis == JenisLaporan.MUTASI_STOK
                    && tanggal == null && dari == null && sampai == null)
                    ? "Semua Periode"
                    : labelPeriode(tanggal, dari, sampai);
            HasilEkspor hasil = switch (jenis) {
                case PENJUALAN -> eksporPenjualan(sekolahId, tanggal, dari, sampai, label);
                case PENJUALAN_ITEM -> eksporBarisPenjualan(sekolahId, tanggal, dari, sampai, label,
                        "Penjualan per Item", "Item",
                        penjualan.penjualanPerItem(sekolahId, tanggal, dari, sampai));
                case PENJUALAN_KATEGORI -> eksporBarisPenjualan(sekolahId, tanggal, dari, sampai, label,
                        "Penjualan per Kategori", "Kategori",
                        penjualan.penjualanPerKategori(sekolahId, tanggal, dari, sampai));
                case SALDO_MENGENDAP -> eksporSaldoMengendap(sekolahId, label);
                case REKONSILIASI -> eksporRekonsiliasi(sekolahId, tanggal, dari, sampai, label);
                case STOK -> eksporStok(sekolahId, label);
                case KERUGIAN_STOK -> eksporKerugianStok(sekolahId, tanggal, dari, sampai, label);
                case BARANG_MASUK -> eksporBarangMasuk(sekolahId, tanggal, dari, sampai, label);
                case PEMBATALAN -> eksporPembatalan(sekolahId, tanggal, dari, sampai, label);
                case PENJUALAN_TITIK -> eksporPenjualanDimensi(sekolahId, tanggal, dari, sampai, label,
                        "Penjualan per Titik Kasir", "Titik",
                        penjualan.penjualanPerTitik(sekolahId, tanggal, dari, sampai));
                case PENJUALAN_PETUGAS -> eksporPenjualanDimensi(sekolahId, tanggal, dari, sampai, label,
                        "Penjualan per Petugas", "Petugas",
                        penjualan.penjualanPerPetugas(sekolahId, tanggal, dari, sampai));
                case PENJUALAN_KASIR -> eksporPenjualanKasir(sekolahId, tanggal, dari, sampai, label);
                case KARTU_STOK -> eksporKartuStok(sekolahId, menuId, label);
                case MUTASI_STOK -> eksporMutasiStok(sekolahId, menuId, tanggal, dari, sampai, label);
                case SETORAN_TU -> eksporSetoran(sekolahId, tanggal, label);
                case PER_SISWA -> eksporPerSiswa(sekolahId, siswaId, tanggal, dari, sampai, label);
                case RIWAYAT_TRANSAKSI -> eksporRiwayatTransaksi(sekolahId, tanggal, dari, sampai);
                case KOREKSI_SALDO -> eksporKoreksiSaldo(sekolahId, tanggal, siswaId, label);
            };
            catatAuditEkspor(sekolahId, jenis, label, hasil.namaBerkas());
            return hasil;
        } catch (ServerBusyException | InvalidOperationException e) {
            // Sudah membawa pesan ramah + status sendiri (503/400): jangan dicatat
            // sebagai kegagalan tak terduga.
            log.warn("[EKSPOR_LAPORAN_DITOLAK] sekolahId={} jenis={} periode={} alasan={}",
                    sekolahId, jenis, label, e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            catatKegagalanEkspor(sekolahId, jenis, label, e);
            throw e;
        } finally {
            izin.release();
        }
    }

    /**
     * Catat kegagalan ekspor dengan konteks yang cukup untuk menelusuri laporan
     * lapangan (issue #484) — dulu tidak ada log yang menyebut jenis/periode,
     * sehingga stack trace 500 sulit dicocokkan dengan permintaan pengguna.
     *
     * <p>Kondisi "coba lagi nanti" (timeout/kunci/koneksi) dicatat {@code WARN}
     * karena bukan bug; sisanya {@code ERROR} beserta stack trace lengkap.
     */
    private void catatKegagalanEkspor(Long sekolahId, JenisLaporan jenis, String periode,
                                      RuntimeException e) {
        if (MetrikDatabaseSibuk.apakahSibuk(e)) {
            log.warn("[EKSPOR_LAPORAN_SIBUK] sekolahId={} jenis={} periode={} penyebab={} sqlState={}",
                    sekolahId, jenis, periode, e.getClass().getSimpleName(),
                    MetrikDatabaseSibuk.sqlState(e));
            return;
        }
        log.error("[EKSPOR_LAPORAN_GAGAL] sekolahId={} jenis={} periode={} penyebab={}",
                sekolahId, jenis, periode, e.getClass().getName(), e);
    }

    /**
     * Audit ekspor laporan finansial (SEC-06, issue #388): baris log terstruktur
     * plus catatan audit persisten bila {@link AuditLogger} tersedia.
     */
    private void catatAuditEkspor(Long sekolahId, JenisLaporan jenis, String periode,
                                  String namaBerkas) {
        IdentitasKantin identitas = TenantContext.get();
        Long aktorId = null;
        if (identitas != null) {
            try {
                aktorId = identitas.aktorIdWajib();
            } catch (RuntimeException ignored) {
                aktorId = null;
            }
        }
        log.info("[AUDIT_EXPORT_LAPORAN] user={} sekolahId={} jenis={} periode={} berkas={}",
                aktorId, sekolahId, jenis, periode, namaBerkas);
        if (auditLogger != null && sekolahId != null) {
            auditLogger.catat(aktorId, sekolahId, "EXPORT_LAPORAN", "Laporan", jenis.name(), null,
                    "periode=" + periode, namaBerkas);
        }
    }

    /** PRD §9.5: modal/laba/margin hanya untuk Bendahara, Pengelola, dan Kepsek. */
    private static boolean bolehLihatLaba() {
        IdentitasKantin identitas = TenantContext.get();
        AktorKantin peran = identitas == null ? null : identitas.getPeran();
        return LaporanMasking.bolehLihatLaba(peran);
    }

    // ────────────────────────────────────────────────────────────────

    private HasilEkspor eksporPenjualan(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                        OffsetDateTime sampai, String label) {
        RingkasanPenjualan r = wajib(penjualan.ringkasanPenjualan(sekolahId, tgl, dari, sampai),
                "ringkasan penjualan");
        if (!bolehLihatLaba()) {
            r = LaporanMasking.tanpaLaba(r);
        }
        List<String> header = List.of("Metrik", "Nilai");
        // baris(...) (bukan List.of) karena modal/laba/margin bisa null saat
        // peran tidak berhak melihatnya (SEC-02) — List.of menolak null (#484).
        List<List<Object>> baris = List.of(
                baris("Jumlah transaksi sukses", r.jumlahTransaksi()),
                baris("Total Penjualan (Sebelum Batal/Refund)", r.penjualanBruto()),
                baris("Jumlah transaksi refund", r.jumlahRefund()),
                baris("Nilai refund", r.nilaiRefund()),
                baris("Total Penjualan Akhir", r.penjualanBersih()),
                baris("Total modal", r.totalModal()),
                baris("Keuntungan", r.laba()),
                baris("Persen Untung (%)", r.marginPersen()));
        List<Object> barisTotal = baris("Total Penjualan Akhir", r.penjualanBersih());
        String catatanKaki = "Angka keuntungan hanya ditampilkan untuk peran yang berhak.";
        return berkas(sekolahId, "Penjualan & Keuntungan", label, header, baris,
                barisTotal, catatanKaki);
    }

    private HasilEkspor eksporBarisPenjualan(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                             OffsetDateTime sampai, String label, String judul,
                                             String kolomNama, List<BarisPenjualan> data) {
        if (!bolehLihatLaba()) {
            data = LaporanMasking.tanpaLaba(data);
        }
        List<String> header = List.of("ID", kolomNama, "Qty", "Harga Satuan", "Total", "Harga Modal", "Persen Untung (%)");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisPenjualan b : daftarAman(data)) {
            baris.add(baris(nvl(b.kunciId()), nvl(b.nama()), b.qty(),
                    nvl(b.hargaSatuan()), b.total(), b.modal(), b.marginPersen()));
        }
        return berkas(sekolahId, judul, label, header, baris);
    }

    private HasilEkspor eksporSaldoMengendap(Long sekolahId, String label) {
        RingkasanSaldoMengendap r = wajib(saldo.saldoMengendap(sekolahId),
                "saldo mengendap");
        List<String> header = List.of("Kategori", "Jumlah Subjek", "Saldo");
        List<List<Object>> baris = List.of(
                baris("Saldo Siswa", r.jumlahSiswa(), r.saldoSiswa()),
                baris("Total Saldo Siswa (Titipan)", "", r.total()));
        return berkas(sekolahId, "Total Saldo Siswa", label, header, baris);
    }

    private HasilEkspor eksporRekonsiliasi(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                           OffsetDateTime sampai, String label) {
        RingkasanRekonsiliasi r = wajib(saldo.rekonsiliasi(sekolahId, tgl, dari, sampai),
                "rekonsiliasi saldo");
        // Isi berkas disamakan dengan PDF/halaman Cek Selisih Uang (No, Rincian,
        // Arah, Nominal, Keterangan). Baris evaluasi dipisah tegas antara basis
        // PERIODE (top-up/penjualan) dan SEMUA WAKTU (saldo titipan, total kredit,
        // total debit, selisih) — `selisih` dari RingkasanRekonsiliasi adalah
        // invariant semua waktu: (totalKreditSemua - totalDebitSemua) -
        // saldoMengendap, BUKAN selisih dua total periode di atasnya (review #567).
        long penjualanBersih = r.penjualan() - r.voidPenjualan();
        long topupBersih = r.topupOnline() + r.topupTunai() - r.refund();
        List<String> header = List.of("No", "Rincian Catatan Uang", "Arah", "Nominal (Rp)", "Keterangan");
        List<List<Object>> baris = List.of(
                baris("1", "Top-up Online Siswa", "Masuk", r.topupOnline(),
                        "Pemasukan saldo via payment gateway / transfer virtual account"),
                baris("2", "Top-up Tunai di TU", "Masuk", r.topupTunai(),
                        "Penerimaan fisik uang tunai di Layanan TU"),
                baris("3", "Pengembalian Saldo Siswa (Refund)", "Keluar", r.refund(),
                        "Pengembalian sisa saldo bagi siswa yang lulus atau pindah sekolah"),
                baris("4", "Total Penjualan Akhir Kantin", "Tetap", penjualanBersih,
                        "Total penjualan " + r.penjualan() + " dikurangi pembatalan/refund "
                                + r.voidPenjualan()),
                baris("5", "Total Saldo Siswa (Titipan)", "Tetap", r.saldoMengendap(),
                        "Total uang titipan yang tersimpan di kartu seluruh siswa"),
                baris("6", "Koreksi Saldo Masuk", "Masuk", r.koreksiMasuk(),
                        "Penyesuaian saldo tambah oleh bendahara dengan berita acara"),
                baris("7", "Koreksi Saldo Keluar", "Keluar", r.koreksiKeluar(),
                        "Penyesuaian saldo kurang oleh bendahara dengan berita acara"),
                baris("8", "Refund Transaksi Kasir", "Masuk", r.voidPenjualan(),
                        "Refund transaksi salah tap yang mengembalikan saldo"),
                baris("9", "Transfer Saldo Antar Siswa", "Tetap", r.transfer(),
                        "Pergeseran saldo antar kartu siswa (dampak net nol)"),
                baris("", "TOTAL ISI SALDO AKHIR (periode: Top-up - Refund)", "Evaluasi", topupBersih,
                        "Hitungan periode: (Top-up Online + Top-up Tunai) - Refund"),
                baris("", "TOTAL PENJUALAN AKHIR (periode)", "Evaluasi", penjualanBersih,
                        "Hitungan periode: Penjualan - Pembatalan/Refund Penjualan"),
                baris("", "TOTAL PENAMBAHAN SALDO (semua waktu)", "Evaluasi", r.totalKreditSemua(),
                        "Seluruh kredit saldo sejak awal, tidak dibatasi periode"),
                baris("", "TOTAL PENGURANGAN SALDO (semua waktu)", "Evaluasi", r.totalDebitSemua(),
                        "Seluruh debit saldo sejak awal, tidak dibatasi periode"),
                baris("", "SELISIH HITUNGAN UANG (semua waktu)", "Evaluasi", r.selisih(),
                        "Invariant semua waktu: (Total Penambahan - Total Pengurangan) - "
                                + "Total Saldo Siswa = Selisih; bukan selisih dua total periode di atas"),
                baris("", "Status Kecocokan", "", LabelLaporan.cocok(r.seimbang()),
                        r.seimbang() ? "Tidak ada selisih" : "Periksa kembali catatan uang"));
        return berkas(sekolahId, "Cek Selisih Uang", label, header, baris);
    }

    private HasilEkspor eksporStok(Long sekolahId, String label) {
        // Issue #375: laporan stok kini berhalaman (≤ 200 baris per query). Ekspor
        // menjelajah seluruh halaman alih-alih satu query tanpa batas atas.
        List<BarisStok> data = new ArrayList<>();
        int nomorHalaman = 0;
        Page<BarisStok> halaman;
        do {
            halaman = stok.laporanStok(sekolahId, false, nomorHalaman, UkuranHalaman.UKURAN_MAKS);
            data.addAll(daftarAman(halaman == null ? null : halaman.getContent()));
            nomorHalaman++;
        } while (halaman != null && halaman.hasNext());
        List<String> header = List.of("Menu ID", "Nama", "Stok", "Stok Min", "Harga Modal",
                "Total Nilai Stok", "Menipis");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisStok b : data) {
            baris.add(baris(nvl(b.menuId()), nvl(b.nama()), b.stok(), b.stokMinimum(),
                    b.hpp(), b.nilaiPersediaan(), LabelLaporan.yaTidak(b.menipis())));
        }
        return berkas(sekolahId, "Laporan Stok", label, header, baris);
    }

    private HasilEkspor eksporKerugianStok(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                           OffsetDateTime sampai, String label) {
        // SEC-03 (issue #391): daftar kerugian kini berhalaman (≤ 200 baris per
        // query) — ekspor menjelajah seluruh halaman agar berkas tetap utuh.
        List<BarisKerugianStok> data = new ArrayList<>();
        int nomorHalaman = 0;
        Page<BarisKerugianStok> halaman;
        do {
            halaman = stok.kerugianStok(sekolahId, tgl, dari, sampai, nomorHalaman,
                    UkuranHalaman.UKURAN_MAKS);
            data.addAll(daftarAman(halaman == null ? null : halaman.getContent()));
            nomorHalaman++;
        } while (halaman != null && halaman.hasNext());
        List<String> header = List.of("Waktu", "No. Berita Acara", "Nama Menu", "Kategori", "Jenis",
                "Qty", "Modal Satuan", "Total Nilai", "Alasan", "Petugas");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisKerugianStok b : data) {
            baris.add(baris(
                    b.waktu() == null ? "" : FMT.format(b.waktu()),
                    nvl(b.beritaAcaraId()),
                    nvl(b.namaMenu()),
                    nvl(b.kategoriNama()),
                    LabelLaporan.mutasiStok(b.jenis()),
                    b.qty(),
                    nvl(b.hppSnapshot()),
                    b.totalNilai(),
                    nvl(b.alasan()),
                    nvl(b.petugas())));
        }
        return berkas(sekolahId, "Kerugian Stok", label, header, baris);
    }

    private HasilEkspor eksporBarangMasuk(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                          OffsetDateTime sampai, String label) {
        List<BarisBarangMasuk> data = daftarAman(stok.barangMasuk(sekolahId, tgl, dari, sampai));
        List<String> header = List.of("Waktu", "Menu ID", "Qty", "Harga Beli/Unit",
                "Referensi", "Alasan");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisBarangMasuk m : data) {
            baris.add(baris(
                    m.waktu() == null ? "" : FMT.format(m.waktu()),
                    nvl(m.menuId()), m.qty(), nvl(m.hargaBeliSatuan()),
                    nvl(m.referensiId()), nvl(m.alasan())));
        }
        return berkas(sekolahId, "Barang Masuk", label, header, baris);
    }

    /**
     * Ekspor kartu stok satu menu (issue #487).
     *
     * <p>Dulu method ini memanggil {@code kartuStokItem(..., 500)} sehingga berkas
     * audit hanya memuat 500 mutasi terbaru tanpa penanda apa pun. Sekarang ia
     * memakai {@link LaporanStokService#kartuStokItemLengkap(Long, Long)} yang
     * menjelajah semua halaman — pola yang sama dengan ekspor stok &
     * pembatalan.
     *
     * <p>{@code menuId} wajib: tanpa itu dulu dihasilkan berkas berisi header saja
     * dengan HTTP 200, sehingga klien tak tahu permintaannya salah.
     *
     * @param sekolahId tenant pemanggil
     * @param menuId    menu yang dicetak; {@code null} → 400
     * @param label     label periode untuk kop
     * @return berkas .xlsx
     * @throws InvalidOperationException bila {@code menuId} kosong
     * @throws com.asqi.scholia_kantin_be.component.exception.NotFoundEntity bila
     *         menu tidak ada atau bukan milik sekolah pemanggil
     */
    private HasilEkspor eksporKartuStok(Long sekolahId, Long menuId, String label) {
        if (menuId == null) {
            throw new InvalidOperationException(
                    "Ekspor laporan KARTU_STOK membutuhkan parameter menuId (PRD §9.5)");
        }
        KartuStokItem kartu = stok.kartuStokItemLengkap(sekolahId, menuId);
        List<String> header = List.of("Waktu", "Jenis", "Arah", "Qty", "Stok Setelah",
                "Modal Satuan", "Harga Beli/Unit", "Referensi", "Alasan", "Aktor");
        List<List<Object>> baris = new ArrayList<>();
        String judul = "Kartu Stok - " + nvl(kartu.namaMenu());
        for (KartuStokItem.BarisMutasi m : daftarAman(kartu.mutasi())) {
            baris.add(baris(
                    m.waktu() == null ? "" : FMT.format(m.waktu()),
                    LabelLaporan.dari(m.jenis()),
                    LabelLaporan.dari(m.arah()),
                    m.qty(), m.stokSetelah(), nvl(m.hppSnapshot()),
                    nvl(m.hargaBeliSatuan()), nvl(m.referensiId()),
                    nvl(m.alasan()), nvl(m.aktorNama())));
        }
        return berkas(sekolahId, judul, label, header, baris);
    }

    /**
     * Ekspor <b>mutasi stok lintas menu</b> ("Semua Menu") — pasangan
     * {@code GET /api/stok/riwayat} (issue #498).
     *
     * <p>Tanpa {@code tanggal}/{@code dari}/{@code sampai} berarti <b>seluruh
     * periode</b> (label "Semua Periode"), bukan "hari ini": halaman FE Mutasi
     * Stok memuat riwayat umum tanpa filter waktu. Bila salah satu parameter
     * diisi, rentang divalidasi lewat {@link LaporanHelper#rentang} (maksimal
     * {@value LaporanHelper#MAKS_HARI} hari) dan label memakai rentang efektif.
     *
     * <p>Baris ditulis mengalir per halaman ({@link #UKURAN_HALAMAN_EKSPOR_MUTASI})
     * agar histori besar tidak ditahan seluruhnya di heap; batas
     * {@code kantin.laporan.ekspor-baris-maks} tetap berlaku.
     *
     * @param sekolahId tenant pemanggil
     * @param menuId    filter menu opsional; {@code null} = lintas menu
     * @param tgl       tanggal tunggal (opsional)
     * @param dari      awal periode eksplisit (opsional)
     * @param sampai    akhir periode eksplisit, eksklusif (opsional)
     * @param label     label periode dari pemanggil (sudah "Semua Periode" bila tanpa filter)
     * @return berkas .xlsx
     */
    private HasilEkspor eksporMutasiStok(Long sekolahId, Long menuId, LocalDate tgl,
                                         OffsetDateTime dari, OffsetDateTime sampai, String label) {
        OffsetDateTime awal = null;
        OffsetDateTime akhir = null;
        String labelEfektif = label;
        if (tgl != null || dari != null || sampai != null) {
            OffsetDateTime[] rentang = LaporanHelper.rentang(jam, tgl, dari, sampai);
            awal = rentang[0];
            akhir = rentang[1];
            labelEfektif = labelPeriodeEfektif(awal, akhir);
        }

        List<String> header = List.of("Waktu", "Menu", "Jenis", "Arah", "Qty", "Stok Setelah",
                "Modal Satuan", "Harga Beli/Unit", "Referensi", "Alasan", "Aktor");
        return berkasMengalir(sekolahId, "Laporan Mutasi Stok", labelEfektif, header,
                barisMutasiStok(sekolahId, menuId, awal, akhir));
    }

    /**
     * Baris ekspor mutasi stok sebagai {@link Iterable} malas — halaman diambil
     * saat penulis Excel memintanya, lalu dilepas setelah ditulis (pola
     * {@code RIWAYAT_TRANSAKSI}, issue #488).
     *
     * <p>Satu kali pakai per iterasi (writer hanya melakukan satu lintasan).
     * Melebihi {@code kantin.laporan.ekspor-baris-maks} melempar
     * {@link InvalidOperationException} saat baris berikutnya diminta → 400
     * "persempit periode", bukan berkas terpotong.
     *
     * @param sekolahId tenant pemanggil
     * @param menuId    filter menu opsional
     * @param awal      batas bawah rentang efektif (inklusif); {@code null} = tanpa batas
     * @param akhir     batas atas rentang efektif (eksklusif); {@code null} = tanpa batas
     * @return iterable baris siap tulis
     * @throws InvalidOperationException saat jumlah baris melebihi batas ekspor
     */
    private Iterable<List<Object>> barisMutasiStok(Long sekolahId, Long menuId,
                                                   OffsetDateTime awal, OffsetDateTime akhir) {
        return () -> new Iterator<>() {
            private int nomorHalaman;
            private int jumlahBaris;
            private Iterator<MutasiStokItem> isi = List.<MutasiStokItem>of().iterator();
            private boolean selesai;

            @Override
            public boolean hasNext() {
                if (isi.hasNext()) {
                    return true;
                }
                if (selesai) {
                    return false;
                }
                Page<MutasiStokItem> halaman = stok.mutasiStokLintasMenu(
                        sekolahId, menuId, awal, akhir,
                        nomorHalaman++, UKURAN_HALAMAN_EKSPOR_MUTASI);
                List<MutasiStokItem> isiHalaman = halaman == null
                        ? List.of() : halaman.getContent();
                selesai = isiHalaman.size() < UKURAN_HALAMAN_EKSPOR_MUTASI;
                isi = isiHalaman.iterator();
                return isi.hasNext();
            }

            @Override
            public List<Object> next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                if (++jumlahBaris > eksporBarisMaks) {
                    throw new InvalidOperationException("Ekspor mutasi stok melebihi "
                            + eksporBarisMaks + " baris. Persempit periode ekspor.");
                }
                return barisMutasi(isi.next());
            }
        };
    }

    /**
     * Ubah satu mutasi lintas menu menjadi baris sel Excel (11 kolom).
     *
     * <p>Nama menu kosong → {@code "Menu #<id>"} (atau {@code "-"} bila id juga
     * kosong); aktor kosong → {@code "Sistem"} (baris sistem/scheduler). Helper
     * {@code baris(...)} toleran {@code null} agar field opsional tidak memicu
     * NPE (#484).
     *
     * @param m baris mutasi stok
     * @return baris siap tulis
     */
    private static List<Object> barisMutasi(MutasiStokItem m) {
        String menu = (m.menuNama() != null && !m.menuNama().isBlank())
                ? m.menuNama()
                : (m.menuId() == null ? "-" : "Menu #" + m.menuId());
        String aktor = (m.aktorNama() == null || m.aktorNama().isBlank())
                ? "Sistem"
                : m.aktorNama();
        return baris(
                m.waktu() == null ? "" : FMT.format(m.waktu()),
                menu,
                LabelLaporan.dari(m.jenis()),
                LabelLaporan.dari(m.arah()),
                m.qty(), m.stokSetelah(), nvl(m.hppSnapshot()),
                nvl(m.hargaBeliSatuan()), nvl(m.referensiId()),
                nvl(m.alasan()), aktor);
    }

    private HasilEkspor eksporPembatalan(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                         OffsetDateTime sampai, String label) {
        // Issue #395 (tinjauan #397): endpoint JSON dibatasi 500 baris, tetapi berkas
        // ekspor dipakai untuk rekonsiliasi kas/audit — jelajah semua halaman supaya
        // tidak ada baris yang hilang tanpa penanda (pola ekspor stok & kerugian stok).
        List<BarisPembatalanKasir> data = new ArrayList<>();
        int nomorHalaman = 0;
        List<BarisPembatalanKasir> halaman;
        do {
            halaman = pembatalan.pembatalanKasir(sekolahId, tgl, dari, sampai,
                    PageRequest.of(nomorHalaman, LaporanPembatalanService.MAKS_BARIS));
            List<BarisPembatalanKasir> isiHalaman = daftarAman(halaman);
            data.addAll(isiHalaman);
            nomorHalaman++;
            if (isiHalaman.size() < LaporanPembatalanService.MAKS_BARIS) {
                break;
            }
        } while (true);
        List<String> header = List.of("Transaksi ID", "Subjek", "Subjek ID", "Total",
                "Alasan Batal/Refund", "Void Oleh", "Void At", "Petugas", "Titik Kasir", "Waktu");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisPembatalanKasir b : data) {
            baris.add(baris(
                    nvl(b.getTransaksiId()),
                    LabelLaporan.dari(b.getSubjekTipe()),
                    nvl(b.getSiswaId()), b.getTotal(), nvl(b.getAlasanVoid()),
                    nvl(b.getVoidOleh()),
                    b.getVoidAt() == null ? "" : FMT.format(b.getVoidAt()),
                    nvl(b.getPetugasId()), nvl(b.getTitikKasirId()),
                    b.getWaktu() == null ? "" : FMT.format(b.getWaktu())));
        }
        return berkas(sekolahId, "Pembatalan Kasir", label, header, baris);
    }

    private HasilEkspor eksporPenjualanDimensi(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                               OffsetDateTime sampai, String label, String judul,
                                               String kolomNama, List<BarisPenjualanDimensi> data) {
        if (!bolehLihatLaba()) {
            data = LaporanMasking.tanpaLabaDimensi(data);
        }
        List<String> header = List.of("ID", kolomNama, "Jumlah Transaksi", "Nilai", "Harga Modal", "Keuntungan");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisPenjualanDimensi b : daftarAman(data)) {
            baris.add(baris(nvl(b.kunciId()), nvl(b.nama()), b.jumlahTransaksi(),
                    b.nilai(), b.hpp(), b.labaKotor()));
        }
        return berkas(sekolahId, judul, label, header, baris);
    }

    /**
     * Ekspor <b>penjualan per kasir</b> (PRD §9.5, issue #227): grouping per
     * titik kasir + petugas. Rekap sama dengan endpoint
     * {@code GET /api/laporan/penjualan/kasir}.
     */
    private HasilEkspor eksporPenjualanKasir(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                             OffsetDateTime sampai, String label) {
        List<BarisPenjualanKasir> data =
                daftarAman(penjualan.penjualanPerKasir(sekolahId, tgl, dari, sampai));
        List<String> header = List.of("ID Titik", "Titik Kasir", "ID Petugas", "Petugas",
                "Jumlah Transaksi", "Total Penjualan (Sebelum Refund)", "Nilai Refund", "Total Penjualan Akhir");
        List<List<Object>> baris = new ArrayList<>();
        for (BarisPenjualanKasir b : data) {
            baris.add(baris(nvl(b.titikKasirId()), nvl(b.namaTitikKasir()),
                    nvl(b.petugasId()), nvl(b.petugas()), b.jumlahTransaksi(),
                    b.penjualanBruto(), b.nilaiVoid(), b.penjualanBersih()));
        }
        return berkas(sekolahId, "Penjualan per Kasir", label, header, baris);
    }

    /**
     * Ekspor <b>Setoran kas TU</b> (PRD §9.5, issue #143): rekap top-up tunai per
     * petugas pada tanggal laporan + uang disetor + <b>selisih</b> (positif =
     * kurang setor). Rekap sama dengan endpoint {@code GET /api/laporan/setoran-tu}.
     */
    private HasilEkspor eksporSetoran(Long sekolahId, LocalDate tgl, String label) {
        List<RekapSetoranItem> data = daftarAman(setoran.laporanSetoran(sekolahId, tgl));
        List<String> header = List.of("Tanggal", "Petugas ID", "Total Top-up Tunai",
                "Jumlah Disetor", "Selisih", "Berita Acara");
        List<List<Object>> baris = new ArrayList<>();
        for (RekapSetoranItem b : data) {
            baris.add(baris(
                    b.getTanggal() == null ? "" : b.getTanggal().toString(),
                    nvl(b.getPetugasId()), b.getTotalTopup(), b.getJumlahDisetor(),
                    b.getSelisih(), nvl(b.getReferensiId())));
        }
        return berkas(sekolahId, "Laporan Setoran TU", label, header, baris);
    }

    /**
     * Ekspor <b>Per siswa</b> (PRD §9.5, issue #144): riwayat lengkap satu subjek
     * (SISWA/KARTU_TAMU) pada periode — <b>ringkasan</b> + daftar <b>transaksi</b>
     * + <b>mutasi saldo</b> dalam satu sheet (tiga bagian). Menutup celah "semua
     * laporan dapat diekspor" (§9.5) karena laporan ini sebelumnya tak terdaftar
     * di {@link JenisLaporan}/{@link LaporanExportService}.
     *
     * <p>{@code siswaId} <b>wajib</b> untuk jenis ini → 400 bila kosong.
     * Subjek laporan selalu {@code SISWA} sejak C.2b. Baris "Total Harga Modal" dan
     * kolom "Harga Modal" hanya ditulis untuk peran yang berhak melihat laba (issue #402).
     */
    private HasilEkspor eksporPerSiswa(Long sekolahId, Long siswaId,
                                        LocalDate tgl, OffsetDateTime dari, OffsetDateTime sampai,
                                        String label) {
        if (siswaId == null) {
            throw new InvalidOperationException(
                    "Ekspor laporan PER_SISWA membutuhkan parameter siswaId (PRD §9.5)");
        }
        SubjekTipe tipe = SubjekTipe.SISWA;
        LaporanPerSiswa r = siswa.laporanPerSiswa(sekolahId, siswaId, tgl, dari, sampai);
        if (r == null) {
            // #484: dulu NPE di r.saldo() → 500 tanpa pesan yang bisa ditindaklanjuti.
            throw new InvalidOperationException(
                    "Data laporan siswa #" + siswaId + " tidak tersedia untuk periode ini");
        }

        // HPP adalah data "Laba kotor" (PRD §9.5): Admin Sekolah tidak berhak.
        // Kolom/barisnya dihilangkan, bukan diisi 0 yang bisa dibaca sebagai modal nol.
        boolean lihatHpp = bolehLihatLaba();
        LaporanPerSiswa.Ringkasan ringkasanSiswa = r.ringkasan();
        List<List<Object>> ringkasan = new ArrayList<>();
        ringkasan.add(baris("Subjek", LabelLaporan.dari(tipe) + " #" + siswaId));
        ringkasan.add(baris("Saldo saat ini", r.saldo()));
        if (ringkasanSiswa != null) {
            ringkasan.add(baris("Jumlah transaksi sukses", ringkasanSiswa.jumlahTransaksiSukses()));
            ringkasan.add(baris("Nilai belanja sukses", ringkasanSiswa.nilaiBelanjaSukses()));
            ringkasan.add(baris("Jumlah transaksi batal/refund", ringkasanSiswa.jumlahTransaksiVoid()));
            ringkasan.add(baris("Nilai refund", ringkasanSiswa.nilaiVoid()));
            ringkasan.add(baris("Total top-up tunai", ringkasanSiswa.totalTopup()));
            if (lihatHpp) {
                ringkasan.add(baris("Total Harga Modal", nvl(ringkasanSiswa.totalHpp())));
            }
        }

        List<List<Object>> transaksi = new ArrayList<>();
        for (LaporanPerSiswa.BarisTransaksi t : daftarAman(r.transaksi())) {
            List<Object> baris = new ArrayList<>();
            baris.add(nvl(t.id()));
            baris.add(LabelLaporan.dari(t.status()));
            baris.add(t.total());
            if (lihatHpp) {
                baris.add(nvl(t.totalHpp()));
            }
            baris.add(nvl(t.petugasId()));
            baris.add(nvl(t.titikKasirId()));
            baris.add(nvl(t.alasanVoid()));
            baris.add(t.waktu() == null ? "" : FMT.format(t.waktu()));
            transaksi.add(baris);
        }

        List<List<Object>> mutasi = new ArrayList<>();
        for (LaporanPerSiswa.BarisMutasi m : daftarAman(r.mutasiSaldo())) {
            mutasi.add(baris(
                    nvl(m.id()),
                    LabelLaporan.dari(m.jenis()),
                    LabelLaporan.arahMutasi(m.arah()), m.nominal(), m.saldoSetelah(),
                    nvl(m.transaksiId()), nvl(m.keterangan()),
                    m.waktu() == null ? "" : FMT.format(m.waktu())));
        }

        List<String> headerTransaksi = new ArrayList<>(List.of("Transaksi ID", "Status", "Total"));
        if (lihatHpp) {
            headerTransaksi.add("Harga Modal");
        }
        headerTransaksi.addAll(List.of("Petugas", "Titik Kasir", "Alasan Batal/Refund", "Waktu"));
        List<ExcelWriter.Bagian> bagian = List.of(
                new ExcelWriter.Bagian(List.of("Metrik", "Nilai"), ringkasan),
                new ExcelWriter.Bagian(headerTransaksi, transaksi),
                new ExcelWriter.Bagian(List.of("Mutasi ID", "Jenis", "Arah", "Nominal",
                        "Saldo Setelah", "Transaksi ID", "Keterangan", "Waktu"), mutasi));

        ProfilSekolah profil = cariProfilSekolah(sekolahId);
        String judul = "Laporan Per Siswa - " + LabelLaporan.dari(tipe) + " " + siswaId;
        byte[] isi = excel.tulisBagian(judul, judul, profil.nama(), profil.alamat(), "Periode: " + label, bagian);
        String nama = judul.replaceAll("\\s+", "-").toLowerCase() + ".xlsx";
        return new HasilEkspor(nama, isi);
    }

    /**
     * Ekspor <b>riwayat transaksi keseluruhan</b> (seluruh subjek) — pasangan
     * berkas dari {@code GET /api/laporan/transaksi-keseluruhan} (SEC-RIW-03,
     * issue #398; ekspor ditambahkan di issue #465).
     *
     * <p>Endpoint JSON dibatasi 500 baris, sedangkan berkas dipakai untuk
     * audit/rekonsiliasi: di sini seluruh halaman dijelajah agar tidak ada baris
     * yang hilang tanpa penanda (pola yang sama dengan ekspor stok, kerugian
     * stok, dan pembatalan).
     *
     * <p><b>SEC-03 (#388):</b> karena cap 500 baris dihapus di jalur ini,
     * periode <b>wajib</b> dibatasi di sini lewat {@link LaporanHelper#rentang} —
     * tanpa periode → hari ini, rentang terbalik atau &gt; {@code MAKS_HARI}
     * (366 hari) → 400. Tanpa ini, permintaan tanpa parameter akan menjelajah
     * seluruh riwayat tenant (full scan) dan berkas bisa menghabiskan memori.
     * Rentang efektif yang sama dipakai untuk data <b>dan</b> label metadata
     * agar isi berkas tidak berbeda dari periode yang tertulis.
     */
    private HasilEkspor eksporRiwayatTransaksi(Long sekolahId, LocalDate tgl, OffsetDateTime dari,
                                               OffsetDateTime sampai) {
        OffsetDateTime[] rentang = LaporanHelper.rentang(jam, tgl, dari, sampai);
        String label = labelPeriodeEfektif(rentang[0], rentang[1]);

        List<String> header = List.of("Waktu", "No. Transaksi", "NIS", "Nama Siswa", "Kelas",
                "Jenis Mutasi", "Arah", "Nominal", "Saldo Setelah", "Titik Kasir", "Petugas");
        return berkasMengalir(sekolahId, "Riwayat Transaksi", label, header,
                barisRiwayatTransaksi(sekolahId, rentang[0], rentang[1]));
    }

    /**
     * Baris ekspor riwayat transaksi sebagai {@link Iterable} <b>malas</b>
     * (issue #488): setiap halaman query diambil saat penulis Excel memintanya,
     * lalu dilepas setelah ditulis — tidak ada {@code data.addAll(...)} yang
     * menahan seluruh hasil di heap.
     *
     * <p>Iterable ini satu kali pakai per iterasi: memanggil {@code iterator()}
     * dua kali akan mengulang query dari halaman 0 (perilaku aman untuk
     * {@code SXSSFWorkbook} yang hanya melakukan satu lintasan). Halaman
     * berhenti saat jumlah baris &lt; {@link UkuranHalaman#UKURAN_MAKS}; urutan
     * query stabil ({@code waktu DESC, id DESC}) sama seperti versi lama.
     *
     * <p>Melebihi {@code kantin.laporan.ekspor-baris-maks} (default 100.000)
     * melempar {@link InvalidOperationException} saat baris ke-{@code n+1}
     * diminta → pemanggil menerima 400 "persempit periode", bukan berkas
     * terpotong. Exception terjadi sebelum berkas dikembalikan, dan
     * {@code SXSSFWorkbook.dispose()} tetap membersihkan berkas sementara.
     *
     * @param sekolahId tenant pemanggil
     * @param awal      batas bawah rentang efektif (inklusif)
     * @param akhir     batas atas rentang efektif (eksklusif)
     * @return iterable baris siap tulis
     * @throws InvalidOperationException saat jumlah baris melebihi batas ekspor
     */
    private Iterable<List<Object>> barisRiwayatTransaksi(Long sekolahId,
                                                         OffsetDateTime awal,
                                                         OffsetDateTime akhir) {
        return () -> new Iterator<>() {
            private int nomorHalaman;
            private int jumlahBaris;
            private Iterator<LaporanRiwayatKeseluruhanItem> isi = List.<LaporanRiwayatKeseluruhanItem>of().iterator();
            private boolean selesai;

            @Override
            public boolean hasNext() {
                if (isi.hasNext()) {
                    return true;
                }
                if (selesai) {
                    return false;
                }
                List<LaporanRiwayatKeseluruhanItem> halaman = siswa.riwayatKeseluruhan(
                        sekolahId, null, awal, akhir,
                        PageRequest.of(nomorHalaman++, UkuranHalaman.UKURAN_MAKS));
                // #484: service domain boleh mengembalikan null — itu berarti
                // "tidak ada data", bukan NPE di tengah penulisan berkas.
                List<LaporanRiwayatKeseluruhanItem> isiHalaman = daftarAman(halaman);
                selesai = isiHalaman.size() < UkuranHalaman.UKURAN_MAKS;
                isi = isiHalaman.iterator();
                return isi.hasNext();
            }

            @Override
            public List<Object> next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                if (++jumlahBaris > eksporBarisMaks) {
                    throw new InvalidOperationException("Ekspor riwayat transaksi melebihi "
                            + eksporBarisMaks + " baris. Persempit periode ekspor.");
                }
                return barisRiwayat(isi.next());
            }
        };
    }

    /**
     * Ubah satu item riwayat menjadi baris sel Excel (11 kolom).
     *
     * <p>Memakai helper {@code baris(...)} (di atas {@link Arrays#asList}) — bukan
     * {@code List.of} — karena beberapa nilai (NIS, kelas, titik kasir, petugas)
     * boleh {@code null} dan harus menjadi string kosong, bukan
     * {@code NullPointerException} (#484).
     *
     * @param b item riwayat transaksi/mutasi saldo
     * @return baris siap tulis
     */
    private static List<Object> barisRiwayat(LaporanRiwayatKeseluruhanItem b) {
        return baris(
                b.waktu() == null ? "" : FMT.format(b.waktu()),
                nvl(b.referensiId()),
                nvl(b.siswaNis()),
                nvl(b.siswaNama()),
                nvl(b.siswaKelas()),
                LabelLaporan.mutasiSaldo(b.jenis()),
                LabelLaporan.arahMutasi(b.arah()),
                b.nominal(),
                b.saldoSetelah(),
                nvl(b.titikKasir()),
                nvl(b.petugas()));
    }

    // ────────────────────────────────────────────────────────────────

    private HasilEkspor berkas(Long sekolahId, String judul, String label, List<String> header,
                               List<List<Object>> baris) {
        return berkas(sekolahId, judul, label, header, baris, null, null);
    }

    /**
     * Tulis berkas Excel dengan data mengalir ({@link ExcelWriter#tulisMengalir}).
     *
     * <p>Metadata sama dengan {@link #berkas(Long, String, String, List, List)} agar
     * kop dan label periode konsisten; bedanya baris tidak ditampung di memori.
     *
     * @param baris iterable baris data (boleh malas / satu kali pakai)
     */
    private HasilEkspor berkasMengalir(Long sekolahId, String judul, String label,
                                       List<String> header, Iterable<List<Object>> baris) {
        ProfilSekolah profil = cariProfilSekolah(sekolahId);
        List<String> metadata = List.of(
                "Tanggal Cetak: " + FMT_CETAK.format(jam.sekarang()),
                "Periode Laporan: " + label);
        byte[] isi = excel.tulisMengalir(judul, judul, profil.nama(), profil.alamat(),
                metadata, header, baris, null, null);
        String nama = namaBerkas(judul, label, sekolahId);
        return new HasilEkspor(nama, isi);
    }

    /**
     * Nama berkas unduhan: slug judul + periode + id sekolah, mis.
     * {@code cek-selisih-uang-18-12-2026-sekolah1.xlsx}.
     *
     * <p>Tanpa periode &amp; sekolah, dua ekspor berbeda (beda tanggal atau beda
     * sekolah) memakai nama yang sama sehingga berkas lama bisa terbuka keliru
     * di folder unduhan (keluhan "isi Excel kosong" 2026-12-18).
     */
    private static String namaBerkas(String judul, String label, Long sekolahId) {
        String dasar = judul.replaceAll("\\s+", "-").toLowerCase(java.util.Locale.ROOT);
        String periode = label == null ? "" : label.replaceAll("[^0-9A-Za-z]+", "-")
                .replaceAll("^-+|-+$", "").toLowerCase(java.util.Locale.ROOT);
        if (periode.length() > 32) {
            periode = periode.substring(0, 32).replaceAll("-+$", "");
        }
        StringBuilder sb = new StringBuilder(dasar);
        if (!periode.isBlank()) {
            sb.append('-').append(periode);
        }
        if (sekolahId != null) {
            sb.append("-sekolah").append(sekolahId);
        }
        return sb.append(".xlsx").toString();
    }


    /**
     * Tulis berkas Excel dengan metadata dua baris, baris total, dan catatan kaki opsional.
     *
     * <p>Metadata memakai jam sekolah dari {@link JamKantin}, bukan {@code LocalDate.now()},
     * supaya export mengikuti zona waktu kantin (PRD §11.9).
     */
    private HasilEkspor berkas(Long sekolahId, String judul, String label, List<String> header,
                               List<List<Object>> baris, List<Object> barisTotal,
                               String catatanKaki) {
        ProfilSekolah profil = cariProfilSekolah(sekolahId);
        List<String> metadata = List.of(
                "Tanggal Cetak: " + FMT_CETAK.format(jam.sekarang()),
                "Periode Laporan: " + label);
        byte[] isi = excel.tulis(judul, judul, profil.nama(), profil.alamat(),
                metadata, header, baris, barisTotal, catatanKaki);
        String nama = namaBerkas(judul, label, sekolahId);
        return new HasilEkspor(nama, isi);
    }

    private HasilEkspor berkas(String judul, String label, List<String> header,
                               List<List<Object>> baris) {
        return berkas(null, judul, label, header, baris);
    }

    /** Setter opsional — dipakai Spring dan unit test ekspor koreksi saldo (#494). */
    @Autowired(required = false)
    public void setSaldoOperasi(SaldoOperasiService saldoOperasi) {
        this.saldoOperasi = saldoOperasi;
    }

    /**
     * Ekspor <b>penyesuaian/koreksi saldo bendahara</b> (PRD §9.2, issue #494) —
     * pasangan ekspor {@code GET /api/saldo/koreksi}.
     *
     * <p>Filter mengikuti endpoint JSON: {@code tanggal} opsional (kosong =
     * semua periode) dan {@code siswaId} opsional. Data diambil per halaman
     * (maks {@link UkuranHalaman#UKURAN_MAKS}) agar ekspor tidak terpotong
     * batas satu query — pola yang sama dengan laporan lain (#375/#397).
     *
     * <p>Arah mutasi ditulis lewat {@link LabelLaporan} ("Kredit (Masuk)" /
     * "Debit (Keluar)"), bukan nama enum (#486).
     */
    private HasilEkspor eksporKoreksiSaldo(Long sekolahId, LocalDate tanggal, Long siswaId, String label) {
        if (saldoOperasi == null) {
            throw new InvalidOperationException(
                    "Ekspor koreksi saldo belum tersedia pada konteks ini.");
        }
        List<MutasiKoreksiItem> data = new ArrayList<>();
        int nomorHalaman = 0;
        HalamanResponse<MutasiKoreksiItem> halaman;
        do {
            halaman = saldoOperasi.daftarKoreksi(sekolahId, tanggal, siswaId, nomorHalaman,
                    UkuranHalaman.UKURAN_MAKS);
            if (halaman != null && halaman.getItems() != null) {
                data.addAll(halaman.getItems());
            }
            nomorHalaman++;
        } while (halaman != null && nomorHalaman < halaman.getTotalHalaman());

        List<String> header = List.of("Waktu", "Ref ID", "Siswa ID", "Arah", "Nominal",
                "Saldo Sebelum", "Saldo Setelah", "Alasan", "Bendahara ID");
        List<List<Object>> baris = new ArrayList<>();
        for (MutasiKoreksiItem b : data) {
            baris.add(baris(
                    b.getWaktu() == null ? "" : FMT.format(b.getWaktu()),
                    nvl(b.getReferensiId()),
                    nvl(b.getSiswaId()),
                    LabelLaporan.dari(b.getArah()),
                    b.getNominal(),
                    b.getSaldoSebelum(),
                    b.getSaldoSetelah(),
                    nvl(b.getKeterangan()),
                    nvl(b.getAktorId())));
        }
        // Tanggal kosong = seluruh periode (sama seperti endpoint data).
        String labelEfektif = tanggal == null ? "Semua Periode" : label;
        return berkas(sekolahId, "Laporan Penyesuaian Saldo", labelEfektif, header, baris);
    }

    private String labelPeriode(LocalDate tanggal, OffsetDateTime dari, OffsetDateTime sampai) {
        if (dari != null && sampai != null) {
            return FMT.format(dari) + " s/d " + FMT.format(sampai);
        }
        LocalDate tgl = (tanggal != null) ? tanggal : jam.hariIni();
        return tgl.format(FMT_TANGGAL);
    }

    /**
     * Label periode untuk berkas yang datanya sudah dibatasi ke rentang efektif
     * ({@link LaporanHelper#rentang}) — supaya metadata "Periode Laporan" selalu
     * cocok dengan isi berkas (SEC-03, #465).
     *
     * <p>Rentang satu hari penuh ditulis sebagai tanggal saja ({@code 27-11-2026});
     * selain itu ditulis lengkap dengan jam agar batas atas setengah terbuka
     * tidak menyesatkan.
     */
    private static String labelPeriodeEfektif(OffsetDateTime awal, OffsetDateTime akhir) {
        boolean satuHariPenuh = akhir.equals(awal.plusDays(1))
                && LocalTime.MIDNIGHT.equals(awal.toLocalTime());
        return satuHariPenuh
                ? FMT_TANGGAL.format(awal)
                : FMT.format(awal) + " s/d " + FMT.format(akhir);
    }

    private static Object nvl(Object v) {
        return v == null ? "" : v;
    }

    /**
     * Satu baris Excel yang <b>toleran null</b> (issue #484).
     *
     * <p>{@code List.of(...)} menolak elemen null, sehingga satu field boxed yang
     * null — mis. {@code hargaSatuan} pada laporan per kategori, {@code totalHpp}
     * yang disamarkan untuk Admin Sekolah, atau {@code voidAt} transaksi yang
     * dibatalkan manual — melempar NPE di tengah pipeline dan berakhir sebagai
     * HTTP 500. {@code Arrays.asList} menerima null; {@link ExcelWriter} sudah
     * menulis sel kosong untuk nilai null.
     */
    private static List<Object> baris(Object... nilai) {
        return Arrays.asList(nilai);
    }

    /**
     * Service domain boleh mengembalikan {@code null} untuk "tidak ada data"
     * (mis. repositori mengembalikan null saat tidak ada baris). Pipeline ekspor
     * memperlakukannya sebagai daftar kosong — bukan NPE → 500 (issue #484).
     */
    private static <T> List<T> daftarAman(List<T> data) {
        return data == null ? List.of() : data;
    }

    /**
     * Pastikan agregat yang dipakai pembangun baris tidak null; bila null,
     * tolak dengan pesan ramah (400) alih-alih NPE → 500 (issue #484).
     */
    private static <T> T wajib(T nilai, String apa) {
        if (nilai == null) {
            throw new InvalidOperationException(
                    "Data laporan " + apa + " tidak tersedia untuk periode ini. "
                            + "Coba pilih periode lain atau hubungi admin bila berulang.");
        }
        return nilai;
    }
}
