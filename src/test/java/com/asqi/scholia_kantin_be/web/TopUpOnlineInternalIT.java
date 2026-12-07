package com.asqi.scholia_kantin_be.web;

import com.asqi.scholia_kantin_be.helper.TandaTanganHmac;
import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.FixtureInduk;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Callback top-up online lewat <b>HTTP sungguhan</b> ke PostgreSQL nyata
 * (Testcontainers) — issue #496.
 *
 * <p>Yang dibuktikan: jalur mesin-ke-mesin benar-benar tertutup tanpa
 * HMAC sah (tanpa signature, signature salah, timestamp kedaluwarsa), dan saat
 * sah: saldo bertambah sekali, audit {@code TOPUP_ONLINE} tercatat sekali,
 * callback duplikat dibalas 200 dengan {@code idempotentReplay=true} tanpa
 * menambah saldo/audit lagi, serta siswa milik tenant lain ditolak 404
 * (PRD §11.3/§11.4/§11.7).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
@DisplayName("#496 — callback top-up online (HMAC + idempotensi + tenant)")
class TopUpOnlineInternalIT {

    private static final String RAHASIA = "rahasia-internal-uji-496-minimal-32-byte-ok";
    private static final long SEKOLAH = 1L;
    private static final long SEKOLAH_LAIN = 2L;
    private static final long SISWA = 7L;
    private static final long SISWA_LAIN = 8L;
    private static final String JALUR = "/api/internal/topup-online";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void konfigurasi(DynamicPropertyRegistry registry) {
        registry.add("kantin.internal.enabled", () -> "true");
        registry.add("kantin.internal.secret", () -> RAHASIA);
        registry.add("kantin.internal.allowed-ips", () -> "");
    }

    @BeforeEach
    void bersihkan() {
        jdbc.execute("TRUNCATE TABLE mutasi_saldo, saldo, catatan_audit CASCADE");
        FixtureInduk.sekolah(jdbc, SEKOLAH, SEKOLAH_LAIN);
        FixtureInduk.siswa(jdbc, SEKOLAH, SISWA);
        FixtureInduk.siswa(jdbc, SEKOLAH_LAIN, SISWA_LAIN);
    }

    private static String badan(long sekolahId, long siswaId, long nominal, String refId) {
        return """
                {"sekolahId":%d,"siswaId":%d,"nominal":%d,"refId":"%s",
                 "penyetor":"Ibu Sinta","kanal":"QRIS"}"""
                .formatted(sekolahId, siswaId, nominal, refId);
    }

