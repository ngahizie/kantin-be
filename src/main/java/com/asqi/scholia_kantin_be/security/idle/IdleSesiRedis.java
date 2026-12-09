package com.asqi.scholia_kantin_be.security.idle;

import com.asqi.scholia_kantin_be.component.metrics.MetrikSesiIdle;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import io.jsonwebtoken.Claims;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Sesi idle per token, dipakai untuk auto-logout semua peran.
 *
 * <p>Nilai kunci Redis adalah cap waktu aktivitas terakhir (epoch ms), bukan
 * sekadar penanda TTL. Pemeriksaan dan penyegaran dilakukan <b>atomik di dalam
 * satu skrip Lua</b> (tindak lanjut review PR #463): sebelumnya klien melakukan
 * GET lalu SET — dua round-trip per request, dan sesi yang sudah kedaluwarsa
 * sempat disegarkan sebelum ditolak sehingga request berikutnya lolos.
 *
 * <p>Redis yang mati bersifat <b>fail-open</b>, sama seperti blacklist token:
 * operasi kasir tidak boleh macet karena infrastruktur sesi. Setiap kejadian
 * fail-open dan setiap penolakan dicatat sebagai metrik
 * ({@link MetrikSesiIdle}) supaya tidak hanya terlihat di log.
 *
 * <p>Kunci memakai {@code jti} JWT. Bila issuer tidak mengirim {@code jti},
 * kunci memakai hash SHA-256 token — token mentah tidak pernah disimpan di Redis.
 */
@Component
@Slf4j
public class IdleSesiRedis {
    /** Prefix kunci Redis; tidak mengandung data pengguna. */
    public static final String PREFIX = "idle:";

    /** TTL cadangan bila JWT tidak memuat klaim {@code exp}. */
    private static final Duration TTL_TANPA_EXP = Duration.ofHours(24);

    /**
     * Cek + segarkan dalam satu langkah.
     *
     * <p>ARGV[1] cap waktu sekarang, ARGV[2] batas idle (ms), ARGV[3] TTL (ms),
     * ARGV[4] usia token sejak {@code iat} (ms).
     *
     * <p><b>Kunci hilang bukan berarti sesi baru (issue #506).</b> Sebelumnya
     * {@code FLUSHALL}, eviction, atau restart Redis tanpa AOF membuat setiap
     * token mendapat jendela idle baru — token yang seharusnya sudah logout
     * tetap diterima sampai {@code exp}. Sekarang token yang <b>lebih tua</b>
     * dari batas idle dan tidak punya jejak sesi ditolak (fail-closed), sedangkan
     * token yang masih muda (baru login / sesi pertama) tetap diterima.
     *
     * <p>Kembalian 1 = sesi aktif (kunci dibuat/disentuh), 0 = idle melewati
     * batas (<b>tidak</b> disentuh, supaya request berikutnya tetap ditolak).
     */
    private static final String LUA = """
            local lama = redis.call('GET', KEYS[1])
            local sekarang = tonumber(ARGV[1])
            local batas = tonumber(ARGV[2])
            local usia = tonumber(ARGV[4]) or 0
            if not lama then
              if usia > batas then
                return 0
              end
              redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
              return 1
            end
            if (sekarang - tonumber(lama)) > batas then
              return 0
            end
            redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
            return 1
            """;

    private static final DefaultRedisScript<Long> SKRIP =
            new DefaultRedisScript<>(LUA, Long.class);

    /** Cek tanpa menyegarkan cap waktu; kunci baru tetap dibuat sebagai titik awal. */
    private static final String LUA_TANPA_SEGARKAN = """
            local lama = redis.call('GET', KEYS[1])
            local sekarang = tonumber(ARGV[1])
            local batas = tonumber(ARGV[2])
            local usia = tonumber(ARGV[4]) or 0
            if not lama then
              if usia > batas then
                return 0
              end
              redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[3])
              return 1
            end
            if (sekarang - tonumber(lama)) > batas then
              return 0
            end
            return 1
            """;

    private static final DefaultRedisScript<Long> SKRIP_TANPA_SEGARKAN =
            new DefaultRedisScript<>(LUA_TANPA_SEGARKAN, Long.class);

    private final StringRedisTemplate redis;
    private final Duration batasIdle;
    private final MetrikSesiIdle metrik;

    /** Konstruktor untuk unit test tanpa metrik. */
    public IdleSesiRedis(StringRedisTemplate redis, long detik) {
        this(redis, detik, (MetrikSesiIdle) null);
    }

    public IdleSesiRedis(StringRedisTemplate redis, long detik, MetrikSesiIdle metrik) {
        this.redis = redis;
        this.batasIdle = Duration.ofSeconds(Math.max(1, detik));
        this.metrik = metrik;
    }

    @Autowired
    public IdleSesiRedis(StringRedisTemplate redis,
                         @Value("${kantin.auth.idle-timeout-seconds:900}") long detik,
                         ObjectProvider<MetrikSesiIdle> metrikProvider) {
        this(redis, detik, metrikProvider.getIfAvailable());
    }

    /** Batas idle yang diset (detik), dipakai endpoint {@code /api/auth/me}. */
    public long detik() {
        return batasIdle.getSeconds();
    }

    /**
     * Periksa apakah sesi masih aktif, sekaligus menyegarkan cap waktunya.
     *
     * <p>Satu round-trip Redis: {@code GET} + {@code SET} dijalankan di server
     * lewat skrip, jadi dua request paralel tidak bisa saling menimpa cap waktu
     * secara tidak konsisten.
     *
     * @return {@code false} hanya bila idle melewati batas; {@code true} untuk
     *         sesi baru dan bila Redis tidak bisa dihubungi (fail-open)
     */
    public boolean periksaDanSegarkan(Claims claims, String token, SumberToken sumber) {
        return periksa(claims, token, sumber, SKRIP);
    }

    /** Cek sesi tanpa memperbarui cap waktu aktivitas. */
    public boolean periksaTanpaSegarkan(Claims claims, String token, SumberToken sumber) {
        return periksa(claims, token, sumber, SKRIP_TANPA_SEGARKAN);
    }

    /** Jalankan skrip idle terpilih; {@code false} hanya bila sesi sudah idle. */
    private boolean periksa(Claims claims, String token, SumberToken sumber,
                            DefaultRedisScript<Long> skrip) {
        String kunci = kunci(claims, token, sumber);
        long sekarang = System.currentTimeMillis();
        long ttl = Math.max(1, ttlPenyimpanan(claims).toMillis());
        long usia = usiaToken(claims, sekarang);
        try {
            Long hasil = redis.execute(skrip, List.of(kunci),
                    String.valueOf(sekarang),
                    String.valueOf(batasIdle.toMillis()),
                    String.valueOf(ttl),
                    String.valueOf(usia));
            // null tidak diharapkan dari skrip ini; diperlakukan fail-open.
            boolean aktif = hasil == null || hasil == 1L;
            if (!aktif && metrik != null) {
                metrik.ditolak();
            }
            return aktif;
        } catch (RuntimeException e) {
            if (metrik != null) {
                metrik.failOpen();
            }
            log.warn("Cek sesi idle gagal (fail-open): {}", e.getMessage());
            return true;
        }
    }

    /**
     * Hapus kunci sesi idle milik token — dipanggil saat token dicabut
     * (issue #469).
     *
     * <p>Tanpa ini kunci lama tetap ada sampai sisa umur JWT habis, padahal
     * tokennya sudah masuk blacklist: tidak berbahaya, tetapi menumpuk.
     * Kegagalan Redis tidak menggagalkan pencabutan — blacklist tetap menolak
     * tokennya.
     */
    public void hapus(Claims claims, String token, SumberToken sumber) {
        try {
            redis.delete(kunci(claims, token, sumber));
        } catch (RuntimeException e) {
            log.warn("Hapus kunci sesi idle gagal (diabaikan): {}", e.getMessage());
        }
    }

    /**
     * Usia token sejak {@code iat} (ms). {@code 0} bila klaim tidak ada —
     * token tanpa {@code iat} diperlakukan sebagai sesi baru agar tidak ada
     * jalur yang tiba-tiba menolak token sah hanya karena klaim opsional hilang.
     */
    private static long usiaToken(Claims claims, long sekarang) {
        Date iat = claims == null ? null : claims.getIssuedAt();
        return iat == null ? 0L : Math.max(0L, sekarang - iat.getTime());
    }

    /** Bentuk kunci Redis dari {@code jti} atau hash token. */
    String kunci(Claims claims, String token, SumberToken sumber) {
        String jti = claims == null ? null : claims.get("jti", String.class);
        String id = (jti == null || jti.isBlank()) ? hash(token) : jti;
        // Locale.ROOT: tanpa itu, locale Turki mengubah 'I' menjadi 'ı' dan kunci
        // antar-instance bisa berbeda.
        return PREFIX + sumber.name().toLowerCase(Locale.ROOT) + ":" + id;
    }

    /** TTL kunci tidak boleh melebihi umur token JWT. */
    private Duration ttlPenyimpanan(Claims claims) {
        if (claims == null) {
            return TTL_TANPA_EXP;
        }
        Date exp = claims.getExpiration();
        if (exp == null) {
            return TTL_TANPA_EXP;
        }
        long sisaDetik = (exp.getTime() - System.currentTimeMillis()) / 1000;
        return sisaDetik <= batasIdle.getSeconds()
                ? batasIdle
                : Duration.ofSeconds(sisaDetik);
    }

    private static String hash(String token) {
        try {
            byte[] dia = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(dia);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 wajib ada di JRE; jangan sampai pencatatan sesi menggagalkan
            // autentikasi.
            throw new IllegalStateException("SHA-256 tidak tersedia di runtime", e);
        }
    }
}
