package com.asqi.scholia_kantin_be.security.idle;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Kunci nilai <b>fallback</b> {@code @Value} batas idle (tindak lanjut review #476).
 *
 * <p>{@code application.properties} sudah memakai default 900 detik, tetapi anotasi
 * {@code @Value} menyimpan fallback sendiri yang dipakai bila properti tidak
 * tersedia (konteks uji, profil lain, atau properti terhapus). Sebelumnya fallback
 * itu 120 detik, sehingga ada jalur yang diam-diam memakai 2 menit sementara
 * dokumentasi dan endpoint {@code /api/auth/me} menyebut 900.
 *
 * <p>Uji ini sengaja menjalankan konteks <b>tanpa</b> memuat
 * {@code application.properties} — satu-satunya cara mengeksekusi jalur fallback
 * anotasi, karena uji lain selalu mengoper nilai langsung ke konstruktor.
 */
@DisplayName("#476 — fallback batas idle (IdleSesiRedis)")
class IdleSesiRedisDefaultTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withUserConfiguration(IdleSesiRedis.class);

    @Test
    @DisplayName("tanpa properti: fallback @Value = 900 detik (bukan 120)")
    void fallbackDefault900Detik() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(IdleSesiRedis.class);
            assertThat(context.getBean(IdleSesiRedis.class).detik())
                    .as("fallback anotasi harus sama dengan default application.properties")
                    .isEqualTo(900L);
        });
    }

    @Test
    @DisplayName("properti eksplisit menimpa fallback")
    void propertiMenimpaFallback() {
        runner.withPropertyValues("kantin.auth.idle-timeout-seconds=42")
                .run(context -> assertThat(context.getBean(IdleSesiRedis.class).detik())
                        .isEqualTo(42L));
    }
}
