package com.asqi.scholia_kantin_be.security;

import com.asqi.scholia_kantin_be.component.exception.ForbiddenException;
import com.asqi.scholia_kantin_be.controller.auth.AuthController;
import com.asqi.scholia_kantin_be.controller.kartu.KontrolKartuController;
import com.asqi.scholia_kantin_be.controller.laporan.LaporanController;
import com.asqi.scholia_kantin_be.controller.konfigurasi.PengaturanKantinController;
import com.asqi.scholia_kantin_be.controller.siswa.SiswaManajemenController;
import com.asqi.scholia_kantin_be.dto.kartu.BlokirKartuRequest;
import com.asqi.scholia_kantin_be.dto.kartu.LimitHarianRequest;
import com.asqi.scholia_kantin_be.dto.konfigurasi.PengaturanKantinRequest;
import com.asqi.scholia_kantin_be.dto.konfigurasi.TitikKasirRequest;
import com.asqi.scholia_kantin_be.dto.siswa.PasangKartuSiswaRequest;
import com.asqi.scholia_kantin_be.dto.siswa.SimpanSiswaAdminRequest;
import com.asqi.scholia_kantin_be.dto.siswa.UbahStatusSiswaRequest;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.service.laporan.LaporanExportService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AUDIT RBAC (issue #123) — kepala sekolah <b>tidak</b> boleh mewarisi hak
 * CRUD {@link AktorKantin#ADMIN_SEKOLAH}.
 *
 * <p><b>Bug yang dikunci:</b> {@code KlaimResolver} dulu melebur
 * {@code KEPSEK}/{@code KEPALA_SEKOLAH} ke {@code ADMIN_SEKOLAH}, sehingga
 * kepsek mendapat hak tulis (pengaturan &amp; titik kasir §9.6, blokir kartu)
 * padahal PRD §9.5/§9.6 hanya memberinya hak <b>baca</b> sebagian laporan —
 * <b>eskalasi hak</b> (melanggar PRD §11.5). Uji ini mengunci dua sisi:
 * (1) pemetaan peran → {@link AktorKantin#KEPSEK}; (2) anotasi RBAC pada
 * endpoint nyata tidak pernah menyertakan kepsek di jalur tulis, tetapi
 * menyertakannya di laporan yang berhak (read).
 */
@DisplayName("AUDIT RBAC #123 — kepsek read-only, bukan ADMIN_SEKOLAH")
class RbacKepsekGuardTest {

    @AfterEach
    void bersihkan() {
        TenantContext.clear();
    }

    // ────────────────────────────────────────────────────────────────
    // 1) Pemetaan peran
    // ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("KEPSEK/KEPALA_SEKOLAH → KEPSEK (bukan ADMIN_SEKOLAH)")
    void kepsekDipetakanKeKepsek() {
        KlaimResolver resolver = new KlaimResolver();
        assertThat(resolver.petakanPeran("KEPSEK", com.asqi.scholia_kantin_be.enums.SumberToken.ADMIN))
                .isEqualTo(AktorKantin.KEPSEK);
        assertThat(resolver.petakanPeran("KEPALA_SEKOLAH", com.asqi.scholia_kantin_be.enums.SumberToken.ADMIN))
                .isEqualTo(AktorKantin.KEPSEK);
        assertThat(resolver.petakanPeran("Kepala Sekolah", com.asqi.scholia_kantin_be.enums.SumberToken.ADMIN))
                .isEqualTo(AktorKantin.KEPSEK);
        // kontrol: admin biasa tetap ADMIN_SEKOLAH
        assertThat(resolver.petakanPeran("ADMIN", com.asqi.scholia_kantin_be.enums.SumberToken.ADMIN))
                .isEqualTo(AktorKantin.ADMIN_SEKOLAH);
    }

    // ────────────────────────────────────────────────────────────────
    // 2) PeranAspect menegakkan penolakan kepsek pada aksi khusus admin
    // ────────────────────────────────────────────────────────────────

    @PerluPeran({AktorKantin.ADMIN_SEKOLAH})
    void aksiKhususAdmin() {
    }

    @Test
    @DisplayName("kepsek → 403 pada aksi @PerluPeran(ADMIN_SEKOLAH)")
    void kepsekDitolakPadaAksiAdmin() throws Exception {
        PeranAspect aspect = new PeranAspect();
        Method m = RbacKepsekGuardTest.class.getDeclaredMethod("aksiKhususAdmin");
        PerluPeran anotasi = m.getAnnotation(PerluPeran.class);

        TenantContext.set(IdentitasKantin.builder()
                .userId("9").sekolahId(1L).peran(AktorKantin.KEPSEK).build());

        assertThatThrownBy(() -> aspect.cek(anotasi))
                .isInstanceOf(ForbiddenException.class);
    }

    // ────────────────────────────────────────────────────────────────
    // 3) Anotasi RBAC endpoint nyata (guard regresi level kode)
    // ────────────────────────────────────────────────────────────────

    /** Semua peran yang tercantum di {@code @PerluPeran} sebuah method. */
    private static List<AktorKantin> peranPada(Class<?> kelas, String method, Class<?>... params) {
        try {
            Method m = kelas.getDeclaredMethod(method, params);
            PerluPeran p = m.getAnnotation(PerluPeran.class);
            assertThat(p).as("@PerluPeran harus ada di %s#%s", kelas.getSimpleName(), method).isNotNull();
            return Arrays.asList(p.value());
        } catch (NoSuchMethodException e) {
            throw new AssertionError("Method tidak ditemukan: " + kelas.getSimpleName() + "#" + method, e);
        }
    }

    @Test
    @DisplayName("endpoint TULIS pengaturan & titik kasir (§9.6) tertutup untuk kepsek")
    void pengaturanTitikKasirTertutupUntukKepsek() {
        // PUT /api/pengaturan-kantin (ubah pengaturan) — ADMIN_SEKOLAH saja
        assertThat(peranPada(PengaturanKantinController.class, "ubah",
                PengaturanKantinRequest.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
        // POST/PUT/DELETE titik-kasir — ADMIN_SEKOLAH saja
        assertThat(peranPada(PengaturanKantinController.class, "buatTitik",
                TitikKasirRequest.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(PengaturanKantinController.class, "ubahTitik",
                Long.class, TitikKasirRequest.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(PengaturanKantinController.class, "nonaktifkanTitik",
                Long.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("endpoint TULIS kontrol kartu (blokir/limit) tertutup untuk kepsek")
    void kontrolKartuTertutupUntukKepsek() {
        assertThat(peranPada(KontrolKartuController.class, "ubahBlokir",
                BlokirKartuRequest.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(KontrolKartuController.class, "setLimit",
                LimitHarianRequest.class, IdentitasKantin.class))
                .doesNotContain(AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("endpoint manajemen siswa & RFID sementara hanya terbuka untuk ADMIN_SEKOLAH")
    void manajemenSiswaHanyaUntukAdminSekolah() {
        assertThat(peranPada(SiswaManajemenController.class, "daftar",
                String.class, Boolean.class, Boolean.class, int.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
        assertThat(peranPada(SiswaManajemenController.class, "detail", Long.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
        assertThat(peranPada(SiswaManajemenController.class, "buat",
                SimpanSiswaAdminRequest.class, IdentitasKantin.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
        assertThat(peranPada(SiswaManajemenController.class, "perbarui",
                Long.class, SimpanSiswaAdminRequest.class, IdentitasKantin.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
        assertThat(peranPada(SiswaManajemenController.class, "aturKartu",
                Long.class, PasangKartuSiswaRequest.class, IdentitasKantin.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
        assertThat(peranPada(SiswaManajemenController.class, "ubahStatus",
                Long.class, UbahStatusSiswaRequest.class, IdentitasKantin.class))
                .containsExactly(AktorKantin.ADMIN_SEKOLAH);
    }

    @Test
    @DisplayName("#469: cabut token terbuka untuk semua peran — self-revoke hanya mencabut token pemanggil")
    void cabutTokenTerbukaUntukSemuaPeran() throws NoSuchMethodException {
        Method cabut = AuthController.class.getDeclaredMethod("cabut",
                HttpServletRequest.class, IdentitasKantin.class);

        // Keputusan #469: mencabut token sendiri bukan aksi tulis data, dan
        // endpoint ini tidak bisa mencabut token orang lain. Karena itu kasir
        // (dan kepsek) harus bisa mengakhiri sesinya; sebelumnya hanya admin/TU
        // sehingga sesi kasir tidak pernah benar-benar berakhir.
        assertThat(cabut.getAnnotation(PerluPeran.class))
                .as("cabut tidak dibatasi @PerluPeran = semua peran terautentikasi")
                .isNull();
    }

    @Test
    @DisplayName("laporan yang berhak (read, §9.5) TERBUKA untuk kepsek")
    void laporanBerhakTerbukaUntukKepsek() {
        // penjualan/laba kotor, saldo mengendap, rekonsiliasi, kerugian stok
        assertThat(peranPada(LaporanController.class, "penjualan",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "saldoMengendap"))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "rekonsiliasi",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "kerugianStok",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class, int.class))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "penjualanPerTitik",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "penjualanPerPetugas",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .contains(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "penjualanPerKasir",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .contains(AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("laporan STOK (§9.5: hanya Pengelola & Bendahara) tertutup untuk kepsek")
    void laporanStokTertutupUntukKepsek() {
        assertThat(peranPada(LaporanController.class, "stok", boolean.class, int.class, int.class))
                .doesNotContain(AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("laporan SETORAN TU (§9.5: hanya Bendahara) tertutup untuk kepsek (#143)")
    void laporanSetoranTertutupUntukKepsek() {
        assertThat(peranPada(LaporanController.class, "setoranTu", LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .doesNotContain(AktorKantin.KEPSEK);
    }

    // ────────────────────────────────────────────────────────────────
    // 5) Matriks lengkap endpoint laporan vs hak baca KEPSEK (issue #249)
    // ────────────────────────────────────────────────────────────────

    /** Tiga parameter tanggal yang sama dipakai endpoint laporan berkala. */
    private static final Class<?>[] PERIODE = {LocalDate.class, OffsetDateTime.class, OffsetDateTime.class};

    @Test
    @DisplayName("#398 — riwayat transaksi keseluruhan terbuka untuk kepsek (read-only)")
    void transaksiKeseluruhanTerbukaUntukKepsek() {
        assertThat(peranPada(LaporanController.class, "riwayatKeseluruhan",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class))
                .as("riwayatKeseluruhan harus terbuka untuk KEPSEK (PRD §9.5 baca)")
                .contains(AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("#249 — matriks endpoint laporan: hanya yang menyebut Kepsek di §9.5 yang terbuka")
    void matriksEndpointLaporanUntukKepsek() {
        List<String> boleh = List.of("penjualan", "penjualanItem", "penjualanKategori",
                "rekonsiliasi", "ringkasanKerugianStok",
                "penjualanPerTitik", "penjualanPerPetugas", "penjualanPerKasir");
        for (String m : boleh) {
            assertThat(peranPada(LaporanController.class, m, PERIODE))
                    .as("%s harus terbuka untuk KEPSEK", m)
                    .contains(AktorKantin.KEPSEK);
        }
        // #391: kerugian stok kini berhalaman (tambah parameter halaman & ukuran).
        assertThat(peranPada(LaporanController.class, "kerugianStok",
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class, int.class))
                .as("kerugianStok harus terbuka untuk KEPSEK")
                .contains(AktorKantin.KEPSEK);

        assertThat(peranPada(LaporanController.class, "saldoMengendapSiswa", String.class, int.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "stok", boolean.class, int.class, int.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "pembatalan", PERIODE))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "setoranTu", LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "perSiswa",
                Long.class, LocalDate.class, OffsetDateTime.class, OffsetDateTime.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "riwayatSiswa", Long.class, OffsetDateTime.class, OffsetDateTime.class))
                .doesNotContain(AktorKantin.KEPSEK);
        assertThat(peranPada(LaporanController.class, "kartuStok", Long.class, Integer.class))
                .doesNotContain(AktorKantin.KEPSEK);
    }

    // ────────────────────────────────────────────────────────────────
    // 4) Ekspor: kepsek hanya jenis yang boleh dibacanya
    // ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("ekspor laporan: kepsek diizinkan mengekspor dimensi PENJUALAN_TITIK, PENJUALAN_PETUGAS, PENJUALAN_KASIR")
    void eksporKepsekBolehDimensiPenjualan() {
        LaporanExportService exportService = org.mockito.Mockito.mock(LaporanExportService.class);
        org.mockito.Mockito.when(exportService.ekspor(
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any(),
                        org.mockito.Mockito.any()))
                .thenReturn(new LaporanExportService.HasilEkspor("test.xlsx", new byte[]{1, 2, 3}));

        LaporanController controller = new LaporanController(null, null, null, null, null, null, exportService);
        TenantContext.set(IdentitasKantin.builder()
                .userId("9").sekolahId(1L).peran(AktorKantin.KEPSEK).build());

        for (JenisLaporan jenis : List.of(JenisLaporan.PENJUALAN_TITIK, JenisLaporan.PENJUALAN_PETUGAS, JenisLaporan.PENJUALAN_KASIR)) {
            org.assertj.core.api.Assertions.assertThatNoException()
                    .isThrownBy(() -> controller.ekspor(jenis, null, null, null, null, null));
        }
    }

    @Test
    @DisplayName("ekspor laporan: kepsek dilarang mengekspor yang tidak berhak (§9.5)")
    void eksporKepsekDibatasiPerJenis() {
        LaporanController controller = new LaporanController(null, null, null, null, null, null, null);
        TenantContext.set(IdentitasKantin.builder()
                .userId("9").sekolahId(1L).peran(AktorKantin.KEPSEK).build());

        List<JenisLaporan> dilarang = List.of(
                JenisLaporan.STOK,
                JenisLaporan.BARANG_MASUK,
                JenisLaporan.SETORAN_TU,
                JenisLaporan.KARTU_STOK,
                JenisLaporan.MUTASI_STOK,
                JenisLaporan.PEMBATALAN,
                JenisLaporan.PER_SISWA
        );

        for (JenisLaporan jenis : dilarang) {
            assertThatThrownBy(() -> controller.ekspor(jenis, null, null, null, null, null))
                    .isInstanceOf(ForbiddenException.class);
        }
    }
}
