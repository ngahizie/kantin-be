package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Penjaga binding port berkas compose yang <b>di-track</b> (issue #504, lanjutan
 * #434).
 *
 * <p><b>Masalah yang dicegah:</b> basis aman `docker-compose.yml` memakai
 * {@code "127.0.0.1:6379:6379"}, tetapi berkas override dev menulis
 * {@code ports: !override} dengan {@code "6379:6379"}. {@code !override}
 * <b>mengganti</b> mapping, bukan menambah, sehingga Redis/PostgreSQL terbuka di
 * semua antarmuka dan {@code requirepass} menjadi satu-satunya penghalang bagi
 * perangkat lain di LAN/VPN.
 *
 * <p><b>Cakupan:</b> uji ini memeriksa berkas compose di dalam repo. Sejak
 * #539 ia juga memeriksa {@code _local-run/*.yml} <b>bila direktori itu ada</b>
 * (di mesin dev), karena berkas itulah yang benar-benar dipakai
 * {@code start-all.sh} dan menambahkan service MinIO. Di CI direktori itu tidak
 * ada, jadi uji tersebut di-skip lewat {@link Assumptions} — pemeriksaan
 * runtime {@code docker port} tetap wajib di tiap mesin (lihat README-DEV.md).
 *
 * <p>Aturan yang ditegakkan: setiap entri {@code ports:} yang mempublikasikan
 * port ke host harus menyebut {@code 127.0.0.1}. Entri tanpa host IP
 * ({@code "6379:6379"} atau {@code - 6379}) dianggap pelanggaran karena Docker
 * mem-bind-nya ke semua antarmuka.
 *
 * <p>Sejak #539 juga ditegakkan: service MinIO tidak boleh berjalan sebagai
 * {@code root}. Image {@code cleanstart/minio} sudah non-root ({@code 65532});
 * {@code user: root} di compose menimpa default itu dan memperlebar dampak
 * kerentanan RCE di object storage.
 */
@DisplayName("Berkas compose hanya mem-bind port ke loopback (#504)")
class ComposePortLoopbackTest {

    private static final String LOOPBACK = "127.0.0.1";

    @Test
    @DisplayName("setiap port yang dipublikasikan memakai 127.0.0.1, bukan semua antarmuka")
    void semuaPortLoopback() throws Exception {
        List<Path> berkas = berkasCompose();
        assertThat(berkas)
                .as("tidak ada docker-compose*.yml di root repo — periksa direktori kerja uji")
                .isNotEmpty();

        List<String> pelanggaran = new ArrayList<>();
        for (Path p : berkas) {
            pelanggaran.addAll(periksa(p));
        }

        assertThat(pelanggaran)
                .as("port compose wajib di-bind ke %s (issue #504): %s", LOOPBACK, pelanggaran)
                .isEmpty();
    }

    @Test
    @DisplayName("uji ini benar-benar membaca berkas compose (bukan lolos karena kosong)")
    void adaPortYangDiperiksa() throws Exception {
        int jumlahPort = 0;
        for (Path p : berkasCompose()) {
            Map<String, Object> isi = muat(p);
            for (Object layanan : layanan(isi).values()) {
                jumlahPort += portDari(layanan).size();
            }
        }
        assertThat(jumlahPort)
                .as("minimal satu entri ports: harus terbaca; kalau 0, parser uji rusak")
                .isPositive();
    }

    // ---------------------------------------------------------------- isi

    /**
     * Berkas di {@code _local-run/} berada di luar repo, tetapi justru itulah
     * yang dipakai {@code start-all.sh} di mesin dev dan menambahkan service
     * MinIO (#539). Bila direktori ada, aturan loopback berlaku untuk
     * <b>service datastore</b> (Postgres/Redis/MinIO).
     *
     * <p>Service aplikasi ({@code be:8082}, {@code fe:5173}) sengaja tidak
     * diperiksa: keduanya memang dipublikasikan agar bisa dibuka dari perangkat
     * lain saat uji coba. Kelas risikonya berbeda — datastore menyimpan
     * kredensial & data mentah, sedangkan aplikasi punya JWT + RBAC.
     */
    @Test
    @DisplayName("port datastore di _local-run (bila ada) hanya mem-bind loopback (#539)")
    void composeLocalRunLoopback() throws Exception {
        List<Path> berkas = berkasComposeLocalRun();
        Assumptions.assumeFalse(berkas.isEmpty(),
                "_local-run/ tidak ada di mesin ini — pemeriksaan runtime 'docker port' tetap wajib");

        List<String> pelanggaran = new ArrayList<>();
        for (Path p : berkas) {
            for (Map.Entry<String, Object> layanan : layanan(muat(p)).entrySet()) {
                if (!layananDatastore(layanan.getKey(), layanan.getValue())) {
                    continue;
                }
                for (Object port : portDari(layanan.getValue())) {
                    String hostIp = hostIp(port);
                    if (!LOOPBACK.equals(hostIp)) {
                        pelanggaran.add(p.getFileName() + " [" + layanan.getKey() + "] -> " + port);
                    }
                }
            }
        }

        assertThat(pelanggaran)
                .as("port datastore di _local-run wajib di-bind ke %s (issue #539): %s", LOOPBACK, pelanggaran)
                .isEmpty();
    }

    /**
     * Image MinIO sudah non-root ({@code 65532}); {@code user: root} di compose
     * menimpanya dan memperlebar dampak RCE (#539). Hanya service MinIO yang
     * diperiksa — service lain boleh punya alasan sendiri.
     */
    @Test
    @DisplayName("service MinIO di _local-run tidak berjalan sebagai root (#539)")
    void minioTidakBerjalanSebagaiRoot() throws Exception {
        List<Path> berkas = berkasComposeLocalRun();
        Assumptions.assumeFalse(berkas.isEmpty(), "_local-run/ tidak ada di mesin ini");

        List<String> pelanggaran = new ArrayList<>();
        for (Path p : berkas) {
            for (Map.Entry<String, Object> layanan : layanan(muat(p)).entrySet()) {
                if (!layananMinio(layanan.getKey(), layanan.getValue())) {
                    continue;
                }
                Object user = ((Map<?, ?>) layanan.getValue()).get("user");
                if (user == null) {
                    continue;
                }
                String nilai = String.valueOf(user).trim();
                if ("root".equalsIgnoreCase(nilai) || "0".equals(nilai) || "0:0".equals(nilai)) {
                    pelanggaran.add(p.getFileName() + " [" + layanan.getKey() + "] user=" + nilai);
                }
            }
        }

        assertThat(pelanggaran)
                .as("service MinIO tidak boleh berjalan sebagai root (issue #539): %s", pelanggaran)
                .isEmpty();
    }

    private static List<Path> berkasCompose() throws Exception {
        try (Stream<Path> isi = Files.list(Path.of(""))) {
            return isi
                    .filter(p -> p.getFileName().toString().matches("docker-compose.*\\.ya?ml"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
    }

    /**
     * Berkas compose di {@code ../_local-run/} (di luar repo, hanya ada di mesin
     * dev). Kosong berarti direktori tidak ada → uji di-skip.
     */
    private static List<Path> berkasComposeLocalRun() throws Exception {
        Path dir = Path.of("..", "_local-run");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> isi = Files.list(dir)) {
            return isi
                    .filter(p -> p.getFileName().toString().matches("docker-compose.*\\.ya?ml"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
    }

    /** Service object storage: dikenali dari nama service atau nama image. */
    private static boolean layananMinio(String nama, Object layanan) {
        if (!(layanan instanceof Map<?, ?> peta)) {
            return false;
        }
        Object image = peta.get("image");
        return nama.toLowerCase().contains("minio")
                || (image != null && image.toString().toLowerCase().contains("minio"));
    }

    /**
     * Service datastore (Postgres/Redis/MinIO) — kelas yang port-nya tidak boleh
     * terbuka ke LAN/VPN. Dikenali dari nama service atau nama image.
     */
    private static boolean layananDatastore(String nama, Object layanan) {
        if (!(layanan instanceof Map<?, ?> peta)) {
            return false;
        }
        Object image = peta.get("image");
        String gabungan = (nama + " " + (image == null ? "" : image)).toLowerCase();
        return gabungan.contains("postgres")
                || gabungan.contains("redis")
                || gabungan.contains("minio");
    }

    private static List<String> periksa(Path berkas) throws Exception {
        List<String> pelanggaran = new ArrayList<>();
        Map<String, Object> isi = muat(berkas);
        for (Map.Entry<String, Object> layanan : layanan(isi).entrySet()) {
            for (Object port : portDari(layanan.getValue())) {
                String hostIp = hostIp(port);
                if (!LOOPBACK.equals(hostIp)) {
                    pelanggaran.add(berkas.getFileName() + " [" + layanan.getKey() + "] -> " + port);
                }
            }
        }
        return pelanggaran;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> muat(Path berkas) throws Exception {
        // Tag lokal compose (`!override`, `!reset`) bukan YAML standar dan tidak
        // dikenal SnakeYAML. Untuk penjaga port kita hanya perlu struktur
        // `services.*.ports`, jadi tag itu dinormalkan lebih dulu — nilainya
        // tetap terbaca, yang hilang hanya penanda "ganti, bukan tambah".
        String teks = Files.readString(berkas)
                .replace("!override", "")
                .replace("!reset", "");
        Object isi = new Yaml().load(teks);
        assertThat(isi).as("%s harus berupa mapping YAML", berkas.getFileName()).isInstanceOf(Map.class);
        return (Map<String, Object>) isi;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> layanan(Map<String, Object> isi) {
        Object services = isi.get("services");
        assertThat(services).as("compose wajib punya blok services").isInstanceOf(Map.class);
        return (Map<String, Object>) services;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> portDari(Object layanan) {
        if (!(layanan instanceof Map<?, ?> peta)) {
            return List.of();
        }
        Object ports = ((Map<String, Object>) peta).get("ports");
        return ports instanceof List<?> daftar ? (List<Object>) daftar : List.of();
    }

    /**
     * Host IP pada satu entri {@code ports:}; {@code null} berarti Docker akan
     * mem-bind ke semua antarmuka.
     *
     * <p>Bentuk pendek: {@code "127.0.0.1:6379:6379"} (3 bagian), {@code "6379:6379"}
     * (2 bagian = semua antarmuka), {@code 6379} (port saja = semua antarmuka).
     * Bentuk panjang: mapping dengan {@code host_ip}.
     */
    private static String hostIp(Object port) {
        if (port instanceof Map<?, ?> panjang) {
            Object host = panjang.get("host_ip");
            return host == null ? null : host.toString().trim();
        }
        String teks = String.valueOf(port).trim();
        if (teks.startsWith("[")) {
            // IPv6: "[::1]:6379:6379" — ambil isi kurung siku.
            int tutup = teks.indexOf(']');
            return tutup > 0 ? teks.substring(1, tutup) : null;
        }
        String[] bagian = teks.split(":");
        return bagian.length >= 3 ? bagian[0].trim() : null;
    }
}
