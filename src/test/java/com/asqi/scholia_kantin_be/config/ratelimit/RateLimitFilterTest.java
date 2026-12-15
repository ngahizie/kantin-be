package com.asqi.scholia_kantin_be.config.ratelimit;

import com.asqi.scholia_kantin_be.component.ratelimit.RateLimiterRedis;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Uji filter rate limit: kategori path, 429, header, identitas klien. */
@DisplayName("RateLimitFilter — penerapan limit per kategori")
class RateLimitFilterTest {

    private RateLimiterRedis limiter;
    private RateLimitProperties props;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        limiter = mock(RateLimiterRedis.class);
        props = new RateLimitProperties();
        filter = new RateLimitFilter(limiter, props);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private MockHttpServletRequest req(String uri) {
        return req("POST", uri);
    }

    private MockHttpServletRequest req(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    @Test
    @DisplayName("endpoint auth memakai batas auth")
    void kategoriAuth() throws Exception {
        when(limiter.periksa(eq("auth"), anyString(), eq(20)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 20));

        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req("/api/auth/refresh"), res, mock(FilterChain.class));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("X-RateLimit-Limit")).isEqualTo("20");
        // #508: hitungan 1 dari batas 20 → sisa 19.
        assertThat(res.getHeader("X-RateLimit-Remaining")).isEqualTo("19");
    }

    @Test
    @DisplayName("shim login dev /api/v1/auth juga memakai batas auth")
    void kategoriAuthShimDev() throws Exception {
        when(limiter.periksa(eq("auth"), anyString(), eq(20)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 20));
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req("/api/v1/auth/login"), res, mock(FilterChain.class));
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("X-RateLimit-Limit")).isEqualTo("20");
    }
    @Test
    @DisplayName("mutasi kasir memakai batas sensitif")
    void kategoriSensitif() throws Exception {
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));

        filter.doFilter(req("/api/kasir/tap"), new MockHttpServletResponse(),
                mock(FilterChain.class));

        verify(limiter).periksa(eq("sensitif"), anyString(), eq(60));
    }

    @Test
    @DisplayName("GET kasir/katalog memakai limit umum; mutasi tetap sensitif")
    void bacaKasirDanKatalogMemakaiLimitUmum() throws Exception {
        when(limiter.periksa(eq("umum"), anyString(), eq(600)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 600));

        filter.doFilter(req("GET", "/api/kasir/sesi/aktif"), new MockHttpServletResponse(),
                mock(FilterChain.class));
        filter.doFilter(req("GET", "/api/katalog/menu"), new MockHttpServletResponse(),
                mock(FilterChain.class));

        verify(limiter, org.mockito.Mockito.times(2)).periksa(eq("umum"), anyString(), eq(600));
    }

    @Test
    @DisplayName("mutasi katalog tetap memakai batas sensitif")
    void mutasiKatalogTetapSensitif() throws Exception {
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));

        filter.doFilter(req("POST", "/api/katalog/menu"), new MockHttpServletResponse(),
                mock(FilterChain.class));

        verify(limiter).periksa(eq("sensitif"), anyString(), eq(60));
    }

    @Test
    @DisplayName("#496: POST /api/internal/topup-online memakai batas sensitif; GET internal tetap umum")
    void mutasiInternalSensitif() throws Exception {
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));
        when(limiter.periksa(eq("umum"), anyString(), eq(600)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 600));

        // Callback top-up online memindahkan uang → batas ketat.
        filter.doFilter(req("POST", "/api/internal/topup-online"),
                new MockHttpServletResponse(), mock(FilterChain.class));
        // GET internal (read-only) tetap di batas umum — hanya mutasi yang diperketat.
        filter.doFilter(req("GET", "/api/internal/status-modul"),
                new MockHttpServletResponse(), mock(FilterChain.class));

        verify(limiter).periksa(eq("sensitif"), anyString(), eq(60));
        verify(limiter).periksa(eq("umum"), anyString(), eq(600));
    }

    @Test
    @DisplayName("mutasi kontrol kartu memakai batas sensitif; baca tetap umum")
    void mutasiKontrolKartuSensitif() throws Exception {
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));
        when(limiter.periksa(eq("umum"), anyString(), eq(600)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 600));

        filter.doFilter(req("POST", "/api/kontrol-kartu/blokir"),
                new MockHttpServletResponse(), mock(FilterChain.class));
        filter.doFilter(req("PUT", "/api/kontrol-kartu/limit-harian"),
                new MockHttpServletResponse(), mock(FilterChain.class));
        filter.doFilter(req("GET", "/api/kontrol-kartu/bulk"),
                new MockHttpServletResponse(), mock(FilterChain.class));

        verify(limiter, org.mockito.Mockito.times(2))
                .periksa(eq("sensitif"), anyString(), eq(60));
        verify(limiter).periksa(eq("umum"), anyString(), eq(600));
    }

    @Test
    @DisplayName("#544: POST /api/storage/upload memakai batas sensitif, GET /api/storage/file tetap umum")
    void uploadSensitifBacaUmum() throws Exception {
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));
        when(limiter.periksa(eq("umum"), anyString(), eq(600)))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 600));

        MockHttpServletResponse unggah = new MockHttpServletResponse();
        filter.doFilter(req("POST", "/api/storage/upload"), unggah, mock(FilterChain.class));

        MockHttpServletResponse baca = new MockHttpServletResponse();
        filter.doFilter(req("GET", "/api/storage/file"), baca, mock(FilterChain.class));

        verify(limiter).periksa(eq("sensitif"), anyString(), eq(60));
        verify(limiter).periksa(eq("umum"), anyString(), eq(600));
        // AC #544: header pada respons upload menunjukkan angka kategori baru.
        assertThat(unggah.getHeader("X-RateLimit-Limit")).isEqualTo("60");
        assertThat(baca.getHeader("X-RateLimit-Limit")).isEqualTo("600");
    }

    @Test
    @DisplayName("#544: unggah ke-61 dalam satu jendela → 429 + Retry-After (batas 60/menit)")
    void uploadKe61Ditolak() throws Exception {
        // Limiter ditiru stateful: 60 permintaan pertama lolos, permintaan ke-61
        // ditolak. Yang diuji adalah keputusan & header filter, bukan Redis.
        java.util.concurrent.atomic.AtomicInteger ke = new java.util.concurrent.atomic.AtomicInteger();
        when(limiter.periksa(eq("sensitif"), anyString(), eq(60))).thenAnswer(inv -> {
            int n = ke.incrementAndGet();
            return new RateLimiterRedis.Hasil(n <= 60, n, 60);
        });

        int lolos = 0;
        MockHttpServletResponse terakhir = null;
        for (int i = 1; i <= 61; i++) {
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req("POST", "/api/storage/upload"), res, mock(FilterChain.class));
            if (res.getStatus() == 200) {
                lolos++;
            }
            terakhir = res;
        }

        assertThat(lolos).as("60 permintaan pertama masih di dalam kuota").isEqualTo(60);
        assertThat(terakhir.getStatus()).as("permintaan ke-61 ditolak").isEqualTo(429);
        assertThat(terakhir.getHeader("Retry-After")).isEqualTo("60");
        assertThat(terakhir.getHeader("X-RateLimit-Limit")).isEqualTo("60");
        assertThat(terakhir.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
    }

    @Test
    @DisplayName("melebihi batas → 429 + Retry-After, chain dihentikan")
    void ditolak429() throws Exception {
        when(limiter.periksa(anyString(), anyString(), anyInt()))
                .thenReturn(new RateLimiterRedis.Hasil(false, 99, 20));

        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(req("/api/kasir/tap"), res, chain);

        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("Retry-After")).isEqualTo("60");
        // #508: kuota habis → sisa 0 (tidak pernah negatif walau hitungan 99).
        assertThat(res.getHeader("X-RateLimit-Limit")).isEqualTo("20");
        assertThat(res.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(res.getContentAsString()).contains("Terlalu banyak");
        verify(chain, never()).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("rate limit nonaktif → chain langsung lanjut")
    void nonaktifDilewati() throws Exception {
        props.setEnabled(false);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(req("/api/kasir/tap"), res, chain);

        verify(limiter, never()).periksa(anyString(), anyString(), anyInt());
        verify(chain).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("identitas klien memakai sekolahId:userId bila login")
    void identitasDariTenant() throws Exception {
        TenantContext.set(IdentitasKantin.builder().userId("42").sekolahId(7L).build());
        when(limiter.periksa(anyString(), anyString(), anyInt()))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 60));

        filter.doFilter(req("/api/kasir/tap"), new MockHttpServletResponse(),
                mock(FilterChain.class));

        verify(limiter).periksa(eq("sensitif"), eq("7:42"), eq(60));
    }

    @Test
    @DisplayName("tanpa login → identitas memakai IP")
    void identitasDariIp() throws Exception {
        when(limiter.periksa(anyString(), anyString(), anyInt()))
                .thenReturn(new RateLimiterRedis.Hasil(true, 1, 20));

        MockHttpServletRequest r = req("/api/auth/refresh");
        r.setRemoteAddr("10.1.2.3");
        filter.doFilter(r, new MockHttpServletResponse(), mock(FilterChain.class));

        verify(limiter).periksa(eq("auth"), eq("ip:10.1.2.3"), eq(20));
    }
}
