package com.asqi.scholia_kantin_be.dev;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Kunci login sementara untuk shim dev setelah beberapa kali password salah.
 *
 * <p>Hitungan dan kunci disimpan di Redis agar berlaku lintas instance dan tidak
 * terulang saat halaman di-refresh. Kunci memakai alamat IP klien dan hash
 * username, sehingga penyerang tidak bisa mengunci akun orang lain dari IP-nya
 * sendiri.
 *
 * <p>Setiap kegagalan juga dicatat di memori proses ini. Cadangan itu dipakai
 * ketika Redis tidak bisa dihubungi, sehingga lockout tetap berjalan per
 * instance alih-alih gagal-terbuka (issue #479). Kunci yang dipasang instance
 * lain ikut dicerminkan ke memori, supaya kunci yang sedang aktif tidak hilang
 * bila Redis mati di tengah masa kuncinya.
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
    /** Batas entri cadangan memori; entri kedaluwarsa dibersihkan lebih dulu. */
    static final int MAKS_ENTRI_LOKAL = 10_000;
    /** Interval pencatatan untuk membersihkan entri kedaluwarsa. */
    private static final int INTERVAL_RAPIKAN = 256;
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
    private final Clock jam;
    private final Map<KunciLokal, Catatan> lokal = new ConcurrentHashMap<>();
    private final AtomicInteger jumlahCatat = new AtomicInteger();

    @Autowired
    public DevLoginLockout(StringRedisTemplate redis) {
        this(redis, Clock.systemUTC());
    }

    DevLoginLockout(StringRedisTemplate redis, Clock jam) {
        this.redis = redis;
        this.jam = jam;
    }

    /**
     * Cek apakah klien sedang dikunci.
     *
     * @return {@code true} bila kunci masih berlaku di Redis atau di cadangan
     *         memori; {@code false} bila tidak terkunci.
     */
    public boolean terkunci(String ip, String username) {
        KunciLokal kunciLokal = kunciLokal(ip, username);
        if (terkunciLokal(kunciLokal)) {
            return true;
        }
        try {
            if (Boolean.TRUE.equals(redis.hasKey(kunciKunci(ip, username)))) {
                pasangKunciLokal(kunciLokal, KUNCI_DETIK);
                return true;
            }
            return false;
        } catch (RuntimeException e) {
            log.warn("Cek kunci login dev gagal, memakai cadangan memori: {}", e.getMessage());
            return false;
        }
    }

    /** Catat satu kegagalan; pada kegagalan kelima, pasang kunci 30 detik. */
    public void catatGagal(String ip, String username) {
        catatGagalLokal(kunciLokal(ip, username));
        try {
            redis.execute(LUA,
                    List.of(kunciGagal(ip, username), kunciKunci(ip, username)),
                    String.valueOf(JENDELA_DETIK),
                    String.valueOf(BATAS_GAGAL),
                    String.valueOf(KUNCI_DETIK));
        } catch (RuntimeException e) {
            log.warn("Catat gagal login dev gagal, memakai cadangan memori: {}", e.getMessage());
        }
    }

    /**
     * Sisa waktu kunci dalam detik untuk header {@code Retry-After}.
     *
     * @return sisa waktu kunci terpanjang antara Redis dan cadangan memori,
     *         dibatasi {@link #KUNCI_DETIK}; fallback {@link #KUNCI_DETIK} bila
     *         tidak ada catatan sama sekali.
     */
    public long sisaDetik(String ip, String username) {
        long sisaLokal = sisaLokal(kunciLokal(ip, username));
        try {
            Long sisa = redis.getExpire(kunciKunci(ip, username));
            if (sisa == null || sisa < 1) {
                return sisaLokal > 0 ? sisaLokal : KUNCI_DETIK;
            }
            return Math.min(KUNCI_DETIK, Math.max(sisaLokal, sisa));
        } catch (RuntimeException e) {
            log.warn("Baca sisa kunci login dev gagal, memakai cadangan memori: {}", e.getMessage());
            return sisaLokal > 0 ? sisaLokal : KUNCI_DETIK;
        }
    }

    /** Hapus hitungan dan kunci setelah login berhasil. */
    public void bersihkan(String ip, String username) {
        lokal.remove(kunciLokal(ip, username));
        try {
            redis.delete(List.of(kunciGagal(ip, username), kunciKunci(ip, username)));
        } catch (RuntimeException e) {
            log.warn("Bersihkan kunci login dev gagal: {}", e.getMessage());
        }
    }

    private boolean terkunciLokal(KunciLokal kunci) {
        Catatan catatan = lokal.get(kunci);
        if (catatan == null) {
            return false;
        }
        synchronized (catatan) {
            return catatan.kunciSampai > jam.millis();
        }
    }

    private void catatGagalLokal(KunciLokal kunci) {
        long sekarang = jam.millis();
        Catatan catatan = lokal.computeIfAbsent(kunci, k -> new Catatan());
        synchronized (catatan) {
            if (catatan.kunciSampai > sekarang) {
                // Sudah terkunci: request semestinya ditolak sebelum sampai ke sini.
                return;
            }
            if (catatan.jendelaSampai <= sekarang) {
                catatan.gagal = 0;
                catatan.jendelaSampai = sekarang + JENDELA_DETIK * 1000L;
            }
            catatan.gagal++;
            if (catatan.gagal >= BATAS_GAGAL) {
                catatan.gagal = 0;
                catatan.jendelaSampai = 0;
                catatan.kunciSampai = sekarang + KUNCI_DETIK * 1000L;
            }
        }
        if (jumlahCatat.incrementAndGet() % INTERVAL_RAPIKAN == 0
                || lokal.size() >= MAKS_ENTRI_LOKAL) {
            rapikanLokal(sekarang);
        }
    }

    private void pasangKunciLokal(KunciLokal kunci, int detik) {
        Catatan catatan = lokal.computeIfAbsent(kunci, k -> new Catatan());
        synchronized (catatan) {
            catatan.gagal = 0;
            catatan.jendelaSampai = 0;
            catatan.kunciSampai = jam.millis() + detik * 1000L;
        }
    }

    private long sisaLokal(KunciLokal kunci) {
        Catatan catatan = lokal.get(kunci);
        if (catatan == null) {
            return 0;
        }
        synchronized (catatan) {
            long sisa = catatan.kunciSampai - jam.millis();
            return sisa <= 0 ? 0 : (sisa + 999) / 1000;
        }
    }

    /** Buang entri yang jendela maupun kuncinya sudah lewat agar memori terbatas. */
    private void rapikanLokal(long sekarang) {
        lokal.entrySet().removeIf(e -> e.getValue().kedaluwarsa(sekarang));
        if (lokal.size() >= MAKS_ENTRI_LOKAL) {
            log.warn("Cadangan memori lockout login dev penuh ({} entri); "
                    + "entri aktif dibiarkan sampai kedaluwarsa sendiri", lokal.size());
        }
    }

    private String kunciGagal(String ip, String username) {
        return PREFIX + "gagal:" + ip + ":" + hash(username);
    }

    String kunciKunci(String ip, String username) {
        return PREFIX + "kunci:" + ip + ":" + hash(username);
    }

    private KunciLokal kunciLokal(String ip, String username) {
        return new KunciLokal(ip, hash(username));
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

    /** Kunci cadangan memori: IP klien + hash username (tanpa batas pemisah). */
    private record KunciLokal(String ip, String hash) {
    }

    /** Catatan kegagalan per kombinasi IP + username di memori proses. */
    private static final class Catatan {
        private int gagal;
        private long jendelaSampai;
        private long kunciSampai;

        private boolean kedaluwarsa(long sekarang) {
            return kunciSampai <= sekarang && jendelaSampai <= sekarang;
        }
    }
}
