package com.asqi.scholia_kantin_be.dev;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Kunci login sementara untuk shim dev setelah beberapa kali password salah.
 *
 * <p>Kunci ini sengaja disimpan di Redis, bukan di komponen React: refresh
 * halaman tidak boleh mengulang waktu tunggu. Kunci memakai alamat IP klien dan
 * hash username, sehingga penyerang tidak bisa mengunci akun orang lain dari
 * IP-nya sendiri.
 *
 * <p>Redis yang mati bersifat fail-open, mengikuti keputusan pilot yang sama
 * dengan blacklist token dan rate limit: kesalahan infrastruktur tidak boleh
 * menghalangi login dev.
 */
@Component
@Slf4j
public class DevLoginLockout {
    /** Jumlah kegagalan sebelum kunci dipasang. */
    public static final int BATAS_GAGAL = 5;
    /** Lama kunci dipasang (detik). */
    public static final int KUNCI_DETIK = 30;
    /** Jendela penghitungan kegagalan (detik). */
    private static final int JENDELA_DETIK = 60;
    private static final String PREFIX = "devlogin:";

    /** INCR + EXPIRE + pasang kunci secara atomik di sisi Redis. */
    private static final DefaultRedisScript<Long> LUA = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then
              redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
            end
            if n >= tonumber(ARGV[2]) then
              redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[3]))
              redis.call('DEL', KEYS[1])
            end
            return n
            """, Long.class);

    private final StringRedisTemplate redis;

    public DevLoginLockout(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Cek apakah klien sedang dikunci.
     *
     * @return {@code true} bila kunci masih berlaku; {@code false} bila Redis
     *         tidak bisa dihubungi (fail-open).
     */
    public boolean terkunci(String ip, String username) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(kunciKunci(ip, username)));
        } catch (RuntimeException e) {
            log.warn("Cek kunci login dev gagal (fail-open): {}", e.getMessage());
            return false;
        }
    }

    /** Catat satu kegagalan; pada kegagalan kelima, pasang kunci 30 detik. */
    public void catatGagal(String ip, String username) {
        try {
            redis.execute(LUA,
                    List.of(kunciGagal(ip, username), kunciKunci(ip, username)),
                    String.valueOf(JENDELA_DETIK),
                    String.valueOf(BATAS_GAGAL),
                    String.valueOf(KUNCI_DETIK));
        } catch (RuntimeException e) {
            log.warn("Catat gagal login dev gagal (fail-open): {}", e.getMessage());
        }
    }

    /**
     * Sisa waktu kunci dalam detik untuk header {@code Retry-After}.
     *
     * @return sisa TTL kunci, dibatasi {@link #KUNCI_DETIK}; fallback
     *         {@link #KUNCI_DETIK} bila Redis tidak bisa dibaca.
     */
    public long sisaDetik(String ip, String username) {
        try {
            Long sisa = redis.getExpire(kunciKunci(ip, username));
            if (sisa == null || sisa < 1) {
                return KUNCI_DETIK;
            }
            return Math.min(sisa, KUNCI_DETIK);
        } catch (RuntimeException e) {
            log.warn("Baca sisa kunci login dev gagal (fail-open): {}", e.getMessage());
            return KUNCI_DETIK;
        }
    }

    /** Hapus hitungan dan kunci setelah login berhasil. */
    public void bersihkan(String ip, String username) {
        try {
            redis.delete(List.of(kunciGagal(ip, username), kunciKunci(ip, username)));
        } catch (RuntimeException e) {
            log.warn("Bersihkan kunci login dev gagal (fail-open): {}", e.getMessage());
        }
    }

    private String kunciGagal(String ip, String username) {
        return PREFIX + "gagal:" + ip + ":" + hash(username);
    }

    String kunciKunci(String ip, String username) {
        return PREFIX + "kunci:" + ip + ":" + hash(username);
    }

    private static String hash(String username) {
        // Samakan dengan DevLoginValidator: lower(username) = lower(?) setelah trim.
        String normal = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        try {
            byte[] dia = MessageDigest.getInstance("SHA-256")
                    .digest(normal.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(dia);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 tidak tersedia di runtime", e);
        }
    }
}
