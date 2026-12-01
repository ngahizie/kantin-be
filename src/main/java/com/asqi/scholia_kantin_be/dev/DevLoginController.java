package com.asqi.scholia_kantin_be.dev;

import com.asqi.scholia_kantin_be.component.exception.UnauthorizedException;
import com.asqi.scholia_kantin_be.config.ratelimit.RateLimitProperties;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtConfigValues;
import com.asqi.scholia_kantin_be.helper.AlamatKlien;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Endpoint login <b>shim dev</b> — meniru {@code POST /api/v1/auth/login}
 * admin-be agar FE dapat token RS256 nyata yang diterima kantin-be.
 *
 * <p>Hanya hidup bila profil {@code local} <b>dan</b>
 * {@code kantin.dev-login.enabled=true}.
 *
 * <p><b>Kredensial diverifikasi</b> oleh {@link DevLoginValidator} terhadap tabel
 * {@code pengguna} hasil seed dev; username/password asal-asalan ditolak 401.
 * Role, {@code userId}, dan {@code sekolahId} diambil dari akun — bukan dari body
 * request — sehingga klien tidak bisa memilih identitas sendiri.
 */
@RestController
@Profile("local")
@ConditionalOnProperty(prefix = "kantin.dev-login", name = "enabled", havingValue = "true")
@RequestMapping("api/v1/auth")
@RequiredArgsConstructor
@Slf4j
public class DevLoginController {

    private final DevTokenService tokenService;
    private final DevLoginValidator validator;
    private final DevSekolahLookup sekolahLookup;
    private final JwtConfigValues jwtConfig;
    private final DevLoginLockout lockout;
    private final RateLimitProperties rateLimitProperties;

    @PostMapping("login")
    public ResponseEntity<Response<DevLoginResponse>> login(@RequestBody DevLoginRequest request,
                                                            HttpServletRequest httpRequest,
                                                            HttpServletResponse response) {
        String username = request.username() != null && !request.username().isBlank()
                ? request.username()
                : request.email();
        String ip = AlamatKlien.ip(httpRequest, rateLimitProperties.getTrustedProxies());
        if (lockout.terkunci(ip, username)) {
            long sisa = lockout.sisaDetik(ip, username);
            response.setHeader("Retry-After", String.valueOf(sisa));
            return CommonResponse.tooManyRequests(
                    "Terlalu banyak password salah. Coba lagi dalam " + sisa + " detik.");
        }

        Optional<DevLoginValidator.AkunDev> hasil = validator.autentikasi(username, request.password());
        if (hasil.isEmpty()) {
            lockout.catatGagal(ip, username);
            throw new UnauthorizedException("Username atau password salah");
        }
        DevLoginValidator.AkunDev akun = hasil.get();
        // Fail-closed: peran tak dikenal ditolak sebelum token terbit.
        PeranDev peran = petakanPeran(akun.role());
        lockout.bersihkan(ip, username);

        String token = tokenService.terbitkan(
                akun.username(), akun.id(), akun.nama(), peran.token(), akun.sekolahId());

        // Parity admin-be: token juga dipasang sebagai cookie agar sumber daya
        // yang dimuat browser tanpa header Authorization (mis. <img> dari
        // /api/storage/file) tetap terautentikasi. HANYA di shim lokal.
        ResponseCookie cookie = ResponseCookie.from(jwtConfig.getCookieName(), token)
                .httpOnly(true)
                .secure(false)
                .path("/")
                .sameSite("Lax")
                .maxAge(Duration.ofHours(12))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        log.info("[DEV-LOGIN] token diterbitkan untuk {} (role={}, sekolah={})",
                akun.username(), peran.token(), akun.sekolahId());

        DevSekolahLookup.InfoSekolah sekolah = sekolahLookup.cari(akun.sekolahId());

        DevLoginResponse body = new DevLoginResponse(
                token,
                new DevLoginResponse.DevUser(
                        akun.id(),
                        akun.nama(),
                        akun.username(),
                        peran.fe(),
                        List.of("ROLE_" + peran.token()),
                        new DevLoginResponse.Sekolah(sekolah.id(), sekolah.nama(), sekolah.logoUrl())));

        return CommonResponse.data(body, "Login berhasil (dev shim)");
    }

    /** Nilai peran untuk klaim token dan untuk {@code currentRole} FE. */
    record PeranDev(String token, String fe) {
    }

    /** Normalisasi peran akun seed; peran di luar daftar ditolak (fail-closed). */
    private PeranDev petakanPeran(String role) {
        String normal = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        return switch (normal) {
            case "PETUGAS" -> new PeranDev(normal, "kasir");
            case "PENGELOLA" -> new PeranDev(normal, "pengelola");
            case "TATA_USAHA" -> new PeranDev(normal, "tu");
            case "BENDAHARA" -> new PeranDev(normal, "bendahara");
            case "KEPSEK" -> new PeranDev(normal, "kepsek");
            case "ADMIN_SEKOLAH" -> new PeranDev(normal, "admin");
            default -> {
                log.warn("[DEV-LOGIN] Peran akun dev tidak dikenali: {}", role);
                throw new UnauthorizedException("Peran akun dev tidak dikenali");
            }
        };
    }
}
