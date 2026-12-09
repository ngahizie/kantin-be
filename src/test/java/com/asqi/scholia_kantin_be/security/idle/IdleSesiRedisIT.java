package com.asqi.scholia_kantin_be.security.idle;

import com.asqi.scholia_kantin_be.enums.SumberToken;
import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Date;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Semantik skrip idle terhadap <b>Redis nyata</b> (tindak lanjut review PR #463).
 *
 * <p>Unit test memalsukan eksekusi skrip, jadi keputusan "aktif / tidak aktif"
 * dan perilaku "jangan sentuh saat kedaluwarsa" hanya bisa dibuktikan di sini.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
@DisplayName("Sesi idle — skrip Redis nyata")
class IdleSesiRedisIT {

    private static final String KUNCI = "idle:admin:uji-463";

    @Autowired
    private StringRedisTemplate redis;

    private IdleSesiRedis sesi;
    private Claims claims;

    @BeforeEach
    void siapkan() {
        hapusKunciUji();
        sesi = new IdleSesiRedis(redis, 1L);   // batas 1 detik supaya test cepat
        claims = mock(Claims.class);
        when(claims.get("jti", String.class)).thenReturn("uji-463");
        when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis() + 60_000));
        // Default: token baru (iat sekarang) — usia 0.
        when(claims.getIssuedAt()).thenReturn(new Date(System.currentTimeMillis()));
    }

    private void hapusKunciUji() {
        Set<String> kunci = redis.keys("idle:*uji-463*");
        if (kunci != null && !kunci.isEmpty()) {
            redis.delete(kunci);
        }
    }

    @Test
    @DisplayName("request pertama membuat kunci dengan TTL")
    void sesiBaruMembuatKunci() {
        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        assertThat(redis.opsForValue().get(KUNCI)).isNotNull();
        assertThat(redis.getExpire(KUNCI)).isPositive();
    }

    @Test
    @DisplayName("request berikutnya dalam jendela menyegarkan cap waktu")
    void menyegarkanCapWaktu() {
        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        String pertama = redis.opsForValue().get(KUNCI);

        // Tunggu sampai cap waktu pasti berubah (resolusi ms).
        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();
        String kedua = redis.opsForValue().get(KUNCI);

        assertThat(Long.parseLong(kedua)).isGreaterThan(Long.parseLong(pertama));
    }

    @Test
    @DisplayName("idle melewati batas → ditolak, dan cap waktu TIDAK disegarkan")
    void idleMelewatiBatasDitolakTanpaMenyegarkan() throws Exception {
        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        String sebelum = redis.opsForValue().get(KUNCI);

        Thread.sleep(1_200);

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
        // Inilah bug yang diperbaiki: request yang ditolak tidak boleh
        // memperpanjang sesi, kalau tidak request berikutnya lolos.
        assertThat(redis.opsForValue().get(KUNCI)).isEqualTo(sebelum);
        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
    }

    @Test
    @DisplayName("TTL kunci tidak melebihi sisa umur token")
    void ttlTidakMelebihiSisaToken() {
        when(claims.getExpiration()).thenReturn(new Date(System.currentTimeMillis() + 5_000));

        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);

        Duration ttl = Duration.ofSeconds(redis.getExpire(KUNCI));
        assertThat(ttl).isLessThanOrEqualTo(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("cek latar belakang tidak menyegarkan cap waktu")
    void cekLatarBelakangTidakMenyegarkan() throws Exception {
        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        String sebelum = redis.opsForValue().get(KUNCI);

        Thread.sleep(200);

        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();
        assertThat(redis.opsForValue().get(KUNCI)).isEqualTo(sebelum);
    }

    @Test
    @DisplayName("cek latar belakang tetap menolak sesi yang sudah idle")
    void cekLatarBelakangTetapMenolakSaatIdle() throws Exception {
        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        String sebelum = redis.opsForValue().get(KUNCI);

        Thread.sleep(1_200);

        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
        assertThat(redis.opsForValue().get(KUNCI)).isEqualTo(sebelum);
    }

    @Test
    @DisplayName("cek latar belakang pada sesi baru membuat kunci awal")
    void cekLatarBelakangMembuatKunciAwal() {
        assertThat(sesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();

        assertThat(redis.opsForValue().get(KUNCI)).isNotNull();
        assertThat(redis.getExpire(KUNCI)).isPositive();
    }

    @Test
    @DisplayName("#469: hapus() menghilangkan kunci idle token yang dicabut")
    void hapusMenghapusKunci() {
        sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        assertThat(redis.hasKey(KUNCI)).isTrue();

        sesi.hapus(claims, "tok", SumberToken.ADMIN);

        assertThat(redis.hasKey(KUNCI)).isFalse();
    }

    @Test
    @DisplayName("#506: kunci hilang + token lebih tua dari batas idle → DITOLAK, kunci tidak dibuat ulang")
    void kunciHilangTokenTuaDitolak() {
        // Meniru FLUSHALL / eviction / restart Redis tanpa AOF: jejak sesi hilang.
        hapusKunciUji();
        when(claims.getIssuedAt()).thenReturn(new Date(System.currentTimeMillis() - 5_000L));

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
        assertThat(redis.hasKey(KUNCI)).as("kunci tidak boleh dibuat ulang").isFalse();
        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isFalse();
    }

    @Test
    @DisplayName("#506: kunci hilang + token masih muda → diterima dan kunci dibuat")
    void kunciHilangTokenMudaDiterima() {
        hapusKunciUji();
        when(claims.getIssuedAt()).thenReturn(new Date(System.currentTimeMillis()));

        assertThat(sesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).isTrue();
        assertThat(redis.hasKey(KUNCI)).isTrue();
    }
}
