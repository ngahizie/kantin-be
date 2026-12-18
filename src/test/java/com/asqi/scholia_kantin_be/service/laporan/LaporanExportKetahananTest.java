package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.component.exception.InvalidOperationException;
import com.asqi.scholia_kantin_be.service.saldo.SaldoOperasiService;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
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
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.helper.JamKantin;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.UncategorizedSQLException;

import java.io.ByteArrayInputStream;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ketahanan pipeline ekspor Excel (issue #484).
 *
 * <p><b>Masalah yang dikunci:</b> {@code GET /api/laporan/ekspor} menjawab
 * HTTP 500 "Terjadi kesalahan pada server" untuk sebagian data/periode, padahal
 * peran &amp; jenisnya sama dengan rekan tim yang berhasil. Penyebabnya bukan
 * RBAC (itu 403), melainkan exception tak tertangkap di tengah pipeline:
 * <ol>
 *   <li>{@code List.of(...)} pada pembangun baris menolak field boxed yang
 *       {@code null} (harga satuan laporan per kategori, HPP yang disamarkan
 *       untuk Admin Sekolah, {@code voidAt} transaksi tanpa jejak, dst.) →
 *       {@link NullPointerException} → 500.</li>
 *   <li>Service domain / repositori mengembalikan {@code null} untuk "tidak ada
 *       data" → NPE saat iterasi.</li>
 *   <li>Query dibatalkan {@code statement_timeout} PostgreSQL (SQLState 57014)
 *       tiba sebagai {@code UncategorizedSQLException} yang dulu tidak dipetakan
 *       ke 503.</li>
 * </ol>
 *
 * <p>Uji ini memakai {@link ExcelWriter} <b>nyata</b> supaya berkas hasilnya
 * benar-benar dibuka kembali dengan Apache POI — bukan hanya memeriksa argumen
 * mock.
 */
@DisplayName("#484 — ekspor laporan: data kosong, field null, dan kegagalan DB")
class LaporanExportKetahananTest {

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
    /** #494: ekspor KOREKSI_SALDO butuh sumber data koreksi. */
    private final SaldoOperasiService saldoOperasi = mock(SaldoOperasiService.class);

    /** Writer nyata: berkas harus benar-benar terbentuk, bukan sekadar dipanggil. */
    private final ExcelWriter excel = new ExcelWriter();

    private LaporanExportService service;

    @BeforeEach
    void siap() {
        service = new LaporanExportService(penjualan, saldo, stok, pembatalan, siswa,
                setoran, excel, jam, null);
        service.setSaldoOperasi(saldoOperasi);
        when(saldoOperasi.daftarKoreksi(any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(com.asqi.scholia_kantin_be.dto.umum.HalamanResponse
                        .<com.asqi.scholia_kantin_be.dto.saldo.MutasiKoreksiItem>builder()
                        .items(java.util.List.of()).total(0).halaman(0).ukuran(200)
                        .totalHalaman(0).build());
        when(jam.hariIni()).thenReturn(LocalDate.of(2026, 11, 27));
        when(jam.zona()).thenReturn(ZoneId.of("Asia/Jakarta"));
        when(jam.sekarang()).thenReturn(WAKTU);
        masuk(AktorKantin.TU_SEKOLAH);
    }

    @AfterEach
    void bersih() {
        TenantContext.clear();
    }

    // ────────────────────────────────────────────────────────────────
    // 1. Data kosong (0 baris) — bukan 500
    // ────────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0}")
    @EnumSource(JenisLaporan.class)
    @DisplayName("data kosong menghasilkan .xlsx valid berisi kop + header (bukan 500)")
    void dataKosongTetapMenghasilkanBerkas(JenisLaporan jenis) throws Exception {
        stubTanpaData();

        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID, jenis,
                null, null, null, MENU_ID, SISWA_ID);

        assertThat(hasil.isi()).as("%s: berkas kosong", jenis).isNotEmpty();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(teks(sheet.getRow(0), 1)).as("%s: kop judul", jenis).isNotBlank();
            // Kop (3 baris) + pemisah + metadata 2 baris + header tabel = minimal 7 baris.
            assertThat(sheet.getLastRowNum())
                    .as("%s: header tabel tidak ditulis saat data kosong", jenis)
                    .isGreaterThanOrEqualTo(6);
            // Metadata periode ditulis oleh kedua jalur writer ("Periode Laporan:" /
            // "Periode:" untuk laporan multi-bagian).
            assertThat(adaTeks(sheet, "Periode"))
                    .as("%s: metadata periode hilang", jenis)
                    .isTrue();
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 2. Field boxed null — dulu NPE (List.of) → 500
    // ────────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "{0}")
    @EnumSource(JenisLaporan.class)
    @DisplayName("baris berisi field null tetap diekspor (tidak NPE → 500)")
    void fieldNullTidakMelemparNpe(JenisLaporan jenis) throws Exception {
        masuk(AktorKantin.ADMIN_SEKOLAH); // peran tanpa hak laba → modal/HPP null
        stubDataPenuhNull();

        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID, jenis,
                null, null, null, MENU_ID, SISWA_ID);

        assertThat(hasil.namaBerkas()).as("%s: nama berkas", jenis).endsWith(".xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(1);
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 3. Parameter wajib → 400 dengan pesan ramah (bukan berkas kosong/500)
    // ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("KARTU_STOK tanpa menuId ditolak 400 (dulu: berkas kosong menyesatkan)")
    void kartuStokTanpaMenuIdDitolak() {
        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.KARTU_STOK,
                null, null, null, null, null))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("menuId");
    }

    @Test
    @DisplayName("KARTU_STOK untuk menu yang tidak ada dijawab 404 (sama dengan endpoint JSON)")
    void kartuStokMenuTidakDitemukanDitolak() {
        when(stok.kartuStokItemLengkap(eq(SEKOLAH_ID), eq(MENU_ID)))
                .thenThrow(new NotFoundEntity("Menu tidak ditemukan"));

        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.KARTU_STOK,
                null, null, null, MENU_ID, null))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("tidak ditemukan");
    }

    @Test
    @DisplayName("#498: MUTASI_STOK tanpa menuId diterima — header Menu + label 'Semua Periode'")
    void mutasiStokTanpaMenuIdDiterima() throws Exception {
        stubTanpaData();

        LaporanExportService.HasilEkspor hasil = service.ekspor(SEKOLAH_ID,
                JenisLaporan.MUTASI_STOK, null, null, null, null, null);

        assertThat(hasil.namaBerkas()).isEqualTo("laporan-mutasi-stok-semua-periode-sekolah7.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(hasil.isi()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(adaTeks(sheet, "Semua Periode")).as("label periode").isTrue();
            assertThat(adaTeks(sheet, "Menu")).as("kolom Menu").isTrue();
        }
    }

    @Test
    @DisplayName("PER_SISWA tanpa data siswa ditolak 400 (dulu NPE → 500)")
    void perSiswaTanpaDataDitolak() {
        when(siswa.laporanPerSiswa(eq(SEKOLAH_ID), eq(SISWA_ID), any(), any(), any()))
                .thenReturn(null);

        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.PER_SISWA,
                null, null, null, null, SISWA_ID))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("tidak tersedia");
    }

    @Test
    @DisplayName("ringkasan penjualan null ditolak 400 (dulu NPE → 500)")
    void ringkasanPenjualanNullDitolak() {
        when(penjualan.ringkasanPenjualan(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(null);

        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.PENJUALAN,
                null, null, null))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("tidak tersedia");
    }

    // ────────────────────────────────────────────────────────────────
    // 4. Kegagalan DB / tak terduga: diteruskan untuk dipetakan handler
    // ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("statement_timeout (SQLState 57014) diteruskan sebagai DataAccessException + izin dilepas")
    void timeoutDriverDiteruskanDanIzinDilepas() {
        SQLException psql = new SQLException("ERROR: canceling statement due to statement timeout",
                "57014");
        when(stok.laporanStok(eq(SEKOLAH_ID), anyBoolean(), anyInt(), anyInt()))
                .thenThrow(new UncategorizedSQLException("ekspor laporan stok", "SELECT ...", psql));

        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.STOK,
                null, null, null))
                .isInstanceOf(DataAccessException.class);

        // Izin semaphore harus dilepas: ekspor berikutnya tidak boleh 503 "bersamaan".
        stubTanpaData();
        assertThatCode(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.STOK, null, null, null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("kegagalan tak terduga tidak ditelan pipeline (tetap sampai ke handler → 500)")
    void kegagalanTakTerdugaTidakDitelan() {
        when(penjualan.penjualanPerItem(eq(SEKOLAH_ID), any(), any(), any()))
                .thenThrow(new IllegalStateException("bug internal"));

        assertThatThrownBy(() -> service.ekspor(SEKOLAH_ID, JenisLaporan.PENJUALAN_ITEM,
                null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("bug internal");
    }

    // ────────────────────────────────────────────────────────────────
    // Fixture: semua service mengembalikan "tidak ada data"
    // ────────────────────────────────────────────────────────────────

    private void stubTanpaData() {
        when(penjualan.ringkasanPenjualan(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanPenjualan(WAKTU, WAKTU.plusDays(1),
                        0L, 0L, 0L, 0L, 0L, 0L, 0L, 0.0));
        when(penjualan.penjualanPerItem(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());
        when(penjualan.penjualanPerKategori(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());
        when(penjualan.penjualanPerTitik(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());
        when(penjualan.penjualanPerPetugas(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());
        when(penjualan.penjualanPerKasir(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());

        when(saldo.saldoMengendap(eq(SEKOLAH_ID)))
                .thenReturn(new RingkasanSaldoMengendap(0L, 0L, 0L));
        when(saldo.rekonsiliasi(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanRekonsiliasi(WAKTU, WAKTU.plusDays(1),
                        0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, true));

        when(stok.laporanStok(eq(SEKOLAH_ID), anyBoolean(), anyInt(), anyInt()))
                .thenReturn(Page.empty());
        when(stok.kerugianStok(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(Page.empty());
        when(stok.barangMasuk(eq(SEKOLAH_ID), any(), any(), any())).thenReturn(List.of());
        when(stok.kartuStokItemLengkap(eq(SEKOLAH_ID), eq(MENU_ID)))
                .thenReturn(new KartuStokItem(MENU_ID, "Nasi Goreng", "porsi", 0, List.of()));
        // #498: tanpa data mutasi lintas menu → tetap berkas valid (bukan 500).
        when(stok.mutasiStokLintasMenu(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(Page.empty());

        when(pembatalan.pembatalanKasir(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of());
        when(setoran.laporanSetoran(eq(SEKOLAH_ID), any())).thenReturn(List.of());
        when(siswa.laporanPerSiswa(eq(SEKOLAH_ID), eq(SISWA_ID), any(), any(), any()))
                .thenReturn(new LaporanPerSiswa(SubjekTipe.SISWA, SISWA_ID, 0L, "27-11-2026",
                        new LaporanPerSiswa.Ringkasan(0L, 0L, 0L, 0L, 0L, null),
                        List.of(), List.of()));
        when(siswa.riwayatKeseluruhan(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of());
    }

    // ────────────────────────────────────────────────────────────────
    // Fixture: satu baris per jenis dengan field boxed null
    // ────────────────────────────────────────────────────────────────

    private void stubDataPenuhNull() {
        when(penjualan.ringkasanPenjualan(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanPenjualan(null, null, 1L, 10_000L, 0L, 0L, 10_000L,
                        null, null, null));
        when(penjualan.penjualanPerItem(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualan(null, null, 0L, 10_000L, null, null, null)));
        when(penjualan.penjualanPerKategori(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualan(null, null, 0L, 0L, null, null, null)));
        when(penjualan.penjualanPerTitik(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanDimensi(null, null, 0L, 0L, null, null)));
        when(penjualan.penjualanPerPetugas(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanDimensi(null, null, 0L, 0L, null, null)));
        when(penjualan.penjualanPerKasir(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisPenjualanKasir(null, null, null, null, 0L, 0L, 0L, 0L)));

        when(saldo.saldoMengendap(eq(SEKOLAH_ID)))
                .thenReturn(new RingkasanSaldoMengendap(0L, 0L, 0L));
        when(saldo.rekonsiliasi(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(new RingkasanRekonsiliasi(null, null,
                        0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, false));

        when(stok.laporanStok(eq(SEKOLAH_ID), anyBoolean(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new BarisStok(null, null, null, 0, 0, 0L, 0L,
                        false, null, 0, null))));
        when(stok.kerugianStok(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new BarisKerugianStok(null, null, null, null,
                        null, null, 0, null, 0L, null, null, null))));
        when(stok.barangMasuk(eq(SEKOLAH_ID), any(), any(), any()))
                .thenReturn(List.of(new BarisBarangMasuk(null, null, null, null, null, 0, 0,
                        null, null, null, null, null)));
        when(stok.kartuStokItemLengkap(eq(SEKOLAH_ID), eq(MENU_ID)))
                .thenReturn(new KartuStokItem(MENU_ID, null, null, 0,
                        List.of(new KartuStokItem.BarisMutasi(null, null, null, null, 0, 0,
                                null, null, null, null, null))));
        when(stok.mutasiStokLintasMenu(eq(SEKOLAH_ID), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(new MutasiStokItem(null, null, null,
                        null, null, 0, 0, null, null, null, null, null))));

        when(pembatalan.pembatalanKasir(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(BarisPembatalanKasir.builder().build()));
        when(setoran.laporanSetoran(eq(SEKOLAH_ID), any()))
                .thenReturn(List.of(RekapSetoranItem.builder().build()));
        when(siswa.laporanPerSiswa(eq(SEKOLAH_ID), eq(SISWA_ID), any(), any(), any()))
                .thenReturn(new LaporanPerSiswa(SubjekTipe.SISWA, SISWA_ID, 0L, null,
                        new LaporanPerSiswa.Ringkasan(0L, 0L, 0L, 0L, 0L, null),
                        List.of(new LaporanPerSiswa.BarisTransaksi(null, null, 0L, null, null,
                                null, null, null)),
                        List.of(new LaporanPerSiswa.BarisMutasi(null, null, null, 0L, 0L, null,
                                null, null))));
        when(siswa.riwayatKeseluruhan(eq(SEKOLAH_ID), any(), any(), any(), any(Pageable.class)))
                .thenReturn(List.of(new LaporanRiwayatKeseluruhanItem(null, null, null, null,
                        0L, 0L, null, null, null, null, null, null, null, null, null)));
    }

    // ────────────────────────────────────────────────────────────────
    // Util POI
    // ────────────────────────────────────────────────────────────────

    private static List<List<String>> semuaTeks(Sheet sheet) {
        List<List<String>> hasil = new ArrayList<>();
        for (int r = 0; r <= sheet.getLastRowNum(); r++) {
            List<String> isi = new ArrayList<>();
            Row row = sheet.getRow(r);
            if (row != null) {
                for (Cell cell : row) {
                    String teks = teks(cell);
                    if (!teks.isBlank()) {
                        isi.add(teks);
                    }
                }
            }
            hasil.add(isi);
        }
        return hasil;
    }

    /** Apakah ada sel pada sheet yang memuat teks tertentu (substring). */
    private static boolean adaTeks(Sheet sheet, String dicari) {
        return semuaTeks(sheet).stream()
                .anyMatch(baris -> baris.stream().anyMatch(teks -> teks.contains(dicari)));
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
}
