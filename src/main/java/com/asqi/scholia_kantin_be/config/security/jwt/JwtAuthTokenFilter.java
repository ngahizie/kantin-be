package com.asqi.scholia_kantin_be.config.security.jwt;

import com.asqi.scholia_kantin_be.config.security.KantinJwtDecoder;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.KlaimResolver;
import com.asqi.scholia_kantin_be.security.TenantContext;
import com.asqi.scholia_kantin_be.security.blacklist.TokenBlacklistPort;
import com.asqi.scholia_kantin_be.security.idle.IdleSesiRedis;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Filter autentikasi JWT kantin-be.
 *
 * <p>Menerima token dari:
 * <ol>
 *   <li>Header {@code Authorization: Bearer &lt;token&gt;} — jalur utama (klien API).</li>
 *   <li>Cookie (nama dari {@code jwt.cookieName}) — <b>hanya</b> untuk
 *       {@code GET /api/storage/**} (kompatibilitas FE SKOOLIA).</li>
 *   <li>Cookie {@value #COOKIE_FE} — cookie yang ditulis kantin-fe
 *       ({@code src/stores/auth-store.ts}). Diperlukan agar {@code <img>} bisa
 *       memuat {@code /api/storage/file} karena tag gambar tidak mengirim header
 *       {@code Authorization}.</li>
 * </ol>
 *
 * <p><b>Batasan cookie (SEC-02):</b> cookie tidak pernah dipakai untuk request
 * mutasi atau endpoint non-storage. CSRF dinonaktifkan di
 * {@code WebSecurityConfig}, jadi menerima cookie secara global akan membuka
 * jalur autentikasi lintas-situs. Rute selain {@code GET /api/storage/**}
 * wajib memakai header {@code Authorization}.
 *
 * <p>kantin-be tidak tahu issuer dari token mentah, jadi filter mencoba
 * <b>admin</b> dulu lalu <b>mobile</b>. Aman karena public key berbeda —
 * token hanya lolos bila signature cocok.
 *
 * <p><b>Perbaikan dari admin-be:</b>
 * <ul>
 *   <li>Jackson 3 ({@code tools.jackson}), bukan {@code com.fasterxml}.</li>
 *   <li>{@link TenantContext} selalu dibersihkan di {@code finally}.</li>
 *   <li>Token {@code typ=refresh} ditolak tegas (401).</li>
 *   <li>Tidak ada state bersama antar thread (hasil verifikasi di-record lokal).</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class JwtAuthTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    /**
     * Satu-satunya prefix URI yang boleh memakai token dari cookie.
     * Memakai garis miring di akhir agar {@code /api/storagefoo} tidak lolos.
     */
    static final String PREFIX_COOKIE_STORAGE = "/api/storage/";

    /** Cookie token milik kantin-fe; nilainya JSON string (berkutip). */
    static final String COOKIE_FE = "kantin_access_token";

    /** Header penanda request latar belakang; nilai {@code true} = jangan segarkan idle. */
    static final String HEADER_BACKGROUND_POLL = "X-Background-Poll";

    private final KantinJwtDecoder decoder;
    private final KlaimResolver klaimResolver;
    private final JwtConfigValues configValues;
    private final TokenBlacklistPort blacklist;
    private final IdleSesiRedis idleSesi;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    /** Hasil verifikasi: klaim + issuer yang cocok. */
    private record HasilVerifikasi(Claims claims, SumberToken sumber) {
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String token = ambilToken(request);
        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            HasilVerifikasi hasil = verifikasiDuaIssuer(token);

            // Tolak refresh token sebagai access token.
            Object typ = hasil.claims().get("typ");
            if (typ != null && "refresh".equalsIgnoreCase(String.valueOf(typ))) {
                tolak(response, 401, "Refresh token tidak boleh dipakai sebagai access token");
                return;
            }

            IdentitasKantin identitas = klaimResolver.bangun(hasil.claims(), hasil.sumber());

            // Token yang dicabut platform ditolak — dicek setelah signature valid,
            // agar token palsu/rusak tidak menghabiskan query Redis.
            if (blacklist.tercabut(token)) {
                tolak(response, 401, "Token telah dicabut");
                return;
            }

            if (identitas.getUserId() == null || identitas.getUserId().isBlank()) {
                tolak(response, 401, "Token tidak memuat identitas pengguna");
                return;
            }

            // Idle: request latar belakang hanya cek, tidak menyegarkan cap waktu.
            boolean sesiAktif = permintaanLatarBelakang(request)
                    ? idleSesi.periksaTanpaSegarkan(hasil.claims(), token, hasil.sumber())
                    : idleSesi.periksaDanSegarkan(hasil.claims(), token, hasil.sumber());
            if (!sesiAktif) {
                tolak(response, 401, "Sesi berakhir karena tidak ada aktivitas "
                        + idleSesi.detik() + " detik. Silakan masuk kembali.");
                return;
            }

            List<GrantedAuthority> authorities = List.of(
                    new SimpleGrantedAuthority("ROLE_" + identitas.getPeran().name()));

            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    identitas, null, authorities);
            auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(auth);

            // Konteks tenant untuk request ini (dibersihkan di finally).
            TenantContext.set(identitas);

            filterChain.doFilter(request, response);
        } catch (ExpiredJwtException e) {
            tolak(response, 401, "Token kedaluwarsa");
        } catch (JwtException | IllegalArgumentException e) {
            tolak(response, 401, "Token tidak valid");
        } finally {
            TenantContext.clear();
        }
    }

    /**
     * Coba verifikasi sebagai token admin-be, lalu mobile-be.
     *
     * @throws JwtException bila kedua issuer menolak token
     */
    private HasilVerifikasi verifikasiDuaIssuer(String token) {
        JwtException kegagalanAdmin = null;
        try {
            return new HasilVerifikasi(decoder.verifikasi(token, SumberToken.ADMIN), SumberToken.ADMIN);
        } catch (JwtException e) {
            kegagalanAdmin = e;
        }

        try {
            return new HasilVerifikasi(decoder.verifikasi(token, SumberToken.MOBILE), SumberToken.MOBILE);
        } catch (JwtException e) {
            // Laporkan kegagalan admin (issuer pertama) — lebih relevan untuk mayoritas kasus.
            throw kegagalanAdmin != null ? kegagalanAdmin : e;
        }
    }

    /**
     * Ambil token dari header Bearer atau — hanya untuk {@code GET /api/storage/**} — cookie.
     *
     * <p>Bila header {@code Authorization} ada tetapi bukan Bearer yang valid,
     * metode ini <b>tidak</b> jatuh ke cookie. Fallback diam-diam semacam itu
     * membuat request mutasi tetap bisa diautentikasi lewat cookie (CSRF),
     * meskipun klien sebenarnya mengirim kredensial yang salah.
     *
     * @param request request HTTP masuk
     * @return token siap verifikasi, atau {@code null} bila tidak ada sumber yang sah
     */
    String ambilToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null) {
            if (header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
                String token = header.substring(BEARER.length()).trim();
                if (!token.isEmpty()) {
                    return token;
                }
            }
            return null;
        }

        if (!bolehTokenDariCookie(request)) {
            return null;
        }
        return tokenDariCookie(request.getCookies(), configValues.getCookieName());
    }

    /**
     * Cookie hanya boleh dipakai untuk memuat berkas media lewat {@code <img>}.
     *
     * @param request request HTTP masuk
     * @return {@code true} bila method {@code GET} dan URI berada di bawah
     *         {@value #PREFIX_COOKIE_STORAGE}
     */
    private boolean bolehTokenDariCookie(HttpServletRequest request) {
        if (!HttpMethod.GET.matches(request.getMethod())) {
            return false;
        }
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(PREFIX_COOKIE_STORAGE);
    }

    /**
     * Ambil token dari cookie: nama resmi ({@code jwt.cookieName}) lebih dulu,
     * lalu cookie milik kantin-fe ({@value #COOKIE_FE}).
     *
     * <p>Cookie FE menyimpan nilainya sebagai JSON string ({@code "eyJ..."}),
     * jadi kutip pembungkusnya dibuang di sini.
     *
     * @param cookies    cookie permintaan (boleh {@code null})
     * @param namaUtama  nama cookie resmi dari konfigurasi
     * @return token siap verifikasi, atau {@code null} bila tidak ada
     */
    static String tokenDariCookie(Cookie[] cookies, String namaUtama) {
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (Objects.equals(c.getName(), namaUtama)) {
                String token = bersihkanNilaiCookie(c.getValue());
                if (token != null) {
                    return token;
                }
            }
        }
        for (Cookie c : cookies) {
            if (Objects.equals(c.getName(), COOKIE_FE)) {
                return bersihkanNilaiCookie(c.getValue());
            }
        }
        return null;
    }

    /**
     * Normalisasi nilai cookie token: buang spasi dan kutip JSON pembungkus.
     *
     * @param nilai nilai mentah cookie
     * @return token bersih, atau {@code null} bila kosong
     */
    static String bersihkanNilaiCookie(String nilai) {
        if (nilai == null) {
            return null;
        }
        String bersih = nilai.trim();
        if (bersih.length() >= 2 && bersih.startsWith("\"") && bersih.endsWith("\"")) {
            bersih = bersih.substring(1, bersih.length() - 1).trim();
        }
        return bersih.isEmpty() ? null : bersih;
    }

    /** True bila header {@value #HEADER_BACKGROUND_POLL} bernilai {@code true}. */
    static boolean permintaanLatarBelakang(HttpServletRequest request) {
        String nilai = request.getHeader(HEADER_BACKGROUND_POLL);
        return nilai != null && "true".equalsIgnoreCase(nilai.trim());
    }

    private void tolak(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        Response<?> body = CommonResponse.unauthenticated(message).getBody();
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
