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
 * Penjaga startup Redis: tolak start bila {@code REDIS_PASSWORD} kosong atau
 * Redis non-loopback diakses tanpa TLS (issue #501 &amp; #502).
 *
 * <p><b>Masalah yang ditutup (#501):</b> {@code ${REDIS_PASSWORD:}} hanya memakai
 * nilai default bila variabelnya <b>tidak ada</b>; bila ada tetapi kosong, string
 * kosong itulah yang dipakai. Spring Data Redis lalu tidak mengirim {@code AUTH}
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
 * <p><b>Masalah yang ditutup (#502):</b> tanpa TLS, password Redis dan isi kunci
 * ({@code rl:}, {@code bl:}, {@code idle:}) melintas plaintext. Penyerang yang
 * bisa menyadap jalur memperoleh password Redis, lalu dapat menghapus
 * {@code bl:*} sehingga token yang sudah dicabut berlaku kembali. Karena kode
 * tidak bisa membedakan "VPC privat satu host" dari "jaringan bersama", host
 * non-loopback tanpa TLS <b>ditolak</b>; pengecualian harus ditulis eksplisit.
 *
 * <p><b>Kapan pengecualian boleh (opt-in eksplisit, bukan tebakan):</b>
 * <ul>
 *   <li>password kosong: hanya bila {@code kantin.redis.izinkan-tanpa-password=true};</li>
 *   <li>plaintext ke host non-loopback: hanya bila
 *       {@code kantin.redis.izinkan-plaintext-non-lokal=true}.</li>
 * </ul>
 * Keduanya <b>default {@code false}</b> dan hanya dipasang untuk dev/uji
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

    /** Properti host Redis — dipakai untuk mengecualikan loopback, dan untuk pesan diagnosis. */
    static final String PROPERTI_HOST = "spring.data.redis.host";

    /** Opt-in eksplisit untuk mengizinkan start tanpa password (dev/uji saja). */
    static final String PROPERTI_IZINKAN_TANPA_PASSWORD = "kantin.redis.izinkan-tanpa-password";

    /** Properti yang menandakan koneksi Redis memakai TLS. */
    static final String PROPERTI_SSL_ENABLED = "spring.data.redis.ssl.enabled";

    /** Bundle TLS (CA/truststore); kehadirannya juga berarti TLS aktif. */
    static final String PROPERTI_SSL_BUNDLE = "spring.data.redis.ssl.bundle";

    /** Opt-out eksplisit untuk mengizinkan plaintext ke host Redis non-loopback. */
    static final String PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL =
            "kantin.redis.izinkan-plaintext-non-lokal";

    /**
     * URL Redis. Bila diset, Spring Boot <b>mengabaikan</b> host/port/password dan
     * memakai isi URL — termasuk memanggil {@code useSsl()} untuk skema
     * {@code rediss://}. Penjaga wajib membacanya, kalau tidak host dianggap
     * {@code localhost} (default) dan plaintext ke host remote lolos tanpa suara.
     */
    static final String PROPERTI_URL = "spring.data.redis.url";

    /** Host yang menunjuk mesin sendiri sehingga plaintext masih wajar (#502). */
    private static final Set<String> HOST_LOKAL = Set.of(
            "localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1");

    private final Environment environment;

    /**
     * Periksa konfigurasi Redis sekali saat aplikasi siap.
     *
     * <p>Melempar exception = start dibatalkan, jadi tidak ada instance yang
     * melayani request dengan rate limit/blacklist/sesi idle yang mati senyap
     * atau dengan kredensial Redis melintas plaintext.
     *
     * @throws IllegalStateException bila password kosong tanpa opt-in, atau host
     *         Redis non-loopback diakses tanpa TLS tanpa opt-out eksplisit
     */
    @EventListener(ApplicationReadyEvent.class)
    public void periksa() {
        periksaPassword();
        periksaTls();
    }

    /**
     * Tolak start bila password Redis kosong dan operator tidak menulis opt-in.
     *
     * @throws IllegalStateException bila password kosong tanpa opt-in eksplisit
     */
    private void periksaPassword() {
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

    /**
     * Tolak start bila Redis non-loopback diakses tanpa TLS dan tanpa opt-out.
     *
     * <p>Loopback dilewatkan karena jalur itu tidak melewati jaringan; penyerang
     * yang bisa menyadapnya sudah memiliki eksekusi kode di mesin yang sama.
     *
     * @throws IllegalStateException bila host non-loopback, TLS nonaktif, dan
     *         opt-out eksplisit tidak diset
     */
    private void periksaTls() {
        String host = hostRedis();

        if (tlsAktif()) {
            log.info("Koneksi Redis memakai TLS (host='{}').", host);
            return;
        }

        if (hostLokal(host)) {
            log.debug("Redis loopback '{}' tanpa TLS: hanya lewat mesin sendiri (issue #502).", host);
            return;
        }

        if (izinkanPlaintextNonLokal()) {
            log.warn("Redis host non-loopback '{}' TANPA TLS, tetapi {} = true: password Redis dan "
                            + "isi cache (rl:/bl:/idle:) melintas plaintext (issue #502). Nilai ini "
                            + "hanya boleh dipakai bila host terbukti berada di VPC privat tanpa "
                            + "jaringan bersama.",
                    host, PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL);
            return;
        }

        throw new IllegalStateException(
                "Redis host non-loopback '" + host + "' tetapi TLS NONAKTIF: password Redis dan "
                        + "isi cache (rl:, bl:, idle:) melintas plaintext. Penyerang yang menyadap "
                        + "jalur dapat memperoleh password lalu menghapus bl:* sehingga token yang "
                        + "sudah dicabut berlaku lagi (OWASP A04:2025, issue #502). Aktifkan "
                        + PROPERTI_SSL_ENABLED + "=true (tambahkan " + PROPERTI_SSL_BUNDLE
                        + " untuk CA privat; verifikasi hostname TIDAK otomatis — lihat "
                        + "docs/tls-redis.md §4), atau — hanya bila host "
                        + "terbukti satu VPC privat tanpa jaringan bersama — set "
                        + PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL + "=true secara eksplisit. Bila "
                        + "Redis berada di mesin yang sama, arahkan REDIS_HOST ke loopback.");
    }

    /** Host Redis dari konfigurasi; default {@code localhost} seperti properti aplikasi. */
    private String hostRedis() {
        String url = environment.getProperty(PROPERTI_URL);
        if (url != null && !url.isBlank()) {
            return hostDariUrl(url);
        }
        String host = environment.getProperty(PROPERTI_HOST);
        return (host == null || host.isBlank()) ? "localhost" : host.trim();
    }

    /**
     * Ambil host dari {@code spring.data.redis.url} (mis. {@code redis://host:6379/0}).
     *
     * <p>URL yang tidak bisa dibaca mengembalikan teks mentahnya supaya diperlakukan
     * sebagai host non-loopback — fail-closed, bukan diam-diam lolos sebagai
     * {@code localhost}.
     *
     * @param url nilai {@code spring.data.redis.url}
     * @return host hasil parse, atau teks mentah bila URL tidak valid
     */
    static String hostDariUrl(String url) {
        String bersih = url.trim();
        try {
            String host = java.net.URI.create(bersih).getHost();
            return (host == null || host.isBlank()) ? bersih : host;
        } catch (IllegalArgumentException e) {
            return bersih;
        }
    }

    /** {@code true} hanya bila opt-in eksplisit diset {@code true}. */
    private boolean izinkanTanpaPassword() {
        return Boolean.TRUE.equals(environment.getProperty(
                PROPERTI_IZINKAN_TANPA_PASSWORD, Boolean.class, Boolean.FALSE));
    }

    /** {@code true} hanya bila opt-out plaintext non-loopback diset {@code true}. */
    private boolean izinkanPlaintextNonLokal() {
        return Boolean.TRUE.equals(environment.getProperty(
                PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL, Boolean.class, Boolean.FALSE));
    }

    /**
     * {@code true} bila koneksi Redis dikonfigurasi memakai TLS, baik lewat
     * {@code spring.data.redis.ssl.enabled} maupun keberadaan bundle TLS.
     */
    private boolean tlsAktif() {
        if (Boolean.TRUE.equals(environment.getProperty(
                PROPERTI_SSL_ENABLED, Boolean.class, Boolean.FALSE))) {
            return true;
        }
        String bundle = environment.getProperty(PROPERTI_SSL_BUNDLE);
        if (bundle != null && !bundle.isBlank()) {
            return true;
        }
        // Skema rediss:// membuat Boot memanggil useSsl() walau dua properti di atas
        // kosong (LettuceConnectionConfiguration#customizeConfigurationFromUrl).
        String url = environment.getProperty(PROPERTI_URL);
        return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("rediss://");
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
