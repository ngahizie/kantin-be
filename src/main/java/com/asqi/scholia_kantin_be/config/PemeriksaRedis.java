package com.asqi.scholia_kantin_be.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * Penjaga startup Redis: tolak start bila {@code REDIS_PASSWORD} kosong di
 * lingkungan yang tidak boleh berjalan fail-open (issue #501).
 *
 * <p><b>Masalah yang ditutup:</b> {@code ${REDIS_PASSWORD:}} hanya memakai nilai
 * default bila variabelnya <b>tidak ada</b>; bila ada tetapi kosong, string kosong
 * itulah yang dipakai. Spring Data Redis lalu tidak mengirim {@code AUTH}
 * ({@code RedisPassword.of("")} = {@code RedisPassword.none()}), sehingga setiap
 * command ke Redis ber-{@code requirepass} gagal {@code NOAUTH}. Ketiga jalur
 * Redis menangkap kegagalan itu sebagai fail-open:
 * <ul>
 *   <li>{@code RateLimiterRedis} → rate limit hilang;</li>
 *   <li>{@code TokenBlacklistRedis} → token yang sudah dicabut dianggap belum dicabut;</li>
 *   <li>{@code IdleSesiRedis} → auto-logout tidak ditegakkan.</li>
 * </ul>
 * Gejalanya senyap: aplikasi tetap melayani request. Penjaga ini mengubahnya
 * menjadi kegagalan start yang menyebut variabel penyebabnya.
 *
 * <p><b>Kapan boleh kosong (opt-in eksplisit, bukan tebakan):</b> hanya bila
 * {@code kantin.redis.izinkan-tanpa-password=true}. Nilai itu <b>default
 * {@code false}</b> dan hanya dipasang untuk dev/uji
 * ({@code application-local.properties.example}, {@code pom.xml} surefire/failsafe).
 *
 * <p><b>Kenapa bukan inferensi profil/host:</b> {@code application.properties}
 * menetapkan {@code spring.profiles.active=${SPRING_PROFILES_ACTIVE:local}},
 * sehingga deployment produksi yang lupa menyetel {@code SPRING_PROFILES_ACTIVE}
 * akan terlihat sebagai "profil dev". Bila Redis-nya juga di mesin yang sama
 * ({@code REDIS_HOST} default {@code localhost}), inferensi profil+host justru
 * meloloskan konfigurasi yang paling sering terjadi di lapangan. Opt-in eksplisit
 * tidak bisa "kecelakaan aktif" — operator harus menuliskannya.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PemeriksaRedis {

    /** Properti password Redis yang diisi operator lewat {@code REDIS_PASSWORD}. */
    static final String PROPERTI_PASSWORD = "spring.data.redis.password";

    /** Properti host Redis — hanya untuk pesan diagnosis, bukan penentu keputusan. */
    static final String PROPERTI_HOST = "spring.data.redis.host";

    /** Opt-in eksplisit untuk mengizinkan start tanpa password (dev/uji saja). */
    static final String PROPERTI_IZINKAN_TANPA_PASSWORD = "kantin.redis.izinkan-tanpa-password";

    private final Environment environment;

    /**
     * Periksa password Redis sekali saat aplikasi siap.
     *
     * <p>Melempar exception = start dibatalkan, jadi tidak ada instance yang
     * melayani request dengan rate limit/blacklist/sesi idle yang mati senyap.
     *
     * @throws IllegalStateException bila password kosong dan lingkungan bukan
     *         dev lokal
     */
    @EventListener(ApplicationReadyEvent.class)
    public void periksa() {
        String sandi = environment.getProperty(PROPERTI_PASSWORD);
        String host = hostRedis();

        if (sandi != null && !sandi.isBlank()) {
            log.info("Redis memakai password (profil={}, host='{}').",
                    profilAktif(), host);
            return;
        }

        if (izinkanTanpaPassword()) {
            log.warn("REDIS_PASSWORD kosong, tetapi {} = true (profil={}, host='{}'): rate limit, "
                            + "blacklist token, dan sesi idle akan fail-open tanpa terlihat "
                            + "(issue #501). Nilai ini hanya untuk dev/uji.",
                    PROPERTI_IZINKAN_TANPA_PASSWORD, profilAktif(), host);
            return;
        }

        throw new IllegalStateException(
                "REDIS_PASSWORD kosong (profil=" + profilAktif() + ", host='" + host + "'): "
                        + "rate limit, blacklist token, dan sesi idle Redis akan fail-open tanpa "
                        + "terlihat — request tetap dilayani, token yang sudah dicabut dianggap "
                        + "belum dicabut, dan auto-logout tidak berjalan "
                        + "(OWASP A02:2025/A10:2025, issue #501). Isi REDIS_PASSWORD di .env "
                        + "(jangan dikosongkan). Untuk dev/uji yang memang berjalan tanpa Redis, "
                        + "set " + PROPERTI_IZINKAN_TANPA_PASSWORD + "=true secara eksplisit.");
    }

    /** Host Redis dari konfigurasi; default {@code localhost} seperti properti aplikasi. */
    private String hostRedis() {
        String host = environment.getProperty(PROPERTI_HOST);
        return (host == null || host.isBlank()) ? "localhost" : host.trim();
    }

    /** {@code true} hanya bila opt-in eksplisit diset {@code true}. */
    private boolean izinkanTanpaPassword() {
        return Boolean.TRUE.equals(environment.getProperty(
                PROPERTI_IZINKAN_TANPA_PASSWORD, Boolean.class, Boolean.FALSE));
    }

    /** Nama profil aktif untuk pesan log/exception. */
    private String profilAktif() {
        return Arrays.toString(environment.getActiveProfiles());
    }
}
