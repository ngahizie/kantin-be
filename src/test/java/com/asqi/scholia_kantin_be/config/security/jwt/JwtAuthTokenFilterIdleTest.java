package com.asqi.scholia_kantin_be.config.security.jwt;

import com.asqi.scholia_kantin_be.config.security.KantinJwtDecoder;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.KlaimResolver;
import com.asqi.scholia_kantin_be.security.blacklist.TokenBlacklistPort;
import com.asqi.scholia_kantin_be.security.idle.IdleSesiRedis;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Auto-logout idle pada filter JWT (semua peran) — termasuk tindak lanjut
 * review PR #463: filter hanya memanggil <b>satu</b> metode idle
 * ({@code periksaDanSegarkan}) dan baru setelah identitas tervalidasi.
 */
class JwtAuthTokenFilterIdleTest {
    private KantinJwtDecoder decoder;
    private KlaimResolver resolver;
    private TokenBlacklistPort blacklist;
    private IdleSesiRedis idleSesi;
    private JwtAuthTokenFilter filter;
    private Claims claims;

    @BeforeEach
    void siap() {
        decoder = mock(KantinJwtDecoder.class);
        resolver = mock(KlaimResolver.class);
        blacklist = mock(TokenBlacklistPort.class);
        idleSesi = mock(IdleSesiRedis.class);
        claims = mock(Claims.class);
        JwtConfigValues config = new JwtConfigValues();
        config.setCookieName("skoolia-cookies");
        filter = new JwtAuthTokenFilter(decoder, resolver, config, blacklist, idleSesi);

        when(decoder.verifikasi(eq("tok"), eq(SumberToken.ADMIN))).thenReturn(claims);
        when(resolver.bangun(claims, SumberToken.ADMIN)).thenReturn(
                IdentitasKantin.builder().userId("42").peran(AktorKantin.PETUGAS_KANTIN).build());
        when(blacklist.tercabut("tok")).thenReturn(false);
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.addHeader("Authorization", "Bearer tok");
        return request;
    }

    @Test
    @DisplayName("idle melewati batas → 401 dan request tidak diteruskan")
    void idleHabisDitolak() throws Exception {
        when(idleSesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).thenReturn(false);
        when(idleSesi.detik()).thenReturn(120L);

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(), response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
                .contains("tidak ada aktivitas")
                .contains("120 detik");
        verifyNoInteractions(chain);
    }

    @Test
    @DisplayName("sesi aktif → satu panggilan idle (cek+segarkan) dan request diteruskan")
    void idleAktifSatuPanggilan() throws Exception {
        when(idleSesi.periksaDanSegarkan(claims, "tok", SumberToken.ADMIN)).thenReturn(true);

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(), response, chain);

        // Satu round-trip: tidak ada panggilan segarkan terpisah.
        verify(idleSesi).periksaDanSegarkan(claims, "tok", SumberToken.ADMIN);
        verify(chain).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("token tanpa identitas ditolak sebelum menyentuh sesi idle")
    void tanpaIdentitasTidakMenyentuhIdle() throws Exception {
        when(resolver.bangun(claims, SumberToken.ADMIN)).thenReturn(
                IdentitasKantin.builder().userId(" ").peran(AktorKantin.PETUGAS_KANTIN).build());

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(), response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(idleSesi, never()).periksaDanSegarkan(any(), any(), any());
        verifyNoInteractions(chain);
    }

    @Test
    @DisplayName("header X-Background-Poll: true → cek tanpa menyegarkan")
    void latarBelakangMemakaiCekTanpaSegarkan() throws Exception {
        when(idleSesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).thenReturn(true);

        MockHttpServletRequest request = request();
        request.addHeader(JwtAuthTokenFilter.HEADER_BACKGROUND_POLL, "true");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(idleSesi).periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN);
        verify(idleSesi, never()).periksaDanSegarkan(any(), any(), any());
        verify(chain).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("header latar belakang + sesi idle → 401")
    void latarBelakangIdleDitolak() throws Exception {
        when(idleSesi.periksaTanpaSegarkan(claims, "tok", SumberToken.ADMIN)).thenReturn(false);
        when(idleSesi.detik()).thenReturn(900L);

        MockHttpServletRequest request = request();
        request.addHeader(JwtAuthTokenFilter.HEADER_BACKGROUND_POLL, "true");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("tidak ada aktivitas");
        verifyNoInteractions(chain);
    }

    @Test
    @DisplayName("hanya nilai true yang dianggap penanda latar belakang")
    void penandaLatarBelakangHanyaTrue() {
        assertThat(JwtAuthTokenFilter.permintaanLatarBelakang(berheader("TRUE"))).isTrue();
        assertThat(JwtAuthTokenFilter.permintaanLatarBelakang(berheader(" true "))).isTrue();
        assertThat(JwtAuthTokenFilter.permintaanLatarBelakang(berheader("false"))).isFalse();
        assertThat(JwtAuthTokenFilter.permintaanLatarBelakang(berheader("1"))).isFalse();
        assertThat(JwtAuthTokenFilter.permintaanLatarBelakang(new MockHttpServletRequest())).isFalse();
    }

    private MockHttpServletRequest berheader(String nilai) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        request.addHeader(JwtAuthTokenFilter.HEADER_BACKGROUND_POLL, nilai);
        return request;
    }
}
