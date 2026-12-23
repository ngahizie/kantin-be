package com.asqi.scholia_kantin_be.config.security;

import com.asqi.scholia_kantin_be.config.aktivasi.AktivasiModulFilter;
import com.asqi.scholia_kantin_be.config.aktivasi.AktivasiModulProperties;
import com.asqi.scholia_kantin_be.config.internal.InternalApiProperties;
import com.asqi.scholia_kantin_be.config.internal.InternalSignatureFilter;
import com.asqi.scholia_kantin_be.config.ratelimit.RateLimitFilter;
import com.asqi.scholia_kantin_be.config.ratelimit.RateLimitProperties;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtAuthTokenFilter;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtAuthenticationEntryPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Konfigurasi keamanan kantin-be.
 *
 * <p><b>Berbeda dari admin-be:</b>
 * <ul>
 *   <li><b>Tanpa CSRF.</b> admin-be mengaktifkan CSRF cookie karena login
 *       berbasis cookie + browser. kantin-be murni API dengan Bearer token →
 *       CSRF di-disable (praktik standar API stateless). Bila kelak memakai
 *       cookie untuk FE, aktifkan kembali + sesuaikan.</li>
 *   <li><b>Tanpa AuthenticationProvider/PasswordEncoder/UserDetailsService.</b>
 *       kantin-be tidak punya login sendiri (ADR-0002) — identitas hanya dari
 *       verifikasi JWT.</li>
 *   <li><b>{@code @EnableMethodSecurity}</b> untuk RBAC berbasis anotasi
 *       ({@code @PreAuthorize}) di controller — dicek di backend (PRD §11.5).</li>
 * </ul>
 *
 * <p>Endpoint publik yang dikecualikan: health/actuator dan endpoint internal
 * antar-layanan. Endpoint internal <b>bukan</b> endpoint tanpa autentikasi:
 * {@code permitAll} hanya mematikan cek token user, sementara
 * {@link InternalSignatureFilter} mewajibkan <b>HMAC-SHA256 sah + anti-replay</b>
 * (SECURITY.md §5). Tanpa rahasia internal terkonfigurasi, endpoint itu
 * fail-closed (503).
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties({JwtProperties.class,
        com.asqi.scholia_kantin_be.config.security.jwt.JwtConfigValues.class,
        RateLimitProperties.class,
        com.asqi.scholia_kantin_be.dev.DevLoginProperties.class,
        com.asqi.scholia_kantin_be.config.KantinProfilProperties.class,
        com.asqi.scholia_kantin_be.config.TopologiProperties.class,
        com.asqi.scholia_kantin_be.config.TlsDatabaseProperties.class,
        com.asqi.scholia_kantin_be.config.PeranDatabaseProperties.class,
        InternalApiProperties.class,
        AktivasiModulProperties.class})
@RequiredArgsConstructor
public class WebSecurityConfig {

    private final JwtAuthTokenFilter jwtAuthTokenFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
    private final RateLimitFilter rateLimitFilter;
    private final InternalSignatureFilter internalSignatureFilter;
    private final AktivasiModulFilter aktivasiModulFilter;

    /** Endpoint tanpa autentikasi. */
    private static final String[] PUBLIC_ENDPOINTS = {
            "/actuator/health/**",
            "/actuator/info",
            "/api/internal/**",
            "/error"
    };

    /**
     * Shim login dev (profil local). Bila aktif, {@code /api/v1/auth/login}
     * dibuka agar FE bisa memperoleh token RS256 lokal. Default {@code false} →
     * endpoint tetap tertutup (401), sesuai ADR-0002.
     */
    @Value("${kantin.dev-login.enabled:false}")
    private boolean devLoginEnabled;

    /**
     * Bila {@code true}, {@code /actuator/prometheus} dapat di-scrape tanpa
     * token (issue #146). Default {@code false} (fail-closed, SEC-05) agar
     * metrik tidak terbuka di produksi tanpa keputusan eksplisit; aktifkan
     * hanya di profil lokal/lingkungan yang memang perlu di-scrape.
     */
    @Value("${kantin.metrics.public:false}")
    private boolean metricsPublic;

