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
 *   <li>{@code services.redis.environment} memuat {@code REDISCLI_AUTH} yang
 *       merujuk {@code ${REDIS_PASSWORD:?...}} — fail-fast tetap ada;</li>
 *   <li>perintah healthcheck <b>tidak</b> memuat {@code -a}/{@code --pass} dan
 *       tidak menyebut nama variabel password;</li>
 *   <li>{@code command:} redis-server tetap memakai
 *       {@code ${REDIS_PASSWORD:?}} supaya compose gagal start tanpa password.</li>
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
    @DisplayName("environment redis menyetel REDISCLI_AUTH dengan fail-fast ${REDIS_PASSWORD:?}")
    void rediscliAuthDiset() throws Exception {
        Map<String, Object> env = environmentRedis();

        assertThat(env).as("services.redis.environment wajib ada").isNotNull();
        Object nilai = env.get("REDISCLI_AUTH");
        assertThat(nilai)
                .as("REDISCLI_AUTH wajib diset agar redis-cli tidak butuh -a (#509)")
                .isNotNull();
        assertThat(String.valueOf(nilai))
                .as("fail-fast: compose harus menolak start bila REDIS_PASSWORD kosong")
                .contains("REDIS_PASSWORD:?");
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
    @DisplayName("requirepass redis-server tetap fail-fast tanpa REDIS_PASSWORD")
    void requirepassTetapFailFast() throws Exception {
        Object command = layananRedis().get("command");
        assertThat(command).as("services.redis.command wajib ada").isNotNull();

        String teks = String.valueOf(command);
        assertThat(teks)
                .as("requirepass harus tetap ada (issue #434)")
                .contains("--requirepass");
        assertThat(teks)
                .as("password Redis wajib fail-fast bila env kosong")
                .contains("REDIS_PASSWORD:?");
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
