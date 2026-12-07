package com.asqi.scholia_kantin_be.security;

import com.asqi.scholia_kantin_be.controller.laporan.LaporanController;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Kunci anti-drift SEC-04 (issue #391): hak akses <b>per jenis laporan</b>
 * harus sama antara endpoint data JSON ({@link PerluPeran}) dan endpoint
 * ekspor berkas ({@link AksesLaporan}).
 *
 * <p><b>Bug yang dikunci:</b> {@code GET /api/laporan/kerugian-stok} menolak
 * Admin Sekolah (403), tetapi {@code GET /api/laporan/ekspor?jenis=KERUGIAN_STOK}
 * mengizinkannya karena endpoint ekspor hanya membatasi kepsek. Cukup ganti
 * endpoint, kontrol otorisasi terlewati.
 *
 * <p>Bila kelak seseorang menambah/mencabut peran pada salah satu sisi tanpa
 * menyesuaikan peta PRD §9.5, uji ini gagal — bukan diam-diam jadi celah.
 */
@DisplayName("SEC-04 (#391) — hak akses laporan: data JSON == ekspor berkas")
class AksesLaporanTest {

    /** Tiga parameter periode yang dipakai endpoint laporan berkala. */
    private static final Class<?>[] PERIODE = {LocalDate.class, OffsetDateTime.class, OffsetDateTime.class};

    /** Satu baris pemetaan: endpoint data → jenis laporan yang dilayaninya. */
    private record Endpoint(String method, JenisLaporan jenis, Class<?>... params) {
    }

    private static final List<Endpoint> ENDPOINT_DATA = List.of(
            new Endpoint("penjualan", JenisLaporan.PENJUALAN, PERIODE),
            new Endpoint("penjualanItem", JenisLaporan.PENJUALAN_ITEM, PERIODE),
            new Endpoint("penjualanKategori", JenisLaporan.PENJUALAN_KATEGORI, PERIODE),
            new Endpoint("penjualanPerTitik", JenisLaporan.PENJUALAN_TITIK, PERIODE),
            new Endpoint("penjualanPerPetugas", JenisLaporan.PENJUALAN_PETUGAS, PERIODE),
            new Endpoint("penjualanPerKasir", JenisLaporan.PENJUALAN_KASIR, PERIODE),
            new Endpoint("saldoMengendap", JenisLaporan.SALDO_MENGENDAP),
            new Endpoint("rekonsiliasi", JenisLaporan.REKONSILIASI, PERIODE),
            new Endpoint("stok", JenisLaporan.STOK, boolean.class, int.class, int.class),
            new Endpoint("kerugianStok", JenisLaporan.KERUGIAN_STOK,
                    LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class, int.class),
            new Endpoint("ringkasanKerugianStok", JenisLaporan.KERUGIAN_STOK, PERIODE),
            new Endpoint("pembatalan", JenisLaporan.PEMBATALAN, PERIODE),
            new Endpoint("perSiswa", JenisLaporan.PER_SISWA,
                    Long.class, LocalDate.class, OffsetDateTime.class, OffsetDateTime.class),
            new Endpoint("riwayatSiswa", JenisLaporan.PER_SISWA,
                    Long.class, OffsetDateTime.class, OffsetDateTime.class),
            new Endpoint("setoranTu", JenisLaporan.SETORAN_TU, PERIODE),
            new Endpoint("kartuStok", JenisLaporan.KARTU_STOK, Long.class, Integer.class),
            new Endpoint("riwayatKeseluruhan", JenisLaporan.RIWAYAT_TRANSAKSI,
                    LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class));

    @Test
    @DisplayName("peta PRD §9.5 lengkap untuk semua jenis laporan (fail-closed bila tak terdaftar)")
    void petaLengkap() {
        for (JenisLaporan jenis : JenisLaporan.values()) {
            assertThat(AksesLaporan.peran(jenis))
                    .as("jenis %s wajib terdaftar di AksesLaporan (PRD §9.5)", jenis)
                    .isNotEmpty();
        }
        assertThat(AksesLaporan.boleh(null, AktorKantin.TU_SEKOLAH)).isFalse();
    }

    /**
     * Matriks ekspor (issue #465): satu uji terparameterisasi untuk <b>setiap</b>
     * {@link JenisLaporan} × {@link AktorKantin}. Inilah matriks yang menentukan
     * 200 vs 403 di {@code GET /api/laporan/ekspor}, jadi tidak boleh hanya
     * tersebar di beberapa uji contoh.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(JenisLaporan.class)
    @DisplayName("matriks ekspor: hanya peran terdaftar yang boleh, peran null fail-closed")
    void matriksEksporPerJenis(JenisLaporan jenis) {
        Set<AktorKantin> diizinkan = AksesLaporan.peran(jenis);
        assertThat(diizinkan).as("jenis %s wajib punya peran", jenis).isNotEmpty();

        for (AktorKantin peran : AktorKantin.values()) {
            assertThat(AksesLaporan.boleh(jenis, peran))
                    .as("ekspor %s untuk peran %s", jenis, peran)
                    .isEqualTo(diizinkan.contains(peran));
        }
        assertThat(AksesLaporan.boleh(jenis, null))
                .as("%s: peran null harus fail-closed", jenis)
                .isFalse();
    }

    @Test
    @DisplayName("peran per jenis laporan sesuai kolom Akses PRD §9.5")
    void petaSesuaiPrd() {
        Set<AktorKantin> penjualan = EnumSet.of(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH,
                AktorKantin.PENGELOLA_KANTIN, AktorKantin.KEPSEK);
        for (JenisLaporan jenis : List.of(JenisLaporan.PENJUALAN, JenisLaporan.PENJUALAN_ITEM,
                JenisLaporan.PENJUALAN_KATEGORI, JenisLaporan.PENJUALAN_TITIK,
                JenisLaporan.PENJUALAN_PETUGAS, JenisLaporan.PENJUALAN_KASIR)) {
            assertThat(AksesLaporan.peran(jenis)).as("%s: Bendahara, Admin, Pengelola, Kepsek", jenis)
                    .containsExactlyInAnyOrderElementsOf(penjualan);
        }

        assertThat(AksesLaporan.peran(JenisLaporan.SALDO_MENGENDAP))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH,
                        AktorKantin.KEPSEK);
        assertThat(AksesLaporan.peran(JenisLaporan.REKONSILIASI))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH,
                        AktorKantin.KEPSEK);

        // §9.5: stok, kartu stok, mutasi stok, barang masuk — hanya Pengelola & Bendahara.
        for (JenisLaporan jenis : List.of(JenisLaporan.STOK, JenisLaporan.KARTU_STOK,
                JenisLaporan.MUTASI_STOK, JenisLaporan.BARANG_MASUK)) {
            assertThat(AksesLaporan.peran(jenis)).as("%s: Pengelola & Bendahara saja", jenis)
                    .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH,
                            AktorKantin.PENGELOLA_KANTIN);
        }

        // §9.5: kerugian stok — Pengelola, Bendahara, Kepsek (TANPA Admin).
        assertThat(AksesLaporan.peran(JenisLaporan.KERUGIAN_STOK))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.PENGELOLA_KANTIN,
                        AktorKantin.KEPSEK);

        assertThat(AksesLaporan.peran(JenisLaporan.PEMBATALAN))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH);
        assertThat(AksesLaporan.peran(JenisLaporan.PER_SISWA))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH);
        assertThat(AksesLaporan.peran(JenisLaporan.SETORAN_TU))
                .containsExactly(AktorKantin.TU_SEKOLAH);

        // SEC-RIW-03 (#398): riwayat transaksi keseluruhan — Bendahara, Admin,
        // Pengelola, Kepsek (sama dengan @PerluPeran endpoint datanya).
        assertThat(AksesLaporan.peran(JenisLaporan.RIWAYAT_TRANSAKSI))
                .as("RIWAYAT_TRANSAKSI: Bendahara, Admin, Pengelola, Kepsek")
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.ADMIN_SEKOLAH,
                        AktorKantin.PENGELOLA_KANTIN, AktorKantin.KEPSEK);
    }

    @Test
    @DisplayName("anotasi @PerluPeran tiap endpoint data == peta ekspor (satu sumber kebenaran)")
    void anotasiEndpointSamaDenganPeta() {
        for (Endpoint e : ENDPOINT_DATA) {
            assertThat(peranAnotasi(e))
                    .as("%s harus sama dengan peta ekspor untuk %s", e.method(), e.jenis())
                    .containsExactlyInAnyOrderElementsOf(AksesLaporan.peran(e.jenis()));
        }
    }

    @Test
    @DisplayName("SEC-04: Admin Sekolah ditolak KERUGIAN_STOK (data & ekspor), tetap boleh PENJUALAN")
    void adminSekolahKerugianStokDitolak() {
        assertThat(AksesLaporan.boleh(JenisLaporan.KERUGIAN_STOK, AktorKantin.ADMIN_SEKOLAH))
                .as("PRD §9.5 tidak menyebut Admin pada kerugian stok")
                .isFalse();
        assertThat(AksesLaporan.boleh(JenisLaporan.PENJUALAN, AktorKantin.ADMIN_SEKOLAH)).isTrue();
        // Regresi: dulu ekspor membolehkan admin karena hanya kepsek yang dibatasi.
        assertThat(peranAnotasi(new Endpoint("kerugianStok", JenisLaporan.KERUGIAN_STOK,
                LocalDate.class, OffsetDateTime.class, OffsetDateTime.class, int.class, int.class)))
                .doesNotContain(AktorKantin.ADMIN_SEKOLAH);
    }

    /** Peran yang tercantum pada {@code @PerluPeran} method controller. */
    private static List<AktorKantin> peranAnotasi(Endpoint e) {
        try {
            Method m = LaporanController.class.getDeclaredMethod(e.method(), e.params());
            PerluPeran p = m.getAnnotation(PerluPeran.class);
            assertThat(p).as("@PerluPeran wajib ada di %s", e.method()).isNotNull();
            return Arrays.asList(p.value());
        } catch (NoSuchMethodException ex) {
            throw new AssertionError("Method tidak ditemukan: " + e.method(), ex);
        }
    }

    @Test
    @DisplayName("#466: kepsek mendapat laporan yang boleh, tanpa PEMBATALAN/STOK/SETORAN_TU/PER_SISWA")
    void daftarKepsek() {
        List<JenisLaporan> daftar = AksesLaporan.untuk(AktorKantin.KEPSEK);
        assertThat(daftar).isNotEmpty()
                .contains(JenisLaporan.PENJUALAN, JenisLaporan.PENJUALAN_ITEM,
                        JenisLaporan.SALDO_MENGENDAP, JenisLaporan.REKONSILIASI,
                        JenisLaporan.KERUGIAN_STOK, JenisLaporan.RIWAYAT_TRANSAKSI)
                .doesNotContain(JenisLaporan.PEMBATALAN, JenisLaporan.STOK,
                        JenisLaporan.SETORAN_TU, JenisLaporan.PER_SISWA);
    }

    @Test
    @DisplayName("#466: bendahara dapat PEMBATALAN, admin tidak dapat KERUGIAN_STOK/SETORAN_TU")
    void daftarBendaharaDanAdmin() {
        assertThat(AksesLaporan.untuk(AktorKantin.TU_SEKOLAH))
                .contains(JenisLaporan.PEMBATALAN, JenisLaporan.SETORAN_TU);
        assertThat(AksesLaporan.untuk(AktorKantin.ADMIN_SEKOLAH))
                .contains(JenisLaporan.PEMBATALAN)
                .doesNotContain(JenisLaporan.KERUGIAN_STOK, JenisLaporan.SETORAN_TU);
    }

    @Test
    @DisplayName("#466: petugas kantin & peran null → daftar kosong, bukan null")
    void daftarKosongTanpaHak() {
        assertThat(AksesLaporan.untuk(AktorKantin.PETUGAS_KANTIN)).isNotNull().isEmpty();
        assertThat(AksesLaporan.untuk(null)).isNotNull().isEmpty();
    }

    @Test
    @DisplayName("#466: daftar == boleh() untuk semua peran & jenis, dan tak bisa diubah pemanggil")
    void daftarKonsistenDenganBoleh() {
        for (AktorKantin peran : AktorKantin.values()) {
            List<JenisLaporan> daftar = AksesLaporan.untuk(peran);
            for (JenisLaporan jenis : JenisLaporan.values()) {
                assertThat(daftar.contains(jenis))
                        .as("%s / %s", peran, jenis)
                        .isEqualTo(AksesLaporan.boleh(jenis, peran));
            }
            assertThatThrownBy(() -> daftar.add(JenisLaporan.PENJUALAN))
                    .as("daftar harus tak bermutasi")
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    @DisplayName("#498: MUTASI_STOK (ekspor lintas menu) mengikuti kelompok STOK")
    void mutasiStokMengikutiKelompokStok() {
        assertThat(AksesLaporan.peran(JenisLaporan.MUTASI_STOK))
                .as("MUTASI_STOK: Pengelola & Bendahara, sama dengan STOK/KARTU_STOK")
                .containsExactlyInAnyOrderElementsOf(AksesLaporan.peran(JenisLaporan.KARTU_STOK));
        for (AktorKantin peran : AktorKantin.values()) {
            assertThat(AksesLaporan.boleh(JenisLaporan.MUTASI_STOK, peran))
                    .as("MUTASI_STOK untuk %s", peran)
                    .isEqualTo(AksesLaporan.boleh(JenisLaporan.STOK, peran));
        }
        assertThat(AksesLaporan.boleh(JenisLaporan.MUTASI_STOK, AktorKantin.ADMIN_SEKOLAH)).isFalse();
        assertThat(AksesLaporan.boleh(JenisLaporan.MUTASI_STOK, AktorKantin.PETUGAS_KANTIN)).isFalse();
    }

    @Test
    @DisplayName("#494: KOREKSI_SALDO hanya bendahara & kepsek — cermin GET /api/saldo/koreksi")
    void koreksiSaldoHanyaBendaharaDanKepsek() {
        assertThat(AksesLaporan.peran(JenisLaporan.KOREKSI_SALDO))
                .containsExactlyInAnyOrder(AktorKantin.TU_SEKOLAH, AktorKantin.KEPSEK);
        assertThat(AksesLaporan.boleh(JenisLaporan.KOREKSI_SALDO, AktorKantin.TU_SEKOLAH)).isTrue();
        assertThat(AksesLaporan.boleh(JenisLaporan.KOREKSI_SALDO, AktorKantin.KEPSEK)).isTrue();
        assertThat(AksesLaporan.boleh(JenisLaporan.KOREKSI_SALDO, AktorKantin.ADMIN_SEKOLAH)).isFalse();
        assertThat(AksesLaporan.boleh(JenisLaporan.KOREKSI_SALDO, AktorKantin.PENGELOLA_KANTIN)).isFalse();
        assertThat(AksesLaporan.boleh(JenisLaporan.KOREKSI_SALDO, AktorKantin.PETUGAS_KANTIN)).isFalse();
    }
}
