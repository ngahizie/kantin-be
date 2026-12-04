package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.ArahStok;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.enums.StatusTransaksi;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Label bahasa manusia untuk berkas ekspor (issue #486).
 *
 * <p>Uji kelengkapan sengaja ada: menambah konstanta enum tanpa label akan
 * membuat uji ini merah, sehingga tidak ada nilai mentah yang lolos ke berkas
 * Excel hanya karena lupa menambahkan terjemahan.
 */
@DisplayName("#486 — label ekspor bahasa manusia")
class LabelLaporanTest {

    @ParameterizedTest
    @EnumSource(JenisMutasiStok.class)
    @DisplayName("setiap JenisMutasiStok punya label eksplisit")
    void mutasiStokLengkap(JenisMutasiStok nilai) {
        assertThat(LabelLaporan.eksplisit(nilai))
                .as("label untuk %s", nilai)
                .isTrue();
        assertThat(LabelLaporan.dari(nilai)).isNotBlank().doesNotContain("_");
    }

    @ParameterizedTest
    @EnumSource(ArahStok.class)
    void arahStokLengkap(ArahStok nilai) {
        assertThat(LabelLaporan.eksplisit(nilai)).as("label untuk %s", nilai).isTrue();
    }

    @ParameterizedTest
    @EnumSource(JenisMutasiSaldo.class)
    void mutasiSaldoLengkap(JenisMutasiSaldo nilai) {
        assertThat(LabelLaporan.eksplisit(nilai)).as("label untuk %s", nilai).isTrue();
        assertThat(LabelLaporan.dari(nilai)).isNotBlank().doesNotContain("_");
    }

    @ParameterizedTest
    @EnumSource(ArahMutasi.class)
    void arahMutasiLengkap(ArahMutasi nilai) {
        assertThat(LabelLaporan.eksplisit(nilai)).as("label untuk %s", nilai).isTrue();
    }

    @ParameterizedTest
    @EnumSource(SubjekTipe.class)
    void subjekLengkap(SubjekTipe nilai) {
        assertThat(LabelLaporan.eksplisit(nilai)).as("label untuk %s", nilai).isTrue();
    }

    @ParameterizedTest
    @EnumSource(StatusTransaksi.class)
    void statusLengkap(StatusTransaksi nilai) {
        assertThat(LabelLaporan.eksplisit(nilai)).as("label untuk %s", nilai).isTrue();
    }

    @Test
    @DisplayName("label sesuai usulan issue #486")
    void labelSesuaiUsulan() {
        assertThat(LabelLaporan.dari(JenisMutasiStok.BARANG_MASUK_PEMBALIK)).isEqualTo("Pembalik Barang Masuk");
        assertThat(LabelLaporan.dari(JenisMutasiStok.PENJUALAN_MINUS)).isEqualTo("Penjualan Minus");
        assertThat(LabelLaporan.dari(ArahStok.KELUAR)).isEqualTo("Keluar");
        assertThat(LabelLaporan.dari(JenisMutasiSaldo.TOPUP_ONLINE)).isEqualTo("Top-up Online");
        assertThat(LabelLaporan.dari(ArahMutasi.DEBIT)).isEqualTo("Debit (Keluar)");
        assertThat(LabelLaporan.dari(ArahMutasi.KREDIT)).isEqualTo("Kredit (Masuk)");
        assertThat(LabelLaporan.dari(StatusTransaksi.VOID)).isEqualTo("Batal (Void)");
        assertThat(LabelLaporan.dari(SubjekTipe.SISWA)).isEqualTo("Siswa");
        assertThat(LabelLaporan.cocok(true)).isEqualTo("Cocok");
        assertThat(LabelLaporan.cocok(false)).isEqualTo("Tidak Cocok");
        assertThat(LabelLaporan.yaTidak(true)).isEqualTo("Ya");
        assertThat(LabelLaporan.yaTidak(false)).isEqualTo("Tidak");
    }

    @Test
    @DisplayName("kode String dari proyeksi JPQL juga diterjemahkan, kode asing tetap manusiawi")
    void kodeString() {
        assertThat(LabelLaporan.mutasiStok("BARANG_RUSAK")).isEqualTo("Barang Rusak");
        assertThat(LabelLaporan.mutasiSaldo("PENJUALAN")).isEqualTo("Penjualan");
        assertThat(LabelLaporan.arahMutasi("DEBIT")).isEqualTo("Debit (Keluar)");
        // Kode lama yang sudah tidak ada di enum: tidak boleh tampil mentah.
        assertThat(LabelLaporan.subjek("KARTU_TAMU")).isEqualTo("Kartu Tamu");
        assertThat(LabelLaporan.mutasiStok("barang_masuk")).isEqualTo("Barang Masuk");
    }

    @Test
    @DisplayName("null / kosong menjadi sel kosong, bukan \"null\"")
    void nullDanKosong() {
        assertThat(LabelLaporan.dari((JenisMutasiStok) null)).isEmpty();
        assertThat(LabelLaporan.dari((StatusTransaksi) null)).isEmpty();
        assertThat(LabelLaporan.mutasiStok(null)).isEmpty();
        assertThat(LabelLaporan.arahMutasi("  ")).isEmpty();
        assertThat(LabelLaporan.manusiawi(null)).isEmpty();
    }
}
