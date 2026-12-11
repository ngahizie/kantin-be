package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Uji perilaku entrypoint Redis (issue #522) terhadap skrip aslinya.
 *
 * <p>Skrip {@code docker/redis/mulai-redis.sh} dijalankan di shell sungguhan
 * dengan {@code redis-server} palsu di depan PATH, sehingga yang diperiksa
 * adalah apa yang **benar-benar menjadi argumen proses** dan apa yang ditulis ke
 * {@code redis.conf} — bukan tiruan logika di Java.
 *
 * <p>Hanya berjalan di Linux/macOS: skripnya POSIX {@code sh} dan memakai
 * permission 0600. Di Windows uji ini dilewati (CI menjalankannya).
 */
@DisplayName("Entrypoint Redis: password dari berkas secret, bukan argv (#522)")
class MulaiRedisScriptTest {

    private static final Path SKRIP = Path.of("docker/redis/mulai-redis.sh");

    @Test
    @DisplayName("berkas secret kosong membuat start GAGAL (fail-closed)")
    void kosongGagal(@TempDir Path tmp) throws Exception {
        abaikanWindows();
        Path kosong = Files.createFile(tmp.resolve("kosong"));

        Hasil hasil = jalankan(tmp, kosong);

        assertThat(hasil.kode())
                .as("container harus berhenti, bukan start tanpa password (issue #434)")
                .isEqualTo(1);
        assertThat(hasil.keluaranGabungan())
                .contains("berkas password Redis tidak ada atau kosong")
                .contains("scripts/siapkan-secret-redis.sh");
    }

    @Test
    @DisplayName("password sah: argv hanya path conf, conf memuat requirepass, mode 0600")
    void passwordSah(@TempDir Path tmp) throws Exception {
        abaikanWindows();
        Path berkas = Files.createFile(tmp.resolve("redis_password"));
        Files.writeString(berkas, "pw-uji-522");

        Hasil hasil = jalankan(tmp, berkas);

        assertThat(hasil.kode()).as("skrip harus sukses: %s", hasil.keluaranGabungan()).isZero();

        // Argumen yang diterima redis-server: hanya path konfigurasi.
        assertThat(hasil.keluaranGabungan())
                .as("password tidak boleh muncul di argv proses")
                .doesNotContain("pw-uji-522 --")
                .contains("ARGV:");
        String barisArgv = hasil.keluaranGabungan().lines()
                .filter(b -> b.startsWith("ARGV:"))
                .findFirst()
                .orElseThrow();
        assertThat(barisArgv)
                .as("argv redis-server hanya boleh berisi path conf")
                .contains("redis.conf")
                .doesNotContain("pw-uji-522");

        // Isi konfigurasi yang ditulis entrypoint.
        Path conf = tmp.resolve("conf/redis.conf");
        assertThat(conf).as("entrypoint harus menulis redis.conf").exists();
        String isi = Files.readString(conf);
        assertThat(isi)
                .contains("requirepass \"pw-uji-522\"")
                .contains("appendonly yes")
                .contains("maxmemory 256mb")
                .contains("maxmemory-policy noeviction");

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(conf)))
                .as("berkas konfigurasi berisi password: hanya pemilik yang boleh membacanya")
                .isEqualTo("rw-------");
    }

    @Test
    @DisplayName("password dengan spasi atau kutip ditolak, bukan ditulis rusak")
    void passwordTidakSahDitolak(@TempDir Path tmp) throws Exception {
        abaikanWindows();
        Path berkas = Files.createFile(tmp.resolve("redis_password"));
        Files.writeString(berkas, "pw dengan spasi");

        Hasil hasil = jalankan(tmp, berkas);

        assertThat(hasil.kode()).isEqualTo(1);
        assertThat(hasil.keluaranGabungan()).contains("mengandung spasi");
    }

    @Test
    @DisplayName("password dengan backslash ditolak: Redis membacanya sebagai escape")
    void passwordBackslashDitolak(@TempDir Path tmp) throws Exception {
        abaikanWindows();
        Path berkas = Files.createFile(tmp.resolve("redis_password"));
        Files.writeString(berkas, "pw\\uji");

        Hasil hasil = jalankan(tmp, berkas);

        assertThat(hasil.kode())
                .as("tanpa penolakan ini Redis memakai nilai berbeda dari berkas secret")
                .isEqualTo(1);
        assertThat(hasil.keluaranGabungan()).contains("backslash");
    }

    // ---------------------------------------------------------------- isi

    private static void abaikanWindows() {
        assumeFalse(
                System.getProperty("os.name", "").toLowerCase().contains("win"),
                "skrip POSIX; di Windows dilewati (CI Linux yang menjalankan)");
    }

    /**
     * Jalankan skrip dengan {@code redis-server} palsu di depan PATH. Palsunya
     * mencetak argv yang diterima lalu isi berkas konfigurasi, supaya uji bisa
     * memeriksa keduanya tanpa menjalankan Redis sungguhan.
     */
    private static Hasil jalankan(Path tmp, Path berkasPassword) throws Exception {
        assertThat(SKRIP).as("skrip entrypoint wajib ada di repo").exists();

        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path palsu = bin.resolve("redis-server");
        Files.writeString(palsu, """
                #!/bin/sh
                echo "ARGV: $@"
                """);
        palsu.toFile().setExecutable(true);

        Path conf = tmp.resolve("conf/redis.conf");
        ProcessBuilder pb = new ProcessBuilder(
                "sh", SKRIP.toAbsolutePath().toString());
        pb.environment().put("PATH", bin.toAbsolutePath() + ":" + System.getenv("PATH"));
        pb.environment().put("REDIS_PASSWORD_FILE", berkasPassword.toAbsolutePath().toString());
        pb.environment().put("REDIS_CONF", conf.toAbsolutePath().toString());
        pb.redirectErrorStream(true);

        Process proses = pb.start();
        String keluaran = new String(proses.getInputStream().readAllBytes());
        boolean selesai = proses.waitFor(30, TimeUnit.SECONDS);
        assertThat(selesai).as("skrip tidak selesai dalam 30 detik").isTrue();
        return new Hasil(proses.exitValue(), keluaran);
    }

    private record Hasil(int kode, String keluaranGabungan) {
    }
}
