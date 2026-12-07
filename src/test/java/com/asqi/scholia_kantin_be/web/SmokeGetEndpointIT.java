package com.asqi.scholia_kantin_be.web;

import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.FixtureInduk;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SMOKE TEST kontrak endpoint GET utama — <b>lewat HTTP sungguhan</b> ke
 * PostgreSQL nyata (Testcontainers), bukan lewat mock service.
 *
 * <p><b>Latar (issue #199, turunan bug #198).</b> {@code GET /api/stok/riwayat}
 * mengembalikan <b>500</b> di produksi/lokal sementara {@code ./mvnw verify}
 * tetap hijau, karena controller diuji dengan {@code MockMvc + mock(Service.class)}
 * sehingga query JPQL/SQL <b>tidak pernah dieksekusi</b>. Kelas bug ini (tipe
 * parameter, dialect, constraint, locking) hanya muncul saat SQL benar-benar
 * dijalankan.
 *
 * <p>Uji ini menutup celah itu dengan cara termurah namun menyeluruh: memanggil
 * <b>semua</b> endpoint GET utama ke DB nyata dan memastikan <b>tidak ada 5xx</b>.
 * Endpoint yang datanya belum ada tetap sah membalas 200 (list kosong) atau 404
 * (entitas tak ditemukan) — yang dilarang adalah error server.
 *
 * <p>Autentikasi memakai <b>token RS256 sungguhan</b> yang ditandatangani keypair
 * yang dibuat saat uji &amp; didaftarkan sebagai {@code jwt.admin.public-key}. Jadi
 * jalur verifikasi produksi (ADR-0002) benar-benar dilewati — ini bukan bypass.
 * Peran token diambil dari <b>matriks RBAC</b>
 * ({@code architecture/RBAC-MATRIX.md}) per endpoint, karena issue #250 membuat
 * hak baca berbeda per endpoint (kasir hanya kasir, Kartu Tamu hanya TU, dst.).
 *
 * <p>Menegakkan acceptance criteria #199: endpoint GET utama
 * {@code SaldoController}, {@code StokController}, {@code LaporanController},
 * {@code KartuTamuController}, {@code KatalogController}, {@code KasirController}
 * terbukti berjalan di atas DB nyata.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
class SmokeGetEndpointIT {

    /** Tenant uji — tidak perlu baris `sekolah`; query hanya menyaring `sekolahId`. */
    private static final long SEKOLAH_ID = 1L;
    private static final long USER_ID = 42L;

    private static final KeyPair KEYPAIR = buatKeyPair();

    /**
     * Peran → klaim token. Mengikuti pemetaan {@code KlaimResolver}:
     * {@code PETUGAS/KASIR → PETUGAS_KANTIN}, {@code PENGELOLA → PENGELOLA_KANTIN},
     * {@code TATA_USAHA/TU/BENDAHARA → TU_SEKOLAH}, {@code KEPSEK → KEPSEK},
     * {@code ADMIN → ADMIN_SEKOLAH}.
     */
    private static final Map<String, String> KLAIM_PERAN = Map.of(
            "kasir", "PETUGAS",
            "pengelola", "PENGELOLA",
            "tu", "TATA_USAHA",
            "admin", "ADMIN",
            "kepsek", "KEPSEK");

    private static final Map<String, String> TOKEN_CACHE = new ConcurrentHashMap<>();

    /** Baris matriks: | `GET` | `/api/...` | peran | … */
    private static final Pattern BARIS_MATRIX = Pattern.compile(
            "^\\|\\s*`GET`\\s*\\|\\s*`([^`]+)`\\s*\\|([^|]*)\\|");

    /** Matriks RBAC: path → peran yang boleh. Template {@code {id}} → regex. */
    private static final List<Map.Entry<Pattern, List<String>>> MATRIKS = bacaMatriks();

    @LocalServerPort
    private int port;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    /**
     * Tenant uji kini butuh baris {@code sekolah} nyata: ekspor laporan menulis
     * {@code catatan_audit} yang ber-FK ke {@code sekolah(id)} (SEC-06, #388).
     */
    @org.junit.jupiter.api.BeforeEach
    void siapkanTenant() {
        FixtureInduk.sekolah(jdbc, SEKOLAH_ID);
    }

    @DynamicPropertySource
    static void jwtDummy(DynamicPropertyRegistry registry) {
        registry.add("jwt.admin-public-key",
                () -> Base64.getEncoder().encodeToString(KEYPAIR.getPublic().getEncoded()));
        registry.add("jwt.issuer.admin", () -> "skoolia-admin");
    }

    // ---------------------------------------------------------------- helper

    private static KeyPair buatKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("Gagal membuat keypair RSA uji", e);
        }
    }

    /** Token meniru admin-be: klaim lengkap, tanpa `iss` (lihat AUDIT Q1). */
    private static String token(String klaimPeran, PrivateKey privateKey) {
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject("smoke01")
                .claim("typ", "access")
                .claim("user_id", USER_ID)
                .claim("nama", "Pemilik Uji " + klaimPeran)
                .claim("role", klaimPeran)
                .claim("sekolah_id", SEKOLAH_ID)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 3_600_000L))
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    /**
     * <p>Token untuk sebuah path, dipilih dari <b>matriks RBAC</b>
     * ({@code architecture/RBAC-MATRIX.md}) — bukan peran tetap. Penetapan RBAC
     * issue #250 membuat hak akses berbeda per endpoint (kasir hanya kasir,
     * Kartu Tamu hanya TU, dst.), jadi satu token untuk semua endpoint tidak
     * lagi sah.
     *
     * <p>Matriks dibaca sebagai sumber kebenaran → kalau RBAC berubah, smoke
     * test otomatis memakai peran yang masih berwenang.
     */
    private static String tokenUntuk(String path) {
        String polos = path.split("\\?")[0];
        List<String> peran = peranDariMatriks(polos);
        assertThat(peran)
                .as("Path %s tidak ada di architecture/RBAC-MATRIX.md — tambahkan barisnya", polos)
                .isNotNull();
        if (peran.isEmpty()) {
            // endpoint tanpa @PerluPeran → terbuka untuk semua peran
            return TOKEN_CACHE.computeIfAbsent("pengelola",
                    k -> token(KLAIM_PERAN.get(k), KEYPAIR.getPrivate()));
        }
        String kode = peran.stream()
                .filter(KLAIM_PERAN::containsKey)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Tidak ada peran yang bisa dipakai untuk " + polos + ": " + peran));
        return TOKEN_CACHE.computeIfAbsent(kode,
                k -> token(KLAIM_PERAN.get(k), KEYPAIR.getPrivate()));
    }

    /**
     * Peran yang boleh membaca path, according to matriks RBAC.
     *
     * @return daftar peran; {@code null} bila path tidak terdaftar di matriks,
     *         daftar kosong bila endpointnya terbuka untuk semua peran
     *         (tanpa {@code @PerluPeran}).
     */
    private static List<String> peranDariMatriks(String path) {
        // matriks menulis path root-modul dengan garis miring akhir
        // (`/api/saldo/`), sedangkan pemanggil smoke menulis `/api/saldo`.
        List<String> kandidat = new ArrayList<>();
        kandidat.add(path);
        kandidat.add(path + "/");
        if (path.endsWith("/")) {
            kandidat.add(path.substring(0, path.length() - 1));
        }
        for (String p : kandidat) {
            for (Map.Entry<Pattern, List<String>> e : MATRIKS) {
                if (e.getKey().matcher(p).matches()) {
                    return e.getValue();
                }
            }
        }
        return null;
    }

    /** Cari berkas matriks di root proyek (naik dari direktori kerja JVM). */
    private static Path cariMatriks() {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++) {
            Path kandidat = dir.resolve("architecture/RBAC-MATRIX.md");
            if (Files.exists(kandidat)) {
                return kandidat;
            }
            dir = dir.getParent();
        }
        return null;
    }

    private static List<Map.Entry<Pattern, List<String>>> bacaMatriks() {
        List<Map.Entry<Pattern, List<String>>> hasil = new ArrayList<>();
        Path p = cariMatriks();
        if (p != null) {
            try {
                List<Map.Entry<Pattern, List<String>>> sementara = new ArrayList<>();
                for (String baris : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                    Matcher m = BARIS_MATRIX.matcher(baris);
                    if (!m.find()) {
                        continue;
                    }
                    String regex = m.group(1).replaceAll("\\{[^}]+\\}", "[^/]+");
                    List<String> peran = Arrays.stream(m.group(2).split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty() && !s.equals("—"))
                            .toList();
                    sementara.add(Map.entry(Pattern.compile(regex), peran));
                }
                // path literal didahulukan agar `/api/kasir/sesi/aktif` tidak
                // tertangkap template `/api/kasir/sesi/{sesiId}`
                sementara.sort(Comparator.comparingInt(
                        e -> e.getKey().pattern().contains("[^/]+") ? 1 : 0));
                hasil.addAll(sementara);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        assertThat(hasil).as("architecture/RBAC-MATRIX.md tidak terbaca").isNotEmpty();
        return hasil;
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest
                .newBuilder(URI.create("http://localhost:" + port + path))
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    // ------------------------------------------------------------- skenario

    /**
     * Endpoint GET yang <b>wajib</b> membalas 200 meski tabel masih kosong
     * (daftar/ringkasan kosong tetap 200 — bukan 404, bukan 500).
     */
    static Stream<String> endpointHarus200() {
        return Stream.of(
                // SaldoController
                "/api/saldo?siswaId=1",
                // #213 — daftar koreksi bendahara (semua filter)
                "/api/saldo/koreksi",
                "/api/saldo/koreksi?tanggal=2026-10-16",
                "/api/saldo/koreksi?subjekTipe=SISWA",
                "/api/saldo/koreksi?siswaId=1",
                "/api/saldo/koreksi?tanggal=2026-10-16&siswaId=1",
                "/api/saldo/koreksi?halaman=0&ukuran=5",
                "/api/saldo/rekonsiliasi?siswaId=1",
                "/api/saldo/refund/kandidat",
                "/api/saldo/setoran-tu/rekap",

                // StokController — `/riwayat` = endpoint bug #198
                "/api/stok/riwayat",
                "/api/stok/riwayat?menuId=1&jenis=BARANG_MASUK&dari=2026-01-01T00:00:00Z&sampai=2026-12-31T23:59:59Z",
                "/api/stok/riwayat?jenis=PENJUALAN",
                "/api/stok/riwayat?halaman=0&ukuran=5",
                "/api/stok/menipis",

                // LaporanController (16 GET)
                "/api/laporan/penjualan",
                "/api/laporan/penjualan?dari=2026-01-01T00:00:00Z&sampai=2026-12-31T23:59:59Z",
                "/api/laporan/penjualan/item",
                "/api/laporan/penjualan/kategori",
                "/api/laporan/saldo-mengendap",
                "/api/laporan/rekonsiliasi",
                "/api/laporan/stok",
                "/api/laporan/stok?hanyaMenipis=true",
                "/api/laporan/kerugian-stok",
                "/api/laporan/pembatalan",
                "/api/laporan/penjualan/titik",
                "/api/laporan/penjualan/petugas",
                "/api/laporan/per-siswa?siswaId=1",
                "/api/laporan/setoran-tu",
                "/api/laporan/ekspor?jenis=PENJUALAN",
                // #498 — ekspor mutasi stok lintas menu (menuId opsional)
                "/api/laporan/ekspor?jenis=MUTASI_STOK",
                "/api/laporan/ekspor?jenis=MUTASI_STOK&menuId=1",


                // KatalogController
                "/api/katalog/kategori",
                "/api/katalog/menu",
                "/api/katalog/menu?hanyaAktif=true",

                // KasirController
                "/api/kasir/tap/menunggu",
                // #212 — daftar transaksi utk koreksi bendahara (semua filter)
                "/api/kasir/transaksi",
                "/api/kasir/transaksi?sesiId=1",
                "/api/kasir/transaksi?tanggal=2026-10-16",
                "/api/kasir/transaksi?status=SUKSES",
                "/api/kasir/transaksi?status=VOID",
                "/api/kasir/transaksi?sesiId=1&tanggal=2026-10-16&status=SUKSES",
                "/api/kasir/transaksi?halaman=0&ukuran=5",

                // SiswaController — cari siswa (#214); tanpa demo → daftar kosong 200
                "/api/siswa",
                "/api/siswa?q=budi",
                "/api/siswa?hanyaTidakAktif=true&batas=5",

                // AuthController — identitas dari token
                "/api/auth/me"
        );
    }

    /**
     * Endpoint GET ber-{@code @PathVariable} dengan id yang <b>tidak ada</b>.
     * Boleh 404 (memang tak ditemukan) tetapi <b>tidak boleh</b> 5xx.
     */
    static Stream<String> endpointTakBolehErrorServer() {
        return Stream.of(
                "/api/stok/999999",
                "/api/stok/999999/rekonsiliasi",
                "/api/laporan/kartu-stok/999999",
                "/api/katalog/menu/999999",
                "/api/kasir/sesi/999999",
                "/api/kasir/sesi/999999/rekap"
        );
    }

    @ParameterizedTest(name = "200 → {0}")
    @MethodSource("endpointHarus200")
    @DisplayName("#199: endpoint GET utama balas 200 di atas DB nyata (bukan 500)")
    void endpointUtamaBalas200(String path) throws Exception {
        HttpResponse<String> res = get(path, tokenUntuk(path));

        assertThat(res.statusCode())
                .as("GET %s — badan: %s", path, potong(res.body()))
                .isEqualTo(200);
    }

    @ParameterizedTest(name = "bukan 5xx → {0}")
    @MethodSource("endpointTakBolehErrorServer")
    @DisplayName("#199: endpoint GET ber-id tak ada tidak meledak (bukan 5xx)")
    void endpointIdTakAdaTidakErrorServer(String path) throws Exception {
        HttpResponse<String> res = get(path, tokenUntuk(path));

        assertThat(res.statusCode())
                .as("GET %s — badan: %s", path, potong(res.body()))
                .isLessThan(500);
    }

    @Test
    @DisplayName("#199: tanpa token → 401 (jalur verifikasi tetap ketat)")
    void tanpaTokenDitolak() throws Exception {
        HttpResponse<String> res = get("/api/stok/riwayat", null);

        assertThat(res.statusCode()).isEqualTo(401);
    }

    private static String potong(String body) {
        if (body == null) {
            return "(kosong)";
        }
        return body.length() <= 300 ? body : body.substring(0, 300) + "…";
    }
}