    private HttpResponse<String> kirim(String badan, Long timestamp, String signature)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + JALUR))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(badan, StandardCharsets.UTF_8));
        if (timestamp != null) {
            builder.header("X-Internal-Timestamp", String.valueOf(timestamp));
        }
        if (signature != null) {
            builder.header("X-Internal-Signature", signature);
        }
        return HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Request bertanda tangan sah untuk badan tertentu. */
    private HttpResponse<String> kirimSah(String badan) throws Exception {
        long ts = Instant.now().getEpochSecond();
        String ttd = TandaTanganHmac.hitung(RAHASIA, String.valueOf(ts),
                badan.getBytes(StandardCharsets.UTF_8));
        return kirim(badan, ts, ttd);
    }

    /** Baris saldo dibuat saat mutasi pertama; belum ada = 0. */
    private long saldo(long siswaId) {
        var baris = jdbc.queryForList(
                "SELECT saldo FROM saldo WHERE sekolah_id = ? AND siswa_id = ?",
                Long.class, SEKOLAH, siswaId);
        return baris.isEmpty() || baris.get(0) == null ? 0L : baris.get(0);
    }

    private int hitungAudit() {
        Integer n = jdbc.queryForObject(
                "SELECT count(*) FROM catatan_audit WHERE aksi = 'TOPUP_ONLINE'", Integer.class);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------ negatif

    @Test
    @DisplayName("tanpa signature → 401 dan saldo tidak berubah")
    void tanpaSignature() throws Exception {
        HttpResponse<String> res = kirim(badan(SEKOLAH, SISWA, 50_000L, "PG-1"), null, null);

        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(saldo(SISWA)).isZero();
    }

    @Test
    @DisplayName("signature salah → 401 dan saldo tidak berubah")
    void signatureSalah() throws Exception {
        String b = badan(SEKOLAH, SISWA, 50_000L, "PG-1");
        long ts = Instant.now().getEpochSecond();

        HttpResponse<String> res = kirim(b, ts, "deadbeef");

        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(saldo(SISWA)).isZero();
    }

    @Test
    @DisplayName("timestamp kedaluwarsa (anti-replay) → 401 walau signature dihitung benar")
    void timestampKedaluwarsa() throws Exception {
        String b = badan(SEKOLAH, SISWA, 50_000L, "PG-1");
        long ts = Instant.now().getEpochSecond() - 3_600;
        String ttd = TandaTanganHmac.hitung(RAHASIA, String.valueOf(ts),
                b.getBytes(StandardCharsets.UTF_8));

        HttpResponse<String> res = kirim(b, ts, ttd);

        assertThat(res.statusCode()).isEqualTo(401);
        assertThat(saldo(SISWA)).isZero();
    }

    // -------------------------------------------------------------- positif

    @Test
    @DisplayName("callback sah → 200, saldo bertambah sekali, audit TOPUP_ONLINE tercatat")
    void callbackSah() throws Exception {
        HttpResponse<String> res = kirimSah(badan(SEKOLAH, SISWA, 50_000L, "PG-1"));

        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("\"refId\":\"PG-1\"").contains("\"idempotentReplay\":false");
        assertThat(saldo(SISWA)).isEqualTo(50_000L);
        assertThat(hitungAudit()).isEqualTo(1);
    }

    @Test
    @DisplayName("callback duplikat (refId sama) → 200 replay, saldo & audit tidak bertambah")
    void callbackDuplikat() throws Exception {
        assertThat(kirimSah(badan(SEKOLAH, SISWA, 50_000L, "PG-1")).statusCode()).isEqualTo(200);

        HttpResponse<String> kedua = kirimSah(badan(SEKOLAH, SISWA, 50_000L, "PG-1"));

        assertThat(kedua.statusCode()).isEqualTo(200);
        assertThat(kedua.body()).contains("\"idempotentReplay\":true");
        assertThat(saldo(SISWA)).isEqualTo(50_000L);
        assertThat(hitungAudit()).isEqualTo(1);
    }

    @Test
    @DisplayName("refId sama dengan nominal berbeda → 409 (kunci dipakai nominal lain), saldo tidak berubah")
    void refIdSamaNominalBeda() throws Exception {
        assertThat(kirimSah(badan(SEKOLAH, SISWA, 50_000L, "PG-1")).statusCode()).isEqualTo(200);

        HttpResponse<String> res = kirimSah(badan(SEKOLAH, SISWA, 60_000L, "PG-1"));

        // 409 = jangan retry: refId yang sama tidak boleh "di-upgrade" nominalnya.
        assertThat(res.statusCode()).as("badan: %s", res.body()).isEqualTo(409);
        assertThat(saldo(SISWA)).as("saldo tidak boleh bertambah dua kali").isEqualTo(50_000L);
        assertThat(hitungAudit()).isEqualTo(1);
    }

    @Test
    @DisplayName("refId sama di sekolah berbeda → mutasi berbeda (tenant-scoped)")
    void refIdSamaTenantBerbeda() throws Exception {
        assertThat(kirimSah(badan(SEKOLAH, SISWA, 50_000L, "PG-1")).statusCode()).isEqualTo(200);
        assertThat(kirimSah(badan(SEKOLAH_LAIN, SISWA_LAIN, 20_000L, "PG-1")).statusCode())
                .isEqualTo(200);

        assertThat(saldo(SISWA)).isEqualTo(50_000L);
        Integer baris = jdbc.queryForObject(
                "SELECT count(*) FROM mutasi_saldo WHERE referensi_id = 'PG-1'", Integer.class);
        assertThat(baris).isEqualTo(2);
    }

    @Test
    @DisplayName("siswa milik sekolah lain → 404, tidak ada mutasi")
    void siswaTenantLain() throws Exception {
        HttpResponse<String> res = kirimSah(badan(SEKOLAH, SISWA_LAIN, 50_000L, "PG-X"));

        assertThat(res.statusCode()).as("badan: %s", res.body()).isEqualTo(404);
        assertThat(hitungAudit()).isZero();
    }

    @Test
    @DisplayName("nominal 0 → 400 (validasi), bukan 500")
    void nominalTidakValid() throws Exception {
        HttpResponse<String> res = kirimSah(badan(SEKOLAH, SISWA, 0L, "PG-0"));

        assertThat(res.statusCode()).isEqualTo(400);
        assertThat(saldo(SISWA)).isZero();
    }
}
