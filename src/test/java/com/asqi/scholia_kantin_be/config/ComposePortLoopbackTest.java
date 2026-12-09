package com.asqi.scholia_kantin_be.config;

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
 * <p><b>Cakupan:</b> uji ini hanya memeriksa berkas compose di dalam repo.
 * Berkas override di {@code _local-run/} berada di luar repo (tidak ter-track),
 * jadi pemeriksaan runtime {@code docker port} tetap wajib dilakukan di tiap
 * mesin — lihat {@code README-DEV.md}.
 *
 * <p>Aturan yang ditegakkan: setiap entri {@code ports:} yang mempublikasikan
 * port ke host harus menyebut {@code 127.0.0.1}. Entri tanpa host IP
 * ({@code "6379:6379"} atau {@code - 6379}) dianggap pelanggaran karena Docker
 * mem-bind-nya ke semua antarmuka.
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

    private static List<Path> berkasCompose() throws Exception {
        try (Stream<Path> isi = Files.list(Path.of(""))) {
            return isi
                    .filter(p -> p.getFileName().toString().matches("docker-compose.*\\.ya?ml"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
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
        Object isi = new Yaml().load(Files.readString(berkas));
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
