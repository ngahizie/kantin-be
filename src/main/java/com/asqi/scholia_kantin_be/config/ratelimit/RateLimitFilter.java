package com.asqi.scholia_kantin_be.config.ratelimit;

import com.asqi.scholia_kantin_be.component.metrics.MetrikFailOpen;
import com.asqi.scholia_kantin_be.component.ratelimit.RateLimiterRedis;
import com.asqi.scholia_kantin_be.helper.AlamatKlien;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;

/**
 * Filter rate limit HTTP (SECURITY.md §7).
 *
 * <p>Kategori limit ditentukan dari path: endpoint autentikasi &amp; mutasi
 * sensitif mendapat batas lebih ketat. Identitas klien: {@code sekolahId:userId}
 * bila sudah terautentikasi, jika tidak alamat IP.
 *
 * <p>Dijalankan <b>setelah</b> {@code JwtAuthTokenFilter} (order lebih rendah
 * prioritasnya) agar identitas sudah tersedia — namun tetap aman bila
 * belum login (memakai IP).
 *
 * <p><b>Header respons</b> (issue #508): {@code X-RateLimit-Limit} (batas
 * kategori) dan {@code X-RateLimit-Remaining} (sisa kuota jendela berjalan,
 * {@code 0} saat ditolak); pada 429 ditambah {@code Retry-After}. Ketiganya
 * diekspos lewat CORS agar bisa dibaca FE. Jendela bersifat <b>fixed window</b>
 * — lihat catatan burst di {@code SECURITY.md} §7.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiterRedis limiter;
    private final RateLimitProperties properties;
    private final MetrikFailOpen metrikFailOpen;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    public RateLimitFilter(RateLimiterRedis limiter, RateLimitProperties properties) {
        this(limiter, properties, (MetrikFailOpen) null);
    }

    public RateLimitFilter(RateLimiterRedis limiter,
                           RateLimitProperties properties,
                           MetrikFailOpen metrikFailOpen) {
        this.limiter = limiter;
        this.properties = properties;
        this.metrikFailOpen = metrikFailOpen;
    }

    @Autowired
    public RateLimitFilter(RateLimiterRedis limiter,
                           RateLimitProperties properties,
                           ObjectProvider<MetrikFailOpen> metrikFailOpenProvider) {
        this(limiter, properties, metrikFailOpenProvider.getIfAvailable());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        if (!properties.isEnabled()) {
            if (metrikFailOpen != null && request.getRequestURI().startsWith("/api")) {
                metrikFailOpen.catatRatelimitBypass(MetrikFailOpen.REASON_DISABLED);
            }
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        Kategori kategori = tentukanKategori(request.getMethod(), path);
        if (kategori == null) {
            filterChain.doFilter(request, response);
            return;
        }

        String identitas = identitasKlien(request);
        RateLimiterRedis.Hasil hasil = limiter.periksa(kategori.kode, identitas, kategori.batas(properties));

        // Header standar agar klien tahu kuota (issue #508): batas + sisa.
        response.setHeader("X-RateLimit-Limit", String.valueOf(hasil.batas()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(hasil.sisa()));

        if (!hasil.diizinkan()) {
            tolak(response);
            return;
        }

        filterChain.doFilter(request, response);
    }

    /** Lewati health/actuator & preflight CORS. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        return path.startsWith("/actuator");
    }

    private enum Kategori {
        AUTH("auth"),
        SENSITIF("sensitif"),
        UMUM("umum");

        final String kode;

        Kategori(String kode) {
            this.kode = kode;
        }

        int batas(RateLimitProperties p) {
            return switch (this) {
                case AUTH -> p.getAuthLimit();
                case SENSITIF -> p.getSensitiveLimit();
                case UMUM -> p.getDefaultLimit();
            };
        }
    }

    private Kategori tentukanKategori(String method, String path) {
        if (path.startsWith("/api/auth") || path.startsWith("/api/v1/auth")) {
            return Kategori.AUTH;
        }
        // Operasi mutasi bernilai uang/stok/katalog → ketat; GET/HEAD tetap limit umum.
        boolean mutasi = !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method);
        if (mutasi && (path.startsWith("/api/kasir")
                || path.startsWith("/api/saldo")
                || path.startsWith("/api/stok")
                || path.startsWith("/api/katalog")
                || path.startsWith("/api/kontrol-kartu")
                // #544: unggah berkas adalah tulis termahal (5–10 MB per request ke
                // object storage). Di kategori UMUM batas 600/menit berarti ±6 GB
                // per akun per menit — cukup menghabiskan kuota bucket sebelum ada
                // yang sadar. Baca berkas (GET /api/storage/file) tetap UMUM karena
                // syarat `mutasi` di atas.
                || path.startsWith("/api/storage")
                // #496: callback top-up online memindahkan uang (kredit saldo) lewat
                // jalur mesin-ke-mesin; HMAC tetap kontrol utama, batas ketat ini
                // jaring pengaman bila rahasia internal bocor. GET internal (lookup
                // UID) tidak terpengaruh karena syarat `mutasi` di atas.
                || path.startsWith("/api/internal"))) {
            return Kategori.SENSITIF;
        }
        if (path.startsWith("/api")) {
            return Kategori.UMUM;
        }
        return null;
    }

    /** Identitas klien: preferensi tenant:user, fallback alamat IP. */
    private String identitasKlien(HttpServletRequest request) {
        IdentitasKantin id = TenantContext.get();
        if (id != null && id.getUserId() != null && !id.getUserId().isBlank()) {
            Long sekolahId = id.getSekolahId();
            return (sekolahId == null ? "?" : sekolahId) + ":" + id.getUserId();
        }
        return "ip:" + alamatIp(request);
    }

    /**
     * Alamat IP klien untuk kunci rate limit.
     *
     * <p><b>Anti-spoof (audit keamanan):</b> delegasi ke {@link AlamatKlien} —
     * {@code X-Forwarded-For} hanya dipercaya bila koneksi datang dari proxy
     * tepercaya ({@code kantin.rate-limit.trusted-proxies}). Tanpa itu, header
     * XFF dikendalikan klien dan bisa diputar untuk melewati limit — jadi kita
     * pakai {@code remoteAddr} apa adanya.
     */
    private String alamatIp(HttpServletRequest request) {
        return AlamatKlien.ip(request, properties.getTrustedProxies());
    }

    private void tolak(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Retry-After", String.valueOf(properties.getWindowSeconds()));
        Response<?> body = CommonResponse.tooManyRequests(
                "Terlalu banyak permintaan, coba lagi dalam "
                        + properties.getWindowSeconds() + " detik").getBody();
        jsonMapper.writeValue(response.getOutputStream(), body);
    }
}