    /**
     * Bila {@code true}, dokumentasi OpenAPI (springdoc) dapat diakses tanpa
     * token: {@code /v3/api-docs/**}, {@code /swagger-ui/**} (#149). Default
     * {@code false} (fail-closed, SEC-05); aktifkan eksplisit di profil lokal
     * atau lingkungan yang memang mempublikasikan dokumentasi.
     */
    @Value("${kantin.openapi.public:false}")
    private boolean openApiPublic;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           CorsConfigurationSource corsConfigurationSource) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable);
        http.cors(cors -> cors.configurationSource(corsConfigurationSource));

        java.util.List<String> publik = new java.util.ArrayList<>(java.util.Arrays.asList(
                devLoginEnabled
                        ? new String[]{"/actuator/health/**", "/actuator/info",
                                "/api/internal/**", "/error", "/api/v1/auth/login"}
                        : PUBLIC_ENDPOINTS));
        // Metrik Prometheus (issue #146) — tertutup secara default (SEC-05).
        // Set KANTIN_METRICS_PUBLIC=true hanya bila endpoint memang perlu
        // di-scrape tanpa token.
        if (metricsPublic) {
            publik.add("/actuator/prometheus");
        }
        // Dokumentasi OpenAPI (springdoc, #149) — tertutup secara default
        // (SEC-05). Set KANTIN_OPENAPI_PUBLIC=true untuk mempublikasikannya.
        if (openApiPublic) {
            publik.add("/v3/api-docs/**");
            publik.add("/swagger-ui/**");
            publik.add("/swagger-ui.html");
        }

        http.authorizeHttpRequests(auth -> auth
                .requestMatchers(publik.toArray(new String[0])).permitAll()
                .anyRequest().authenticated()
        );

        http.sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        http.exceptionHandling(ex ->
                ex.authenticationEntryPoint(jwtAuthenticationEntryPoint));

        // Urutan filter: JWT dulu agar identitas (sekolah:user) tersedia untuk
        // rate limit, lalu verifikasi signature internal (khusus /api/internal/**),
        // lalu rate limit sebelum pemrosesan request.
        // Ketiga filter didaftarkan manual di sini; auto-registrasi servlet
        // container dimatikan lewat FilterRegistrationBean di bawah (B33/#13).
        // AktivasiModulFilter (PRD §10/Q6) berjalan setelah JWT — butuh tenant —
        // dan sebelum rate limit agar sekolah nonaktif ditolak tanpa memakai kuota.
        http.addFilterBefore(rateLimitFilter, UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(aktivasiModulFilter, RateLimitFilter.class);
        http.addFilterBefore(jwtAuthTokenFilter, AktivasiModulFilter.class);
        // Endpoint internal (mesin-ke-mesin, issue #29) — verifikasi HMAC terpisah.
        http.addFilterAfter(internalSignatureFilter, JwtAuthTokenFilter.class);

        return http.build();
    }

    /**
     * Matikan auto-registrasi servlet container untuk filter yang didaftarkan
     * manual di {@link #filterChain(HttpSecurity, CorsConfigurationSource)}.
     *
     * <p><b>BUG B33 (#13):</b> sebagai {@code @Component}, Spring Boot
     * mendaftarkan {@code RateLimitFilter} &amp; {@code JwtAuthTokenFilter} ke
     * rantai filter servlet <b>dan</b> keduanya didaftarkan lagi lewat
     * {@code addFilterBefore}. Filter berjalan dua kali per request — untuk rate
     * limit ini memotong kuota (tiap request dihitung 2×). Bean ini
     * menonaktifkan registrasi otomatis; bean tetap ada untuk SecurityFilterChain.
     */
    @Bean
    public FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(
            RateLimitFilter filter) {
        FilterRegistrationBean<RateLimitFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public FilterRegistrationBean<JwtAuthTokenFilter> jwtAuthTokenFilterRegistration(
            JwtAuthTokenFilter filter) {
        FilterRegistrationBean<JwtAuthTokenFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    /**
     * Matikan auto-registrasi servlet container untuk
     * {@link AktivasiModulFilter} (pola sama B33/#13) — filter didaftarkan manual
     * di {@link #filterChain(HttpSecurity, CorsConfigurationSource)}.
     */
    @Bean
    public FilterRegistrationBean<AktivasiModulFilter> aktivasiModulFilterRegistration(
            AktivasiModulFilter filter) {
        FilterRegistrationBean<AktivasiModulFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    @Bean
    public FilterRegistrationBean<InternalSignatureFilter>
    internalSignatureFilterRegistration(InternalSignatureFilter filter) {
        FilterRegistrationBean<InternalSignatureFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    /**
     * CORS — daftar origin diambil dari properti {@code kantin.cors.allowed-origins}
     * (dipisah koma). Default pengembangan: {@code http://localhost:5173}.
     *
     * <p><b>PERBAIKAN KEAMANAN:</b> versi lama memakai
     * {@code setAllowedOriginPatterns("*")} <b>bersamaan dengan</b>
     * {@code setAllowCredentials(true)}. Kombinasi itu membuat <b>setiap situs</b>
     * dapat mengirim request ber-kredensial (cookie) dan membaca respons —
     * praktis menonaktifkan isolasi origin. Kini origin eksplisit &amp; tidak
     * ada wildcard saat kredensial aktif.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${kantin.cors.allowed-origins:http://localhost:5173,http://localhost:3000}")
            List<String> allowedOrigins) {

        List<String> origins = allowedOrigins.stream()
                .map(String::trim)
                .filter(o -> !o.isBlank())
                .filter(o -> !"*".equals(o))
                .toList();

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Origin",
                "X-Request-Id", "X-Background-Poll"));
        // #508: header kuota rate limit hanya bisa dibaca FE (beda origin) bila
        // diekspos di sini — tanpa ini browser menyembunyikannya walau server
        // mengirimnya. Retry-After juga tidak termasuk safelisted response header.
        // #578/#579: Allow (405) dan Accept (415) sama-sama bukan safelisted
        // response header, jadi ikut diekspos agar FE bisa membaca daftar
        // metode/tipe yang sah saat menerima 405/415.
        config.setExposedHeaders(List.of("X-Request-Id", "X-RateLimit-Limit",
                "X-RateLimit-Remaining", "Retry-After", "Content-Disposition",
                "Allow", "Accept"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
