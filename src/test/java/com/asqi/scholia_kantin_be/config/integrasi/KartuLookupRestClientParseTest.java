package com.asqi.scholia_kantin_be.config.integrasi;

import com.asqi.scholia_kantin_be.component.metrics.MetrikKartuLookup;
import com.asqi.scholia_kantin_be.service.integrasi.InfoKartu;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Kontrak payload {@code GET /api/siswa/cek-kartu/{rfidUid}} milik admin-be,
 * dikunci dengan fixture JSON (issue #537, lanjutan #534).
 *
 * <p><b>Kenapa uji ini ada:</b> bentuk payload ditentukan tim lain, jadi bug
 * yang paling mungkin terjadi bukan di logika kantin-be melainkan di asumsi
 * tentang nama/tipe field. Sebelum ini tidak ada satu pun fixture yang
 * membuktikan bahwa {@code nis} dibaca dari bentuk yang benar; yang ada hanya
 * uji integrasi yang memakai lookup <i>lokal</i> (yang tidak pernah menyentuh
 * JSON).
 *
 * <p>Uji ini sengaja memanggil {@code parseSiswa} langsung — tanpa WireMock,
 * tanpa HTTP — sehingga bisa dijalankan cepat dan tidak bergantung pada
 * admin-be hidup.
 */
@DisplayName("Payload cek-kartu admin-be → InfoKartu (#537)")
class KartuLookupRestClientParseTest {

    private SimpleMeterRegistry registry;
    private KartuLookupRestClient client;

    @BeforeEach
    void siapkan() {
        registry = new SimpleMeterRegistry();
        client = new KartuLookupRestClient(new IntegrasiRestProperties(), new MetrikKartuLookup(registry));
    }

    /** Bentuk yang diharapkan dari admin-be: seluruh field yang dibaca kantin-be. */
    private static String payload(String isiData) {
        return "{\"status\":\"success\",\"data\":{" + isiData + "}}";
    }

    private double tanpaNis() {
        var counter = registry.find(MetrikKartuLookup.NAMA_TANPA_NIS).counter();
        return counter == null ? 0.0 : counter.count();
    }

    @Test
    @DisplayName("payload lengkap: nis, nama, kelas, foto terpetakan")
    void payloadLengkap() {
        InfoKartu k = client.parseSiswa(payload("""
                "id":107,
                "nis":"24250012",
                "namaLengkap":"Alya Rahmawati",
                "kelas":{"namaKelas":"7C"},
                "fotoAnakUrl":"https://contoh/foto.jpg"
                """));

        assertThat(k.isDikenal()).isTrue();
        assertThat(k.getSiswaId()).isEqualTo(107L);
        assertThat(k.getNis()).isEqualTo("24250012");
        assertThat(k.getNama()).isEqualTo("Alya Rahmawati");
        assertThat(k.getKelas()).isEqualTo("7C");
        assertThat(k.getFotoUrl()).isEqualTo("https://contoh/foto.jpg");
        assertThat(tanpaNis()).as("nis ada → counter tidak naik").isZero();
    }

    @Test
    @DisplayName("nis dikirim sebagai angka (bukan string) tetap terbaca")
    void nisAngka() {
        InfoKartu k = client.parseSiswa(payload("""
                "id":107,
                "nis":24250012,
                "namaLengkap":"Alya Rahmawati"
                """));

        assertThat(k.getNis())
                .as("admin-be bisa mengirim JSON number; asText() menormalkannya ke string")
                .isEqualTo("24250012");
    }

    @Test
    @DisplayName("nis tidak dikirim: null dan counter bertambah — inilah sinyal #537")
    void nisTidakAda() {
        InfoKartu k = client.parseSiswa(payload("""
                "id":107,
                "namaLengkap":"Alya Rahmawati",
                "kelas":{"namaKelas":"7C"}
                """));

        assertThat(k.isDikenal()).isTrue();
        assertThat(k.getNis()).isNull();
        assertThat(tanpaNis())
                .as("tanpa counter, struk '-' tidak meninggalkan jejak apa pun")
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("nis string kosong dinormalkan ke null dan dihitung sebagai tidak ada")
    void nisKosong() {
        InfoKartu k = client.parseSiswa(payload("""
                "id":107,
                "nis":"   ",
                "namaLengkap":"Alya Rahmawati"
                """));

        assertThat(k.getNis()).as("string kosong tidak boleh tampil sebagai NIS kosong di struk")
                .isNull();
        assertThat(tanpaNis()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("payload tanpa id → tidak dikenal, bukan kartu sah tanpa nama")
    void tanpaIdTidakDikenal() {
        InfoKartu k = client.parseSiswa(payload("""
                "nis":"24250012",
                "namaLengkap":"Alya Rahmawati"
                """));

        assertThat(k.isDikenal()).isFalse();
        assertThat(tanpaNis())
                .as("lookup gagal bukan bukti kontrak kurang — jangan cemari sinyal #537")
                .isZero();
    }

    @Test
    @DisplayName("json kosong / bukan objek data → tidak dikenal")
    void payloadRusak() {
        assertThat(client.parseSiswa("").isDikenal()).isFalse();
        assertThat(client.parseSiswa("{\"status\":\"success\"}").isDikenal()).isFalse();
        assertThat(client.parseSiswa("{\"data\":[]}").isDikenal()).isFalse();
    }
}
