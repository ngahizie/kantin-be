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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Auto-logout idle pada filter JWT (semua peran).
 *
 * <p>Bila kunci idle Redis sudah habis, request ditolak 401 walaupun token JWT
 * sendiri masih berlaku. Filter tidak boleh meneruskan request ke controller.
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
    @DisplayName("kunci idle habis → 401 dan request tidak diteruskan")
    void idleHabisDitolak() throws Exception {
        when(idleSesi.aktif(claims, "tok", SumberToken.ADMIN)).thenReturn(false);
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
    @DisplayName("kunci idle aktif → TTL disegarkan dan request diteruskan")
    void idleAktifDisegarkan() throws Exception {
        when(idleSesi.aktif(claims, "tok", SumberToken.ADMIN)).thenReturn(true);

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request(), response, chain);

        verify(idleSesi).segarkan(claims, "tok", SumberToken.ADMIN);
        verify(chain).doFilter(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        assertThat(response.getStatus()).isEqualTo(200);
    }
}
