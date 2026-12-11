package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Penjaga agar password Redis tidak kembali menjadi argumen proses (issue #522).
 *
 * <p><b>Masalah yang dicegah:</b> compose pernah menjalankan
 * {@code redis-server ... --requirepass <password>}. Nilai itu terbaca di
 * {@code docker inspect kantin-redis} ({@code .Config.Cmd}) dan di {@code ps}
 * dalam container, lalu bertahan di metadata container selama container ada.
 *
 * <p>Uji ini menegakkan bentuk penggantinya: password dibaca entrypoint dari
 * berkas secret, sehingga yang tersisa di konfigurasi container hanya path.
 * Karena itu yang diperiksa bukan "apakah ada teks password" (mustahil — berkas
 * secret tidak ada di repo), melainkan bahwa **tidak ada jalur** yang menaruh
 * nilai password ke {@code command:} atau {@code environment:}.
 */
@DisplayName("Password Redis tidak masuk argumen proses / environment container (#522)")
class ComposeRedisKredensialTest {

    private static final Path COMPOSE = Path.of("docker-compose.yml");

    @Test
    @DisplayName("services.redis tidak punya command yang memuat --requirepass")
    @SuppressWarnings("unchecked")
    void redisTanpaArgumenPassword() throws Exception {
        Map<String, Object> redis = layanan("redis");

        assertThat(redis.get("command"))
                .as("redis.command harus dihapus; konfigurasi Redis pindah ke redis.conf "
                        + "yang ditulis entrypoint dari berkas secret")
                .isNull();

        assertThat(redis.get("entrypoint"))
                .as("redis memakai entrypoint skrip lewat `sh`, sehingga tidak bergantung "
                        + "pada bit eksekusi berkas (checkout Windows kehilangan bit +x)")
                .isEqualTo(List.of("/bin/sh", "/usr/local/bin/mulai-redis.sh"));
    }

    @Test
    @DisplayName("entrypoint menurunkan hak ke user redis, bukan root")
    void entrypointMenurunkanHak() throws Exception {
        String isi = Files.readString(Path.of("docker/redis/mulai-redis.sh"));

        assertThat(isi)
                .as("konfigurasi berisi password diserahkan ke user redis sebelum server jalan")
                .contains("chown redis:redis");
        assertThat(isi)
                .as("penurunan hak memakai entrypoint bawaan image (gosu/setpriv); tanpa ini "
                        + "redis-server berjalan sebagai root — regresi least-privilege (A02)")
                .contains("exec docker-entrypoint.sh redis-server");
    }

    @Test
    @DisplayName("entrypoint menolak backslash, bukan hanya spasi dan kutip")
    void entrypointMenolakBackslash() throws Exception {
        String isi = Files.readString(Path.of("docker/redis/mulai-redis.sh"));

        assertThat(isi)
                .as("backslash dibaca Redis sebagai escape di redis.conf, sehingga password "
                        + "yang dipakai berbeda dari isi berkas secret (gejala: NOAUTH)")
                .contains("atau backslash");
    }

    @Test
    @DisplayName("environment container redis tidak memuat nilai password")
    @SuppressWarnings("unchecked")
    void redisTanpaPasswordDiEnvironment() throws Exception {
        Map<String, Object> redis = layanan("redis");
        Map<String, Object> env = (Map<String, Object>) redis.get("environment");

        assertThat(env).as("redis.environment wajib ada (TZ + path berkas secret)").isNotNull();
        assertThat(env.keySet())
                .as("password tidak boleh masuk environment: `docker inspect .Config.Env` "
                        + "memperlihatkannya, jadi memindahkan password dari command ke env "
                        + "bukan perbaikan")
                .doesNotContain("REDIS_PASSWORD", "REDISCLI_AUTH");
        assertThat(env.get("REDIS_PASSWORD_FILE"))
                .as("hanya path berkasnya yang boleh terlihat")
                .isEqualTo("/run/secrets/redis_password");
    }

    @Test
    @DisplayName("redis membaca berkas secret yang dideklarasikan di tingkat atas")
    @SuppressWarnings("unchecked")
    void redisMemakaiSecret() throws Exception {
        Map<String, Object> redis = layanan("redis");

        assertThat(redis.get("secrets"))
                .as("redis.secrets harus memuat redis_password")
                .isEqualTo(List.of("redis_password"));

        Map<String, Object> secret = (Map<String, Object>) secrets().get("redis_password");
        assertThat(secret).as("blok secrets.redis_password wajib ada").isNotNull();

        String berkas = String.valueOf(secret.get("file"));
        assertThat(berkas)
                .as("berkas secret harus menunjuk ke luar repo-tracked content, "
                        + "boleh diarahkan lewat env")
                .contains("redis_password");
        assertThat(berkas)
                .as("jalur secret tidak boleh memuat nilai password")
                .doesNotContain("--requirepass");
    }

    @Test
    @DisplayName("redis-exporter juga membaca password dari berkas, bukan environment")
    @SuppressWarnings("unchecked")
    void exporterTanpaPasswordDiEnvironment() throws Exception {
        Map<String, Object> exporter = layanan("redis-exporter");
        Map<String, Object> env = (Map<String, Object>) exporter.get("environment");

        assertThat(env).as("exporter.environment wajib ada").isNotNull();
        assertThat(env.keySet())
                .as("exporter memakai --redis.password-file, bukan REDIS_PASSWORD")
                .doesNotContain("REDIS_PASSWORD");
        assertThat(String.valueOf(exporter.get("command")))
                .as("exporter harus diarahkan ke berkas secret")
                .contains("--redis.password-file=/run/secrets/redis_password");
    }

    @Test
    @DisplayName("tidak ada baris non-komentar yang menaruh password di command")
    void tidakAdaRequirepassDiBerkas() throws Exception {
        List<String> pelanggaran = Files.readAllLines(COMPOSE).stream()
                .filter(baris -> !baris.stripLeading().startsWith("#"))
                .filter(baris -> baris.contains("--requirepass"))
                .toList();

        assertThat(pelanggaran)
                .as("baris aktif yang memakai --requirepass (hanya komentar yang boleh menyebutnya): %s",
                        pelanggaran)
                .isEmpty();
    }

    // ---------------------------------------------------------------- isi

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compose() throws Exception {
        Object isi = new Yaml().load(Files.readString(COMPOSE));
        assertThat(isi).as("docker-compose.yml harus berupa mapping YAML").isInstanceOf(Map.class);
        return (Map<String, Object>) isi;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> layanan(String nama) throws Exception {
        Map<String, Object> services = (Map<String, Object>) compose().get("services");
        assertThat(services).as("compose wajib punya blok services").isNotNull();
        Object layanan = services.get(nama);
        assertThat(layanan).as("layanan %s wajib ada", nama).isInstanceOf(Map.class);
        return (Map<String, Object>) layanan;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> secrets() throws Exception {
        Object secrets = compose().get("secrets");
        assertThat(secrets).as("blok secrets tingkat atas wajib ada").isInstanceOf(Map.class);
        return (Map<String, Object>) secrets;
    }
}
