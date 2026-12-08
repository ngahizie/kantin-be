package com.asqi.scholia_kantin_be.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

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
 * <p><b>Kapan boleh kosong:</b> hanya bila seluruh profil aktif adalah profil dev
 * ({@code local}/{@code test}/{@code demo}/{@code loadtest}) <b>dan</b> host Redis
 * menunjuk mesin sendiri. Syarat host ini penting: deployment produksi yang lupa
 * mengganti profil tetap diperiksa, mengikuti pola {@link PemeriksaTlsDatabase}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PemeriksaRedis {

    /** Properti password Redis yang diisi operator lewat {@code REDIS_PASSWORD}. */
    static final String PROPERTI_PASSWORD = "spring.data.redis.password";

    /** Properti host Redis — dipakai untuk mengecualikan dev yang benar-benar lokal. */
    static final String PROPERTI_HOST = "spring.data.redis.host";

    /** Profil dev, disamakan dengan penjaga TLS/peran database. */
    static final Set<String> PROFIL_DEV = Set.of("local", "test", "demo", "loadtest");

    /** Host yang menunjuk mesin sendiri (loopback). */
    private static final Set<String> HOST_LOKAL = Set.of(
            "localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1");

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

        if (profilDev() && hostLokal(host)) {
            log.warn("REDIS_PASSWORD kosong di profil dev {} + host lokal '{}': rate limit, "
                            + "blacklist token, dan sesi idle akan fail-open tanpa terlihat "
                            + "(issue #501).",
                    profilAktif(), host);
            return;
        }

        throw new IllegalStateException(
                "REDIS_PASSWORD kosong (profil=" + profilAktif() + ", host='" + host + "'): "
                        + "rate limit, blacklist token, dan sesi idle Redis akan fail-open tanpa "
                        + "terlihat — request tetap dilayani, token yang sudah dicabut dianggap "
                        + "belum dicabut, dan auto-logout tidak berjalan "
                        + "(OWASP A02:2025/A10:2025, issue #501). Isi REDIS_PASSWORD di .env "
                        + "(jangan dikosongkan). Start tanpa password hanya diizinkan untuk profil "
                        + "dev (local/test/demo/loadtest) dengan host Redis loopback.");
    }

    /** Host Redis dari konfigurasi; default {@code localhost} seperti properti aplikasi. */
    private String hostRedis() {
        String host = environment.getProperty(PROPERTI_HOST);
        return (host == null || host.isBlank()) ? "localhost" : host.trim();
    }

    /**
     * {@code true} bila seluruh profil aktif adalah profil dev, atau tidak ada
     * profil aktif sama sekali (konteks uji tanpa profil).
     */
    private boolean profilDev() {
        String[] aktif = environment.getActiveProfiles();
        if (aktif.length == 0) {
            return true;
        }
        return Arrays.stream(aktif)
                .allMatch(p -> PROFIL_DEV.stream().anyMatch(d -> d.equalsIgnoreCase(p)));
    }

    /** Nama profil aktif untuk pesan log/exception. */
    private String profilAktif() {
        return Arrays.toString(environment.getActiveProfiles());
    }

    /**
     * {@code true} bila host menunjuk loopback ({@code localhost}, {@code 127.0.0.1},
     * {@code ::1}). Case-insensitive; spasi tepi diabaikan.
     *
     * @param host nilai {@code spring.data.redis.host}
     * @return {@code true} untuk host mesin sendiri
     */
    static boolean hostLokal(String host) {
        return host != null && HOST_LOKAL.contains(host.trim().toLowerCase(Locale.ROOT));
    }
}
