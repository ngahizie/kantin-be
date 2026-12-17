package com.asqi.scholia_kantin_be.config.internal;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.asqi.scholia_kantin_be.helper.TandaTanganHmac;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Uji filter endpoint internal (issue #29) — menolak request tak sah,
 * meneruskan request ber-HMAC sah.
 */
class InternalSignatureFilterTest {

    private static final String RAHASIA = "rahasia-internal-uji";
    private static final byte[] BADAN = new byte[0]; // GET tanpa body

    private InternalApiProperties props;

    @BeforeEach
    void setUp() {
        props = new InternalApiProperties();
        props.setSecret(RAHASIA);
        props.setEnabled(true);
        props.setToleranceSeconds(300);
    }

    private InternalSignatureFilter filter() {
        return new InternalSignatureFilter(props);
    }

    private MockHttpServletRequest requestSah() {
        long ts = Instant.now().getEpochSecond();
        String ttd = TandaTanganHmac.hitung(RAHASIA, String.valueOf(ts), BADAN);
        MockHttpServletRequest r = new MockHttpServletRequest(
                "GET", "/api/internal/kartu-tamu/cek-uid");
        r.setRemoteAddr("203.0.113.7");
        r.addHeader("X-Internal-Timestamp", String.valueOf(ts));
        r.addHeader("X-Internal-Signature", ttd);
        return r;
    }

    @Test
    @DisplayName("Signature sah ⇒ diteruskan")
    void sahDiteruskan() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        filter().doFilter(requestSah(), resp, chain);

        verify(chain, times(1)).doFilter(any(), any());
        assertThat(resp.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Signature salah ⇒ 401, tidak diteruskan")
    void signatureSalah401() throws Exception {
        MockHttpServletRequest r = requestSah();
        r.removeHeader("X-Internal-Signature");
        r.addHeader("X-Internal-Signature", "deadbeef".repeat(8));

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(r, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(401);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Timestamp kedaluwarsa (replay) ⇒ 401")
    void replay401() throws Exception {
        long tsLama = Instant.now().getEpochSecond() - 100_000;
        MockHttpServletRequest r = new MockHttpServletRequest(
                "GET", "/api/internal/kartu-tamu/cek-uid");
        r.addHeader("X-Internal-Timestamp", String.valueOf(tsLama));
        r.addHeader("X-Internal-Signature", TandaTanganHmac.hitung(RAHASIA, String.valueOf(tsLama), BADAN));

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(r, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(401);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Rahasia kosong ⇒ 503 (fail-closed)")
    void tanpaRahasia503() throws Exception {
        props.setSecret("");

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(requestSah(), resp, chain);

        assertThat(resp.getStatus()).isEqualTo(503);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Rotasi: signature rahasia lama diterima selama secret-previous diisi")
    void rotasiRahasiaLamaDiterima() throws Exception {
        props.setSecret("rahasia-baru-internal");
        props.setSecretPrevious(RAHASIA);

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(requestSah(), resp, chain);

        assertThat(resp.getStatus()).isEqualTo(200);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Rotasi: rahasia asing tetap 401")
    void rotasiRahasiaAsing401() throws Exception {
        props.setSecret("rahasia-baru-internal");
        props.setSecretPrevious(RAHASIA);

        MockHttpServletRequest r = new MockHttpServletRequest(
                "GET", "/api/internal/kartu-tamu/cek-uid");
        long ts = Instant.now().getEpochSecond();
        r.addHeader("X-Internal-Timestamp", String.valueOf(ts));
        r.addHeader("X-Internal-Signature",
                TandaTanganHmac.hitung("rahasia-penyerang", String.valueOf(ts), BADAN));

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(r, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(401);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Kedua rahasia kosong ⇒ 503 (fail-closed)")
    void rotasiKeduaRahasiaKosong503() throws Exception {
        props.setSecret("");
        props.setSecretPrevious("");

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(requestSah(), resp, chain);

        assertThat(resp.getStatus()).isEqualTo(503);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Endpoint dinonaktifkan ⇒ 503")
    void dinonaktifkan503() throws Exception {
        props.setEnabled(false);

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(requestSah(), resp, chain);

        assertThat(resp.getStatus()).isEqualTo(503);
    }

    @Test
    @DisplayName("IP di luar allowlist ⇒ 403 walau signature sah")
    void ipLuar403() throws Exception {
        props.setAllowedIps(List.of("10.0.0.0/8"));
        MockHttpServletRequest r = requestSah();
        r.setRemoteAddr("203.0.113.7");

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(r, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("Filter hanya berlaku untuk /api/internal/**")
    void pathLainDilewati() {
        assertThat(filter().shouldNotFilter(
                new MockHttpServletRequest("GET", "/api/kartu-tamu"))).isTrue();
        assertThat(filter().shouldNotFilter(
                new MockHttpServletRequest("GET", "/api/internal/x"))).isFalse();
    }

    @Test
    @DisplayName("Default toleransi 60 dtk: timestamp 61 dtk lalu ditolak 401 (SEC-I04)")
    void defaultToleransi60Detik() throws Exception {
        InternalApiProperties bawaan = new InternalApiProperties();
        bawaan.setSecret(RAHASIA);
        assertThat(bawaan.getToleranceSeconds()).isEqualTo(60);

        long ts = Instant.now().getEpochSecond() - 61;
        String ttd = TandaTanganHmac.hitung(RAHASIA, String.valueOf(ts), BADAN);
        MockHttpServletRequest r = new MockHttpServletRequest(
                "GET", "/api/internal/kartu-tamu/cek-uid");
        r.setRemoteAddr("203.0.113.7");
        r.addHeader("X-Internal-Timestamp", String.valueOf(ts));
        r.addHeader("X-Internal-Signature", ttd);

        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        new InternalSignatureFilter(bawaan).doFilter(r, resp, chain);

        assertThat(resp.getStatus()).isEqualTo(401);
        verify(chain, times(0)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Allowlist IP kosong ⇒ semua IP diizinkan (HMAC tetap kontrol utama)")
    void allowlistKosongMengizinkan() throws Exception {
        FilterChain chain = mock(FilterChain.class);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter().doFilter(requestSah(), resp, chain);

        verify(chain, times(1)).doFilter(any(), any());
        assertThat(resp.getStatus()).isEqualTo(200);
    }
}
