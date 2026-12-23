package com.asqi.scholia_kantin_be.config.security;

import com.asqi.scholia_kantin_be.config.aktivasi.AktivasiModulFilter;
import com.asqi.scholia_kantin_be.config.internal.InternalSignatureFilter;
import com.asqi.scholia_kantin_be.config.ratelimit.RateLimitFilter;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtAuthTokenFilter;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtAuthenticationEntryPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Uji konfigurasi CORS untuk header kuota rate limit (issue #508).
 *
 * <p>Server boleh mengirim {@code X-RateLimit-Remaining}, tetapi browser hanya
 * meneruskannya ke JavaScript bila header itu ada di
 * {@code Access-Control-Expose-Headers}. Tanpa uji ini, perubahan pada
 * {@code setExposedHeaders} bisa menghapus kemampuan FE membaca kuota tanpa
 * ada tes yang gagal.
 */
@DisplayName("#508 — header kuota rate limit diekspos lewat CORS")
class WebSecurityConfigCorsTest {

    private static final String ASAL_FE = "http://localhost:5173";

    private CorsConfiguration konfigurasiUntuk(String path) {
        WebSecurityConfig config = new WebSecurityConfig(
                mock(JwtAuthTokenFilter.class),
                mock(JwtAuthenticationEntryPoint.class),
                mock(RateLimitFilter.class),
                mock(InternalSignatureFilter.class),
                mock(AktivasiModulFilter.class));

        CorsConfigurationSource sumber = config.corsConfigurationSource(List.of(ASAL_FE));
        CorsConfiguration hasil = ((UrlBasedCorsConfigurationSource) sumber)
                .getCorsConfiguration(new MockHttpServletRequest("GET", path));

        assertThat(hasil).as("konfigurasi CORS harus ada untuk %s", path).isNotNull();
        return hasil;
    }

    @Test
    @DisplayName("X-RateLimit-Limit & X-RateLimit-Remaining terbaca FE")
    void headerKuotaDiekspos() {
        CorsConfiguration cors = konfigurasiUntuk("/api/kasir/tap");

        assertThat(cors.getExposedHeaders())
                .contains("X-RateLimit-Limit", "X-RateLimit-Remaining", "Retry-After", "X-Request-Id",
                        "Content-Disposition");
    }

    @Test
    @DisplayName("#578 — header Allow (405) & Accept (415) terbaca FE")
    void headerMetodeDanMediaTypeDiekspos() {
        CorsConfiguration cors = konfigurasiUntuk("/api/storage/upload");

        assertThat(cors.getExposedHeaders()).contains("Allow", "Accept");
    }

    @Test
    @DisplayName("origin tetap daftar eksplisit, bukan wildcard")
    void originEksplisit() {
        CorsConfiguration cors = konfigurasiUntuk("/api/kasir/tap");

        assertThat(cors.getAllowedOrigins()).containsExactly(ASAL_FE);
        assertThat(cors.getAllowedOrigins()).doesNotContain("*");
    }
}
