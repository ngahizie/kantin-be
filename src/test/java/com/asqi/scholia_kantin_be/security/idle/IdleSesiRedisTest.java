package com.asqi.scholia_kantin_be.security.idle;

import com.asqi.scholia_kantin_be.component.metrics.MetrikSesiIdle;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sesi idle berbasis Redis (auto-logout semua peran).
 *
 * <p>Unit test ini memalsukan eksekusi skrip: yang diuji adalah kontrak di sisi
 * Java — bentuk kunci, TTL yang dikirim, satu round-trip, fail-open, dan metrik.
 * Semantik skripnya sendiri (bandingkan cap waktu, jangan sentuh saat kedaluwarsa)
 * diuji terhadap Redis nyata di {@code IdleSesiRedisIT}.
 */
class IdleSesiRedisTest {

    private StringRedisTemplate redis;
    private MetrikSesiIdle metrik;
    private IdleSesiRedis sesi;
    private Claims claims;

    @BeforeEach
    void siap() {
        redis = mock(StringRedisTemplate.class);
        metrik = mock(MetrikSesiIdle.class);
        sesi = new IdleSesiRedis(redis, 120L, metrik);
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
    @DisplayName("batas idle dibaca dari konfigurasi")
    void detikDariKonfigurasi() {
        assertThat(sesi.detik()).isEqualTo(120L);
    }

    @Test
    @DisplayName("satu round-trip: skrip dipanggil sekali dengan batas & TTL")
    void satuRoundTrip() {
        when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis() + 600_000));
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(1L);

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<String>> kunci =
                org.mockito.ArgumentCaptor.forClass(List.class);
        var sekarang = org.mockito.ArgumentCaptor.forClass(String.class);
        var batas = org.mockito.ArgumentCaptor.forClass(String.class);
        var ttl = org.mockito.ArgumentCaptor.forClass(String.class);
        var usia = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis, times(1)).execute(any(), kunci.capture(), sekarang.capture(),
                batas.capture(), ttl.capture(), usia.capture());

        assertThat(kunci.getValue()).containsExactly("idle:admin:abc-123");
        assertThat(Long.parseLong(batas.getValue())).isEqualTo(120_000L);
        assertThat(Long.parseLong(ttl.getValue())).isBetween(599_000L, 600_000L);
        // ARGV[4] = usia token sejak iat (issue #506).
        assertThat(Long.parseLong(usia.getValue())).isNotNegative();
        verify(metrik, never()).ditolak();
        verify(metrik, never()).failOpen();
    }

    @Test
    @DisplayName("skrip menjawab 0 (idle) → ditolak dan metrik ditolak naik")
    void idleDitolak() {
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(0L);

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
        verify(metrik).ditolak();
    }

    @Test
    @DisplayName("Redis mati → fail-open, sesi dianggap aktif, metrik fail-open naik")
    void redisMatiFailOpen() {
        when(redis.execute(any(), anyList(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("down"));

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();
        verify(metrik).failOpen();
    }

    @Test
    @DisplayName("tanpa exp, TTL memakai cadangan 24 jam")
    void tanpaExpTtlCadangan() {
        when(claims.getExpiration()).thenReturn(null);
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(1L);

        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);

        var ttl = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).execute(any(), anyList(), anyString(), anyString(), ttl.capture(), anyString());
        assertThat(Long.parseLong(ttl.getValue())).isEqualTo(24L * 60 * 60 * 1000);
    }

    @Test
    @DisplayName("cek latar belakang: satu round-trip, tidak menaikkan metrik")
    void cekLatarBelakangSatuRoundTrip() {
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(1L);

        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        verify(redis, times(1)).execute(any(), anyList(), any(), any(), any(), any());
        verify(metrik, never()).ditolak();
        verify(metrik, never()).failOpen();
    }

    @Test
    @DisplayName("cek latar belakang saat idle → ditolak dan metrik ditolak naik")
    void cekLatarBelakangIdleDitolak() {
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(0L);

        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
        verify(metrik).ditolak();
    }

    @Test
    @DisplayName("cek latar belakang saat Redis mati → fail-open")
    void cekLatarBelakangRedisMatiFailOpen() {
        when(redis.execute(any(), anyList(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("down"));

        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();
        verify(metrik).failOpen();
    }

    @Test
    @DisplayName("#506: usia token (sejak iat) dikirim ke skrip, bukan hanya batas & TTL")
    void usiaTokenDikirim() {
        long iat = System.currentTimeMillis() - 45_000L;
        when(claims.getIssuedAt()).thenReturn(new Date(iat));
        when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis() + 600_000));
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(1L);

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        var usia = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).execute(any(), anyList(), any(), any(), any(), usia.capture());
        assertThat(Long.parseLong(usia.getValue())).isBetween(45_000L, 60_000L);
    }

    @Test
    @DisplayName("#506: token tanpa iat → usia 0 (tidak menolak token sah karena klaim opsional hilang)")
    void tanpaIatUsiaNol() {
        when(claims.getIssuedAt()).thenReturn(null);
        when(redis.execute(any(), anyList(), any(), any(), any(), any())).thenReturn(1L);

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        var usia = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).execute(any(), anyList(), any(), any(), any(), usia.capture());
        assertThat(usia.getValue()).isEqualTo("0");
    }
}
