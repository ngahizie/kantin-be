package com.asqi.scholia_kantin_be.security.idle;

import com.asqi.scholia_kantin_be.enums.SumberToken;
import io.jsonwebtoken.Claims;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Date;
import java.util.HexFormat;

/**
 * Sesi idle per token, dipakai untuk auto-logout semua peran.
 *
 * <p>Nilai kunci Redis adalah cap waktu aktivitas terakhir (epoch ms), bukan
 * sekadar penanda TTL. Request pertama membuat kunci; request berikutnya
 * membandingkan selisih waktu. Bila selisih melewati batas, filter menolak
 * request dengan 401. TTL kunci dibatasi sampai token JWT berakhir supaya Redis
 * tidak menyimpan sesi yang sudah tidak berguna.
 *
 * <p>Redis yang mati bersifat <b>fail-open</b>, sama seperti blacklist token:
 * operasi kasir tidak boleh macet karena infrastruktur observasi sesi.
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

    private final StringRedisTemplate redis;
    private final Duration batasIdle;

    public IdleSesiRedis(StringRedisTemplate redis,
                         @Value("${kantin.auth.idle-timeout-seconds:120}") long detik) {
        this.redis = redis;
        this.batasIdle = Duration.ofSeconds(Math.max(1, detik));
    }

    /** Batas idle yang diset (detik), dipakai endpoint {@code /api/auth/me}. */
    public long detik() {
        return batasIdle.getSeconds();
    }

    /**
     * Cek apakah sesi masih aktif.
     *
     * <p>Kunci yang belum ada dianggap sesi baru dan langsung dibuat. Kunci yang
     * sudah ada tetapi cap waktunya lebih tua dari batas idle dianggap kedaluwarsa.
     *
     * @return {@code false} bila idle terlalu lama; {@code true} untuk sesi baru
     *         dan bila Redis tidak bisa dihubungi (fail-open).
     */
    public boolean aktif(Claims claims, String token, SumberToken sumber) {
        try {
            String kunci = kunci(claims, token, sumber);
            String nilai = redis.opsForValue().get(kunci);
            if (nilai == null) {
                segarkan(claims, token, sumber);
                return true;
            }
            long terakhir;
            try {
                terakhir = Long.parseLong(nilai);
            } catch (NumberFormatException e) {
                segarkan(claims, token, sumber);
                return true;
            }
            return System.currentTimeMillis() - terakhir <= batasIdle.toMillis();
        } catch (RuntimeException e) {
            log.warn("Cek sesi idle gagal (fail-open): {}", e.getMessage());
            return true;
        }
    }

    /** Catat aktivitas terakhir dan segarkan TTL penyimpanan. */
    public void segarkan(Claims claims, String token, SumberToken sumber) {
        try {
            redis.opsForValue().set(kunci(claims, token, sumber),
                    String.valueOf(System.currentTimeMillis()), ttlPenyimpanan(claims));
        } catch (RuntimeException e) {
            log.warn("Segarkan sesi idle gagal (fail-open): {}", e.getMessage());
        }
    }

    /** Bentuk kunci Redis dari {@code jti} atau hash token. */
    String kunci(Claims claims, String token, SumberToken sumber) {
        String jti = claims == null ? null : claims.get("jti", String.class);
        String id = (jti == null || jti.isBlank()) ? hash(token) : jti;
        return PREFIX + sumber.name().toLowerCase() + ":" + id;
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
            throw new IllegalStateException("SHA-256 tidak tersedia di runtime", e);
        }
    }
}
