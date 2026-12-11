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
 * Penjaga kredensial healthcheck Redis di berkas compose yang <b>di-track</b>
 * (issue #509, temuan INFO-R03 audit Redis 2026-12-07).
 *
 * <p><b>Masalah yang dicegah:</b> healthcheck lama memakai
 * {@code redis-cli --no-auth-warning -a "$REDIS_PASSWORD" ping}. Argumen proses
 * bisa dibaca proses lain di namespace yang sama dan muncul di keluaran
 * diagnostik ({@code ps}, crash dump), jadi password ikut terekspos walau
 * container terisolasi. {@code redis-cli} membaca {@code REDISCLI_AUTH} sendiri,
 * sehingga kredensial cukup berada di environment container.
 *
 * <p><b>Aturan yang ditegakkan:</b>
 * <ol>
 *   <li>perintah healthcheck <b>tidak</b> memuat {@code -a}/{@code --pass} dan
 *       tidak menyebut nama variabel password; kredensial diambil dari berkas
 *       secret ke {@code REDISCLI_AUTH} proses {@code redis-cli};</li>
 *   <li>password <b>tidak</b> ada di {@code environment:} container — sejak
 *       #522 {@code docker inspect .Config.Env} pun tidak boleh memuatnya;</li>
 *   <li>fail-fast tanpa password tetap ada, kini di entrypoint: berkas secret
 *       kosong/tidak ada membuat container berhenti (perilakunya diuji
 *       {@link MulaiRedisScriptTest}).</li>
 * </ol>
 *
 * <p>Uji ini statis (tanpa Docker). Bukti runtime — {@code docker inspect}
 * {@code .State.Health.Status} dan {@code ps} di dalam container — dilakukan
 * manual saat menyiapkan PR karena CI tidak menjalankan compose.
 */
@DisplayName("Healthcheck Redis memakai REDISCLI_AUTH, bukan argumen -a (#509)")
class ComposeRedisHealthcheckTest {

    private static final Path COMPOSE = Path.of("docker-compose.yml");

    @Test
    @DisplayName("healthcheck mengambil password dari berkas secret, bukan environment")
    void healthcheckMengambilPasswordDariSecret() throws Exception {
        String perintah = perintahHealthcheck();

        assertThat(perintah)
                .as("redis-cli tetap memakai REDISCLI_AUTH, tidak butuh -a (#509)")
                .contains("REDISCLI_AUTH");
        assertThat(perintah)
                .as("nilai REDISCLI_AUTH dibaca dari berkas secret saat healthcheck jalan (#522)")
                .contains("/run/secrets/redis_password");

        Map<String, Object> env = environmentRedis();
        assertThat(env).as("services.redis.environment wajib ada").isNotNull();
        assertThat(env.keySet())
                .as("password tidak boleh ada di environment container (#522)")
                .doesNotContain("REDISCLI_AUTH", "REDIS_PASSWORD");
    }

    @Test
    @DisplayName("perintah healthcheck tidak memuat password sebagai argumen")
    void healthcheckTanpaArgumenPassword() throws Exception {
        String perintah = perintahHealthcheck();

        assertThat(perintah)
                .as("healthcheck wajib memanggil redis-cli")
                .contains("redis-cli");
        assertThat(perintah)
                .as("jangan pakai -a/--pass: password akan tampil di `ps` (#509)")
                .doesNotContain("-a ")
                .doesNotContain("--pass")
                .doesNotContain("REDIS_PASSWORD");
    }

    @Test
    @DisplayName("fail-fast tanpa password dipindah ke entrypoint, bukan hilang")
    void failFastDipindahKeEntrypoint() throws Exception {
        // command: tidak lagi memuat --requirepass (#522); jaminan "tanpa
        // password = tidak start" kini dipegang entrypoint yang membaca secret.
        assertThat(layananRedis().get("command"))
                .as("command redis-server harus kosong: password pindah ke redis.conf (#522)")
                .isNull();

        Object env = layananRedis().get("environment");
        assertThat(String.valueOf(env))
                .as("entrypoint perlu tahu lokasi berkas secret")
                .contains("REDIS_PASSWORD_FILE");

        Path skrip = Path.of("docker/redis/mulai-redis.sh");
        assertThat(skrip)
                .as("entrypoint wajib ada di repo, bukan hanya di mesin dev")
                .exists();
        String isi = Files.readString(skrip);
        assertThat(isi)
                .as("entrypoint wajib menolak start bila berkas secret kosong/tidak ada")
                .contains("[ ! -s \"$berkas\" ]")
                .contains("exit 1");
        assertThat(isi)
                .as("requirepass harus tetap ditulis ke redis.conf (issue #434)")
                .contains("requirepass");
    }

    // ---------------------------------------------------------------- isi

    @SuppressWarnings("unchecked")
    private static Map<String, Object> layananRedis() throws Exception {
        assertThat(Files.exists(COMPOSE))
                .as("uji harus dijalankan dari root repo (docker-compose.yml tidak ditemukan)")
                .isTrue();
        Object isi = new Yaml().load(Files.readString(COMPOSE));
        assertThat(isi).as("docker-compose.yml harus mapping YAML").isInstanceOf(Map.class);
        Object services = ((Map<String, Object>) isi).get("services");
        assertThat(services).as("compose wajib punya blok services").isInstanceOf(Map.class);
        Object redis = ((Map<String, Object>) services).get("redis");
        assertThat(redis).as("compose wajib punya service redis").isInstanceOf(Map.class);
        return (Map<String, Object>) redis;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> environmentRedis() throws Exception {
        Object env = layananRedis().get("environment");
        if (env == null) {
            return null;
        }
        if (env instanceof Map<?, ?>) {
            return (Map<String, Object>) env;
        }
        // Bentuk daftar: ["KUNCI=nilai", ...]
        Map<String, Object> hasil = new java.util.LinkedHashMap<>();
        for (Object baris : (List<Object>) env) {
            String teks = String.valueOf(baris);
            int samaDengan = teks.indexOf('=');
            hasil.put(samaDengan < 0 ? teks : teks.substring(0, samaDengan),
                    samaDengan < 0 ? "" : teks.substring(samaDengan + 1));
        }
        return hasil;
    }

    @SuppressWarnings("unchecked")
    private static String perintahHealthcheck() throws Exception {
        Object hc = layananRedis().get("healthcheck");
        assertThat(hc).as("services.redis.healthcheck wajib ada").isInstanceOf(Map.class);
        Object test = ((Map<String, Object>) hc).get("test");
        assertThat(test).as("healthcheck.test wajib ada").isNotNull();
        return String.valueOf(test);
    }
}
