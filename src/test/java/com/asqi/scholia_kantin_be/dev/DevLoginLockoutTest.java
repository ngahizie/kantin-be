package com.asqi.scholia_kantin_be.dev;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Kunci login dev (shim login, bukan produksi).
 *
 * <p>Redis adalah sumber bersama, tetapi kegagalan Redis tidak lagi
 * gagal-terbuka: setiap kegagalan dicatat juga di memori proses sehingga
 * lockout tetap berlaku per instance (issue #479). Kunci memakai hash username,
 * bukan username mentah.
 */
class DevLoginLockoutTest {
    private static final String IP = "10.1.2.3";
    private static final String USER = "kasir10";

    private StringRedisTemplate redis;
    private JamGeser jam;
    private DevLoginLockout lockout;

    @BeforeEach
    void siap() {
        redis = mock(StringRedisTemplate.class);
        jam = new JamGeser();
        lockout = new DevLoginLockout(redis, jam);
    }

    @Test
    @DisplayName("kunci masih berlaku → login ditolak")
    void kunciMasihBerlaku() {
        when(redis.hasKey(anyString())).thenReturn(true);

        assertThat(lockout.terkunci(IP, USER)).isTrue();
    }

    @Test
    @DisplayName("Redis mati tanpa kegagalan tercatat → belum terkunci")
    void redisMatiTanpaCatatanBelumTerkunci() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        assertThat(lockout.terkunci(IP, USER)).isFalse();
    }

    @Test
    @DisplayName("catat gagal memakai batas 5 dan kunci 30 detik")
    void catatGagalMemakaiBatas() {
        lockout.catatGagal(IP, USER);

        verify(redis).execute(any(DefaultRedisScript.class), anyList(),
                eq("60"), eq("5"), eq("30"));
    }

    @Test
    @DisplayName("username dinormalisasi seperti validator (trim + lowercase)")
    void usernameDinormalisasi() {
        String a = lockout.kunciKunci(IP, "Budi");
        String b = lockout.kunciKunci(IP, " budi ");
        String c = lockout.kunciKunci(IP, "BUDI");

        assertThat(b).isEqualTo(a);
        assertThat(c).isEqualTo(a);
    }

    @Test
    @DisplayName("sisa detik dibaca dari TTL kunci")
    void sisaDetikDariTtl() {
        when(redis.getExpire(anyString())).thenReturn(7L);

        assertThat(lockout.sisaDetik(IP, USER)).isEqualTo(7L);
    }

    @Test
    @DisplayName("TTL tidak tersedia → fallback 30 detik")
    void sisaDetikFallback() {
        when(redis.getExpire(anyString())).thenReturn(-2L);

        assertThat(lockout.sisaDetik(IP, USER)).isEqualTo(DevLoginLockout.KUNCI_DETIK);
    }

    @Test
    @DisplayName("login berhasil membersihkan hitungan dan kunci")
    void bersihkanMenghapusDuaKunci() {
        lockout.bersihkan(IP, USER);

        verify(redis).delete(anyList());
    }

    @Test
    @DisplayName("Redis mati → kegagalan kelima tetap memasang kunci (cadangan memori)")
    void redisMatiTetapMengunci() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("down"));
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, USER);
        }

        assertThat(lockout.terkunci(IP, USER)).isTrue();
        assertThat(lockout.sisaDetik(IP, USER))
                .isBetween(1L, (long) DevLoginLockout.KUNCI_DETIK);
    }

    @Test
    @DisplayName("Redis mati → empat kegagalan belum mengunci")
    void redisMatiEmpatGagalBelumTerkunci() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("down"));
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL - 1; i++) {
            lockout.catatGagal(IP, USER);
        }

        assertThat(lockout.terkunci(IP, USER)).isFalse();
    }

    @Test
    @DisplayName("kunci cadangan tetap berlaku setelah Redis hidup kembali tanpa kunci itu")
    void kunciCadanganBertahanSaatRedisPulih() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("down"));
        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, USER);
        }

        // Redis pulih, tetapi tidak memuat kunci (mis. restart tanpa persist).
        when(redis.hasKey(anyString())).thenReturn(false);

        assertThat(lockout.terkunci(IP, USER)).isTrue();
    }

    @Test
    @DisplayName("kunci dari instance lain dicerminkan ke memori, lalu bertahan saat Redis mati")
    void kunciInstanceLainDicerminkan() {
        when(redis.hasKey(anyString())).thenReturn(true);
        assertThat(lockout.terkunci(IP, USER)).isTrue();

        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        assertThat(lockout.terkunci(IP, USER)).isTrue();
    }

    @Test
    @DisplayName("bersihkan menghapus kunci cadangan walau Redis mati")
    void bersihkanMenghapusKunciCadangan() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("down"));
        when(redis.delete(anyList())).thenThrow(new RuntimeException("down"));
        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, USER);
        }

        lockout.bersihkan(IP, USER);

        assertThat(lockout.terkunci(IP, USER)).isFalse();
    }

    @Test
    @DisplayName("kegagalan tersebar lebih dari 60 detik tidak mengunci")
    void jendelaKedaluwarsaTidakMengunci() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL - 1; i++) {
            lockout.catatGagal(IP, USER);
        }
        jam.maju(61);
        lockout.catatGagal(IP, USER);

        assertThat(lockout.terkunci(IP, USER)).isFalse();
    }

    @Test
    @DisplayName("kunci cadangan kedaluwarsa setelah 30 detik")
    void kunciCadanganKedaluwarsa() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));
        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, USER);
        }
        assertThat(lockout.terkunci(IP, USER)).isTrue();

        jam.maju(DevLoginLockout.KUNCI_DETIK + 1);

        assertThat(lockout.terkunci(IP, USER)).isFalse();
    }

    @Test
    @DisplayName("kunci per IP + username: IP lain punya hitungan sendiri")
    void kunciPerIpDanUsername() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));
        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, USER);
        }

        assertThat(lockout.terkunci(IP, USER)).isTrue();
        assertThat(lockout.terkunci("10.9.9.9", USER)).isFalse();
        assertThat(lockout.terkunci(IP, "kasir11")).isFalse();
    }

    /** Clock yang bisa digeser untuk menguji jendela 60 detik dan kunci 30 detik. */
    private static final class JamGeser extends Clock {
        private Instant sekarang = Instant.parse("2026-12-02T00:00:00Z");

        private void maju(long detik) {
            sekarang = sekarang.plusSeconds(detik);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return sekarang;
        }
    }
}
