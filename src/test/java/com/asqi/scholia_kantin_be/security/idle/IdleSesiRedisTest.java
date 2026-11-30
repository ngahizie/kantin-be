package com.asqi.scholia_kantin_be.security.idle;

import com.asqi.scholia_kantin_be.enums.SumberToken;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sesi idle berbasis Redis (auto-logout semua peran).
 *
 * <p>Request pertama boleh membuat kunci. Setelah itu, perbandingan cap waktu
 * menentukan logout. Redis yang mati harus fail-open agar kasir tetap berjalan.
 */
class IdleSesiRedisTest {

    private StringRedisTemplate redis;
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> ops = mock(ValueOperations.class);
    private IdleSesiRedis sesi;
    private Claims claims;

    @BeforeEach
    void siap() {
        redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenReturn(ops);
        sesi = new IdleSesiRedis(redis, 120L);
        claims = mock(Claims.class);
        when(claims.get("jti", String.class)).thenReturn("abc-123");
    }

    @Test
    @DisplayName("kunci memakai jti dan issuer, bukan token mentah")
    void kunciMemakaiJti() {
        String kunci = sesi.kunci(claims, "rahasia-token", SumberToken.ADMIN);

        assertThat(kunci).isEqualTo("idle:admin:abc-123");
        assertThat(kunci).doesNotContain("rahasia-token");
    }

    @Test
    @DisplayName("tanpa jti, kunci memakai hash SHA-256 token")
    void kunciTanpaJtiMemakaiHash() {
        when(claims.get("jti", String.class)).thenReturn(null);

        String kunci = sesi.kunci(claims, "rahasia-token", SumberToken.MOBILE);

        assertThat(kunci).startsWith("idle:mobile:");
        assertThat(kunci).hasSize("idle:mobile:".length() + 64);
        assertThat(kunci).doesNotContain("rahasia-token");
    }

    @Test
    @DisplayName("segarkan menyimpan cap waktu dan TTL maksimal sisa umur token")
    void segarkanMenyimpanCapWaktu() {
        when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis() + 600_000));

        sesi.segarkan(claims, "tok", SumberToken.ADMIN);

        var nilai = org.mockito.ArgumentCaptor.forClass(String.class);
        var ttl = org.mockito.ArgumentCaptor.forClass(Duration.class);
        verify(ops).set(eq("idle:admin:abc-123"), nilai.capture(), ttl.capture());
        assertThat(Long.parseLong(nilai.getValue())).isPositive();
        assertThat(ttl.getValue().toSeconds()).isBetween(599L, 600L);
    }

    @Test
    @DisplayName("kunci belum ada → sesi baru dan langsung dibuat")
    void kunciBelumAdaSesiBaru() {
        when(ops.get("idle:admin:abc-123")).thenReturn(null);

        assertThat(sesi.aktif(claims, "tok", SumberToken.ADMIN)).isTrue();
        verify(ops).set(eq("idle:admin:abc-123"), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("cap waktu lebih tua dari 120 detik → sesi tidak aktif")
    void capWaktuLamaTidakAktif() {
        when(ops.get("idle:admin:abc-123"))
                .thenReturn(String.valueOf(System.currentTimeMillis() - 121_000));

        assertThat(sesi.aktif(claims, "tok", SumberToken.ADMIN)).isFalse();
    }

    @Test
    @DisplayName("cap waktu baru → sesi aktif")
    void capWaktuBaruAktif() {
        when(ops.get("idle:admin:abc-123"))
                .thenReturn(String.valueOf(System.currentTimeMillis() - 5_000));

        assertThat(sesi.aktif(claims, "tok", SumberToken.ADMIN)).isTrue();
    }

    @Test
    @DisplayName("Redis mati → fail-open, sesi dianggap aktif")
    void redisMatiFailOpen() {
        when(ops.get(anyString())).thenThrow(new RuntimeException("down"));

        assertThat(sesi.aktif(claims, "tok", SumberToken.ADMIN)).isTrue();
        org.assertj.core.api.Assertions.assertThatCode(
                () -> sesi.segarkan(claims, "tok", SumberToken.ADMIN))
                .doesNotThrowAnyException();
    }
}
