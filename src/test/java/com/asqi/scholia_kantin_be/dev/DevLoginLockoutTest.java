package com.asqi.scholia_kantin_be.dev;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Kunci login dev berbasis Redis (shim login, bukan produksi).
 *
 * <p>Redis yang mati harus fail-open agar login dev tidak macet. Kunci memakai
 * hash username, bukan username mentah.
 */
class DevLoginLockoutTest {
    private StringRedisTemplate redis;
    private DevLoginLockout lockout;

    @BeforeEach
    void siap() {
        redis = mock(StringRedisTemplate.class);
        lockout = new DevLoginLockout(redis);
    }

    @Test
    @DisplayName("kunci masih berlaku → login ditolak")
    void kunciMasihBerlaku() {
        when(redis.hasKey(anyString())).thenReturn(true);

        assertThat(lockout.terkunci("10.1.2.3", "kasir10")).isTrue();
    }

    @Test
    @DisplayName("Redis mati → fail-open, login boleh dicoba")
    void redisMatiFailOpen() {
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("down"));

        assertThat(lockout.terkunci("10.1.2.3", "kasir10")).isFalse();
    }

    @Test
    @DisplayName("catat gagal memakai batas 5 dan kunci 30 detik")
    void catatGagalMemakaiBatas() {
        lockout.catatGagal("10.1.2.3", "kasir10");

        verify(redis).execute(any(DefaultRedisScript.class), anyList(),
                eq("60"), eq("5"), eq("30"));
    }

    @Test
    @DisplayName("username dinormalisasi seperti validator (trim + lowercase)")
    void usernameDinormalisasi() {
        String a = lockout.kunciKunci("10.1.2.3", "Budi");
        String b = lockout.kunciKunci("10.1.2.3", " budi ");
        String c = lockout.kunciKunci("10.1.2.3", "BUDI");

        assertThat(b).isEqualTo(a);
        assertThat(c).isEqualTo(a);
    }

    @Test
    @DisplayName("sisa detik dibaca dari TTL kunci")
    void sisaDetikDariTtl() {
        when(redis.getExpire(anyString())).thenReturn(7L);

        assertThat(lockout.sisaDetik("10.1.2.3", "kasir10")).isEqualTo(7L);
    }

    @Test
    @DisplayName("TTL tidak tersedia → fallback 30 detik")
    void sisaDetikFallback() {
        when(redis.getExpire(anyString())).thenReturn(-2L);

        assertThat(lockout.sisaDetik("10.1.2.3", "kasir10"))
                .isEqualTo(DevLoginLockout.KUNCI_DETIK);
    }

    @Test
    @DisplayName("login berhasil membersihkan hitungan dan kunci")
    void bersihkanMenghapusDuaKunci() {
        lockout.bersihkan("10.1.2.3", "kasir10");

        verify(redis).delete(anyList());
    }
}
