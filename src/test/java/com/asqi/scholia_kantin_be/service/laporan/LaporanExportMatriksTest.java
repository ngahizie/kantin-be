package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.component.exception.ForbiddenException;
import com.asqi.scholia_kantin_be.controller.laporan.LaporanController;
import com.asqi.scholia_kantin_be.service.saldo.SaldoOperasiService;
import com.asqi.scholia_kantin_be.dto.laporan.BarisBarangMasuk;
import com.asqi.scholia_kantin_be.dto.laporan.BarisKerugianStok;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPembatalanKasir;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualan;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualanDimensi;
import com.asqi.scholia_kantin_be.dto.laporan.BarisPenjualanKasir;
import com.asqi.scholia_kantin_be.dto.laporan.BarisStok;
import com.asqi.scholia_kantin_be.dto.laporan.KartuStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.LaporanPerSiswa;
import com.asqi.scholia_kantin_be.dto.laporan.LaporanRiwayatKeseluruhanItem;
import com.asqi.scholia_kantin_be.dto.laporan.MutasiStokItem;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanPenjualan;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanRekonsiliasi;
import com.asqi.scholia_kantin_be.dto.laporan.RingkasanSaldoMengendap;
import com.asqi.scholia_kantin_be.dto.umum.RekapSetoranItem;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.ArahStok;
import com.asqi.scholia_kantin_be.dto.saldo.MutasiKoreksiItem;
import com.asqi.scholia_kantin_be.dto.umum.HalamanResponse;
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.enums.StatusTransaksi;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.helper.JamKantin;
import com.asqi.scholia_kantin_be.security.AksesLaporan;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Matriks ekspor laporan (issue #471).
 *
 * <p><b>Masalah yang dikunci:</b> {@code LaporanExportService.ekspor(...)} adalah
 * {@code switch} atas seluruh {@link JenisLaporan}. Uji lain memakai {@code ExcelWriter}
 * tiruan (hanya memeriksa header/baris yang <i>dikirim</i>) atau menguji writer
 * langsung tanpa lewat {@code switch}. Akibatnya satu cabang bisa menghasilkan
 * sheet kosong/rusak tanpa ada uji yang gagal — gejalanya baru terlihat sebagai
 * "Ekspor Excel gagal" di lapangan.
 *
 * <p>Kelas ini menutup celah itu:
 * <ol>
 *   <li>{@link #setiapJenisMenghasilkanBerkasTerbaca} — untuk <b>setiap</b> jenis,
 *       {@code ekspor(...)} dijalankan dengan {@link ExcelWriter} <b>nyata</b>, lalu
 *       byte hasilnya dibuka kembali dengan Apache POI ({@link XSSFWorkbook}) dan
 *       diperiksa: kop judul + nama sekolah, header kolom yang diharapkan, dan
 *       minimal satu baris data.</li>
 *   <li>{@link #matriksPeran} — matriks seluruh jenis × peran di level controller:
 *       peran yang terdaftar di {@link AksesLaporan} → tidak melempar; peran lain
 *       → {@link ForbiddenException} (403) sebelum data disentuh.</li>
 * </ol>
 */
@DisplayName("#471 — matriks ekspor: seluruh JenisLaporan × peran (POI + 403)")
class LaporanExportMatriksTest {

    private static final long SEKOLAH_ID = 7L;
    private static final Long MENU_ID = 55L;
    private static final Long SISWA_ID = 1001L;
    private static final OffsetDateTime WAKTU =
            OffsetDateTime.parse("2026-11-27T08:00:00+07:00");

    private final LaporanPenjualanService penjualan = mock(LaporanPenjualanService.class);
    private final LaporanSaldoService saldo = mock(LaporanSaldoService.class);
    private final LaporanStokService stok = mock(LaporanStokService.class);
    private final LaporanPembatalanService pembatalan = mock(LaporanPembatalanService.class);
    private final LaporanSiswaService siswa = mock(LaporanSiswaService.class);
    private final LaporanSetoranService setoran = mock(LaporanSetoranService.class);
    private final JamKantin jam = mock(JamKantin.class);
    private final SaldoOperasiService saldoOperasi = mock(SaldoOperasiService.class);

    /** Writer nyata — inti issue #471: berkas harus benar-benar terbentuk. */
    private final ExcelWriter excel = new ExcelWriter();

    private LaporanExportService service;
    private LaporanController controller;

    @BeforeEach
    void siap() {
        service = new LaporanExportService(penjualan, saldo, stok, pembatalan, siswa,
                setoran, excel, jam, null);
        service.setSaldoOperasi(saldoOperasi);
        controller = new LaporanController(penjualan, saldo, stok, pembatalan, siswa,
                setoran, service);

        when(jam.hariIni()).thenReturn(LocalDate.of(2026, 11, 27));
        when(jam.zona()).thenReturn(ZoneId.of("Asia/Jakarta"));
        when(jam.sekarang()).thenReturn(WAKTU);

        stubSatuBarisPerJenis();
        masuk(AktorKantin.TU_SEKOLAH);
    }

    @AfterEach
    void bersih() {
        TenantContext.clear();
    }

    // ────────────────────────────────────────────────────────────────
    // 1. Berkas nyata & terbaca POI
    // ────────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0}")
    @EnumSource(JenisLaporan.class)
    @DisplayName("setiap jenis menghasilkan .xlsx valid: kop, header kolom, dan minimal 1 baris data")
    void setiapJenisMenghasilkanBerkasTerbaca(JenisLaporan jenis) throws Exception {
        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID, jenis,
                null, null, null, MENU_ID, SISWA_ID);

        assertThat(hasil.namaBerkas())
                .as("%s: nama berkas", jenis)
                .endsWith(".xlsx");
        assertThat(hasil.isi())
                .as("%s: isi berkas tidak boleh kosong", jenis)
                .isNotEmpty();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            assertThat(wb.getNumberOfSheets()).as("%s: jumlah sheet", jenis).isEqualTo(1);

            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).as("%s: jumlah baris", jenis).isGreaterThan(0);

            // Kop 3 baris: judul laporan, nama sekolah, alamat.
            assertThat(teks(sheet.getRow(0), 1)).as("%s: kop judul", jenis).isNotBlank();
            assertThat(teks(sheet.getRow(1), 1)).as("%s: kop nama sekolah", jenis).isNotBlank();

            int barisHeader = cariBarisHeader(sheet, headerDiharapkan(jenis));
            assertThat(barisHeader)
                    .as("%s: header kolom %s tidak ditemukan di sheet", jenis, headerDiharapkan(jenis))
                    .isGreaterThanOrEqualTo(0);
            assertThat(adaBarisData(sheet, barisHeader))
                    .as("%s: minimal satu baris data di bawah header", jenis)
                    .isTrue();
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 2. Matriks peran di level controller (200 vs 403)
    // ────────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0} × {1}")
    @MethodSource("matriksJenisPeran")
    @DisplayName("peran terdaftar lolos, peran lain ditolak 403 sebelum menyentuh data")
    void matriksPeran(JenisLaporan jenis, AktorKantin peran) {
        masuk(peran);

        if (AksesLaporan.boleh(jenis, peran)) {
            assertThatNoException()
                    .as("ekspor %s untuk %s harus diizinkan", jenis, peran)
                    .isThrownBy(() -> controller.ekspor(jenis, null, null, null, MENU_ID, SISWA_ID));
        } else {
            assertThatThrownBy(() -> controller.ekspor(jenis, null, null, null, MENU_ID, SISWA_ID))
                    .as("ekspor %s untuk %s harus 403", jenis, peran)
                    .isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("tidak berhak mengekspor");
        }
    }

    static Stream<Arguments> matriksJenisPeran() {
        List<Arguments> pasangan = new ArrayList<>();
        for (JenisLaporan jenis : JenisLaporan.values()) {
            for (AktorKantin peran : AktorKantin.values()) {
                pasangan.add(Arguments.of(jenis, peran));
            }
        }
        return pasangan.stream();
    }

    // ────────────────────────────────────────────────────────────────
    // Fixture: satu baris data untuk setiap jenis
    // ────────────────────────────────────────────────────────────────

    private void stubSatuBarisPerJenis() {
        when(penjualan.ringkasanPenjualan(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanPenjualan(WAKTU, WAKTU.plusDays(1),
                        3L, 90_000L, 1L, 5_000L, 85_000L, 40_000L, 45_000L, 52.94));
        when(penjualan.penjualanPerItem(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualan(55L, "Nasi Goreng", 2L, 30_000L,
                        15_000L, 9_000L, 40.0)));
        when(penjualan.penjualanPerKategori(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualan(3L, "Makanan", 2L, 30_000L,
                        null, 9_000L, 40.0)));
        when(penjualan.penjualanPerTitik(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanDimensi(1L, "Kasir Kelas 7",
                        3L, 90_000L, 40_000L, 45_000L)));
        when(penjualan.penjualanPerPetugas(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanDimensi(14L, "Rizky Pratama",
                        3L, 90_000L, 40_000L, 45_000L)));
        when(penjualan.penjualanPerKasir(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanKasir(1L, "Kasir Kelas 7", 14L,
                        "Rizky Pratama", 3L, 90_000L, 5_000L, 85_000L)));

        when(saldo.saldoMengendap(eq(SEKOLAH_ID)))
                .thenReturn(new RingkasanSaldoMengendap(50_000L, 50_000L, 3L));
        when(saldo.rekonsiliasi(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanRekonsiliasi(WAKTU, WAKTU.plusDays(1),
                        10_000L, 20_000L, 85_000L, 5_000L, 0L, 0L, 5_000L, 0L,
                        50_000L, 120_000L, 70_000L, 0L, true));

        when(stok.laporanStok(eq(SEKOLAH_ID), anyBoolean(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new BarisStok(MENU_ID, "Nasi Goreng", 3L,
                        20, 5, 9_000L, 180_000L, false, "Nasi Goreng", 20))));
        when(stok.kerugianStok(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new BarisKerugianStok(1L, WAKTU, MENU_ID,
                        "Nasi Goreng", "Makanan", "BARANG_RUSAK", 2, 9_000L, 18_000L,
                        "Rusak saat penyimpanan", "BA-001", "Rizky Pratama"))));
        when(stok.barangMasuk(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisBarangMasuk(1L, MENU_ID, WAKTU,
                        JenisMutasiStok.BARANG_MASUK, ArahStok.MASUK, 10, 20, 9_000L,
                        9_000L, "PO-001", "Restock mingguan", "Deryl Fabiensyah")));
        when(stok.kartuStokItemLengkap(eq(SEKOLAH_ID), eq(MENU_ID)))
                .thenReturn(new KartuStokItem(MENU_ID, "Nasi Goreng", "porsi", 20,
                        List.of(new KartuStokItem.BarisMutasi(1L, WAKTU,
                                JenisMutasiStok.BARANG_MASUK, ArahStok.MASUK, 10, 20,
                                9_000L, 9_000L, "PO-001", "Restock mingguan",
                                "Deryl Fabiensyah"))));
        // #498: ekspor lintas menu memakai paginasi — satu baris sudah cukup.
        when(stok.mutasiStokLintasMenu(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new MutasiStokItem(WAKTU, MENU_ID,
                        "Nasi Goreng", JenisMutasiStok.BARANG_MASUK, ArahStok.MASUK, 10, 20,
                        9_000L, 9_000L, "PO-001", "Restock mingguan", "Deryl Fabiensyah"))));

        when(pembatalan.pembatalanKasir(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(BarisPembatalanKasir.builder()
                        .transaksiId(900L)
                        .subjekTipe(SubjekTipe.SISWA)
                        .siswaId(SISWA_ID)
                        .siswaNama("Aisyah Putri")
                        .siswaNis("1001")
                        .siswaKelas("7A")
                        .kartuUid("****C3D4")
                        .total(15_000L)
                        .alasanVoid("Kartu dipakai bukan pemiliknya")
                        .voidAt(WAKTU)
                        .voidOleh(14L)
                        .petugasId(14L)
                        .titikKasirId(1L)
                        .titikKasirNama("Kasir Kelas 7")
                        .waktu(WAKTU)
                        .build()));

        when(setoran.laporanSetoran(eq(SEKOLAH_ID), any()))
                .thenReturn(List.of(RekapSetoranItem.builder()
                        .petugasId(12L)
                        .tanggal(LocalDate.of(2026, 11, 27))
                        .totalTopup(200_000L)
                        .jumlahDisetor(150_000L)
                        .selisih(50_000L)
                        .referensiId("BA-002")
                        .build()));

        when(siswa.laporanPerSiswa(eq(SEKOLAH_ID), eq(SISWA_ID), any(), any(), any()))
                .thenReturn(new LaporanPerSiswa(SubjekTipe.SISWA, SISWA_ID, 35_000L, "27-11-2026",
                        new LaporanPerSiswa.Ringkasan(3L, 85_000L, 1L, 5_000L, 200_000L, 40_000L),
                        List.of(new LaporanPerSiswa.BarisTransaksi(900L, StatusTransaksi.SUKSES,
                                15_000L, 9_000L, 14L, 1L, null, WAKTU)),
                        List.of(new LaporanPerSiswa.BarisMutasi(1L, JenisMutasiSaldo.PENJUALAN,
                                "DEBIT", 15_000L, 35_000L, 900L, "Belanja kantin", WAKTU))));

        when(saldoOperasi.daftarKoreksi(eq(SEKOLAH_ID), any(), any(), anyInt(), anyInt()))
                .thenReturn(HalamanResponse.<MutasiKoreksiItem>builder()
                        .items(List.of(MutasiKoreksiItem.builder()
                                .id(1L)
                                .waktu(WAKTU)
                                .subjekTipe(SubjekTipe.SISWA)
                                .siswaId(SISWA_ID)
                                .arah(ArahMutasi.KREDIT)
                                .nominal(10_000L)
                                .saldoSebelum(5_000L)
                                .saldoSetelah(15_000L)
                                .keterangan("Koreksi salah input")
                                .referensiId("BA-KOR-1")
                                .aktorId(12L)
                                .build()))
                        .total(1)
                        .halaman(0)
                        .ukuran(200)
                        .totalHalaman(1)
                        .build());

        when(siswa.riwayatKeseluruhan(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(new LaporanRiwayatKeseluruhanItem("1", WAKTU, "PENJUALAN",
                        "DEBIT", 15_000L, 35_000L, "Kasir Kelas 7", "Rizky Pratama",
                        "TRX-1", "Belanja kantin", List.of(), SISWA_ID, "Aisyah Putri",
                        "1001", "7A")));
    }

    // ────────────────────────────────────────────────────────────────
    // Util POI
    // ────────────────────────────────────────────────────────────────

    /**
     * Kolom header yang wajib ada untuk tiap jenis — mengikuti tabel di
     * {@code LaporanExportService} dan tampilan FE. Sengaja hanya token kunci,
     * bukan seluruh header, agar label boleh dirapikan tanpa mematahkan uji ini.
     */
    private static List<String> headerDiharapkan(JenisLaporan jenis) {
        return switch (jenis) {
            case PENJUALAN, PER_SISWA -> List.of("Metrik", "Nilai");
            case PENJUALAN_ITEM -> List.of("ID", "Item", "Qty");
            case PENJUALAN_KATEGORI -> List.of("ID", "Kategori", "Qty");
            case SALDO_MENGENDAP -> List.of("Kategori", "Jumlah Subjek", "Saldo");
            case REKONSILIASI -> List.of("Rincian Catatan Uang", "Arah", "Nominal (Rp)");
            case STOK -> List.of("Menu ID", "Nama", "Stok", "Total Nilai Stok");
            case KERUGIAN_STOK -> List.of("Waktu", "Nama Menu", "Total Nilai");
            case BARANG_MASUK -> List.of("Waktu", "Menu ID", "Qty");
            case PEMBATALAN -> List.of("Transaksi ID", "Subjek", "Total");
            case PENJUALAN_TITIK -> List.of("Titik", "Jumlah Transaksi", "Nilai");
            case PENJUALAN_PETUGAS -> List.of("Petugas", "Jumlah Transaksi", "Nilai");
            case PENJUALAN_KASIR -> List.of("Titik Kasir", "Petugas", "Jumlah Transaksi");
            case KARTU_STOK -> List.of("Waktu", "Jenis", "Arah", "Stok Setelah");
            case MUTASI_STOK -> List.of("Waktu", "Menu", "Jenis", "Arah", "Stok Setelah");
            case SETORAN_TU -> List.of("Tanggal", "Petugas ID", "Selisih");
            case RIWAYAT_TRANSAKSI -> List.of("Waktu", "No. Transaksi", "NIS", "Petugas");
            case KOREKSI_SALDO -> List.of("Waktu", "Ref ID", "Siswa ID", "Arah");
        };
    }

    /** Indeks baris pertama yang memuat semua token header; {@code -1} bila tidak ada. */
    private static int cariBarisHeader(Sheet sheet, List<String> token) {
        for (int r = 0; r <= sheet.getLastRowNum(); r++) {
            List<String> isi = teksBaris(sheet.getRow(r));
            if (isi.containsAll(token)) {
                return r;
            }
        }
        return -1;
    }

    /** Apakah ada minimal satu sel non-blank setelah baris header. */
    private static boolean adaBarisData(Sheet sheet, int barisHeader) {
        for (int r = barisHeader + 1; r <= sheet.getLastRowNum(); r++) {
            if (!teksBaris(sheet.getRow(r)).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> teksBaris(Row row) {
        List<String> hasil = new ArrayList<>();
        if (row == null) {
            return hasil;
        }
        for (Cell cell : row) {
            String teks = teks(cell);
            if (!teks.isBlank()) {
                hasil.add(teks);
            }
        }
        return hasil;
    }

    private static String teks(Row row, int kolom) {
        return row == null ? "" : teks(row.getCell(kolom));
    }

    private static String teks(Cell cell) {
        if (cell == null) {
            return "";
        }
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue().trim();
            case NUMERIC -> String.valueOf((long) cell.getNumericCellValue());
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            default -> "";
        };
    }

    private static void masuk(AktorKantin peran) {
        TenantContext.set(IdentitasKantin.builder()
                .userId("tester")
                .sekolahId(SEKOLAH_ID)
                .peran(peran)
                .build());
    }

    // ────────────────────────────────────────────────────────────────
    // 3. Label bahasa manusia (issue #486)
    // ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("#486: sel ekspor berisi label manusia, bukan nama enum/kode sistem")
    void labelManusiaPadaSel() throws Exception {
        assertTeks(JenisLaporan.KARTU_STOK, List.of("Barang Masuk", "Masuk"),
                List.of("BARANG_MASUK", "MASUK"));
        // #498: mutasi stok lintas menu juga memakai label manusia + nama menu.
        assertTeks(JenisLaporan.MUTASI_STOK,
                List.of("Barang Masuk", "Masuk", "Nasi Goreng"),
                List.of("BARANG_MASUK", "MASUK"));
        // BARANG_MASUK tidak mengekspor kolom jenis/arah (hanya qty & harga),
        // jadi tidak ada nilai enum yang perlu diterjemahkan di sana.
        assertTeks(JenisLaporan.KERUGIAN_STOK, List.of("Barang Rusak"),
                List.of("BARANG_RUSAK"));
        assertTeks(JenisLaporan.PEMBATALAN, List.of("Siswa"), List.of("SISWA"));
        assertTeks(JenisLaporan.PER_SISWA, List.of("Sukses", "Debit (Keluar)", "Siswa #" + SISWA_ID),
                List.of("SUKSES", "DEBIT"));
        assertTeks(JenisLaporan.RIWAYAT_TRANSAKSI, List.of("Penjualan", "Debit (Keluar)"),
                List.of("PENJUALAN", "DEBIT"));
        assertTeks(JenisLaporan.REKONSILIASI, List.of("Cocok"), List.of("YA", "TIDAK — PERIKSA!"));
        assertTeks(JenisLaporan.STOK, List.of("Tidak"), List.of());
        assertTeks(JenisLaporan.KOREKSI_SALDO, List.of("Kredit (Masuk)", "Koreksi salah input"),
                List.of("KREDIT"));
    }

    /** Seluruh teks sel pada sheet pertama — cukup untuk memeriksa label. */
    private void assertTeks(JenisLaporan jenis, List<String> wajib, List<String> terlarang) throws Exception {
        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID, jenis,
                null, null, null, MENU_ID, SISWA_ID);

        List<String> semua = new ArrayList<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                semua.addAll(teksBaris(sheet.getRow(r)));
            }
        }

        assertThat(semua).as("%s: label wajib ada", jenis).containsAll(wajib);
        if (!terlarang.isEmpty()) {
            assertThat(semua).as("%s: nilai mentah tidak boleh muncul", jenis)
                    .doesNotContainAnyElementsOf(terlarang);
        }
    }

    @Test
    @DisplayName("#498: MUTASI_STOK tanpa menuId & tanpa periode = semua menu, label 'Semua Periode'")
    void mutasiStokTanpaMenuId() throws Exception {
        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID,
                JenisLaporan.MUTASI_STOK, null, null, null, null, null);

        assertThat(hasil.namaBerkas()).isEqualTo("laporan-mutasi-stok-semua-periode-sekolah7.xlsx");
        List<String> semua = new ArrayList<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                semua.addAll(teksBaris(sheet.getRow(r)));
            }
            assertThat(cariBarisHeader(sheet, List.of("Waktu", "Menu", "Jenis", "Arah")))
                    .as("kolom Menu wajib ada pada ekspor lintas menu")
                    .isGreaterThanOrEqualTo(0);
        }
        assertThat(semua).anyMatch(teks -> teks.contains("Semua Periode"));
        assertThat(semua).doesNotContain("KARTU_STOK");

        // Tanpa filter waktu, service tidak boleh dipanggil dengan rentang sempit
        // "hari ini" — parameter dari/sampai harus tetap null.
        org.mockito.Mockito.verify(stok).mutasiStokLintasMenu(
                eq(SEKOLAH_ID), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                anyInt(), anyInt());
    }

    @Test
    @DisplayName("#567: REKONSILIASI — baris evaluasi konsisten dengan invariant semua waktu + nama berkas unik")
    void rekonsiliasiEvaluasiKonsisten() throws Exception {
        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID,
                JenisLaporan.REKONSILIASI, null, null, null, null, null);

        assertThat(hasil.namaBerkas()).isEqualTo("cek-selisih-uang-27-11-2026-sekolah7.xlsx");

        java.util.Map<String, String> nilai = new java.util.LinkedHashMap<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            int barisHeader = cariBarisHeader(sheet,
                    List.of("No", "Rincian Catatan Uang", "Arah", "Nominal (Rp)", "Keterangan"));
            assertThat(barisHeader).isGreaterThanOrEqualTo(0);

            int kolomRincian = -1;
            int kolomNominal = -1;
            for (Cell c : sheet.getRow(barisHeader)) {
                String t = teks(c);
                if (t.equals("Rincian Catatan Uang")) {
                    kolomRincian = c.getColumnIndex();
                }
                if (t.equals("Nominal (Rp)")) {
                    kolomNominal = c.getColumnIndex();
                }
            }
            assertThat(kolomRincian).isGreaterThanOrEqualTo(0);
            assertThat(kolomNominal).isGreaterThanOrEqualTo(0);

            for (int r = barisHeader + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                String label = teks(row, kolomRincian);
                if (!label.isBlank()) {
                    nilai.put(label, teks(row, kolomNominal));
                }
            }
        }

        // Fixture: topupOnline 10.000 + topupTunai 20.000 − refund 5.000
        assertThat(nilai.get("TOTAL ISI SALDO AKHIR (periode: Top-up - Refund)")).isEqualTo("25000");
        // Fixture: penjualan 85.000 − void 5.000
        assertThat(nilai.get("TOTAL PENJUALAN AKHIR (periode)")).isEqualTo("80000");
        assertThat(nilai.get("TOTAL PENAMBAHAN SALDO (semua waktu)")).isEqualTo("120000");
        assertThat(nilai.get("TOTAL PENGURANGAN SALDO (semua waktu)")).isEqualTo("70000");
        assertThat(nilai.get("SELISIH HITUNGAN UANG (semua waktu)")).isEqualTo("0");
        assertThat(nilai.get("Status Kecocokan")).isEqualTo("Cocok");

        // Invariant semua waktu yang dikunci: (kredit − debit) − saldo titipan = selisih
        long kredit = Long.parseLong(nilai.get("TOTAL PENAMBAHAN SALDO (semua waktu)"));
        long debit = Long.parseLong(nilai.get("TOTAL PENGURANGAN SALDO (semua waktu)"));
        long saldo = Long.parseLong(nilai.get("Total Saldo Siswa (Titipan)"));
        long selisih = Long.parseLong(nilai.get("SELISIH HITUNGAN UANG (semua waktu)"));
        assertThat((kredit - debit) - saldo).isEqualTo(selisih);
    }

    @Test
    @DisplayName("#494: KOREKSI_SALDO tanpa data tetap menghasilkan berkas valid dengan header")
    void koreksiSaldoTanpaData() throws Exception {
        when(saldoOperasi.daftarKoreksi(eq(SEKOLAH_ID), any(), any(), anyInt(), anyInt()))
                .thenReturn(HalamanResponse.<MutasiKoreksiItem>builder()
                        .items(List.of()).total(0).halaman(0).ukuran(200).totalHalaman(0).build());

        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID,
                JenisLaporan.KOREKSI_SALDO, null, null, null, null, null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(cariBarisHeader(sheet, List.of("Waktu", "Ref ID", "Siswa ID", "Arah")))
                    .as("header tetap ada walau data kosong")
                    .isGreaterThanOrEqualTo(0);
        }
    }
}
