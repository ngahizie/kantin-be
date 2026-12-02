package com.asqi.scholia_kantin_be.controller.auth;

import com.asqi.scholia_kantin_be.config.security.KantinJwtDecoder;
import com.asqi.scholia_kantin_be.dto.auth.KonteksResponse;
import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.security.AksesLaporan;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.blacklist.TokenBlacklistPort;
import com.asqi.scholia_kantin_be.security.idle.IdleSesiRedis;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Endpoint identitas kantin-be.
 *
 * <p>kantin-be <b>tidak punya login</b> (ADR-0002) — tidak ada {@code /login}
 * atau {@code /refresh}. Endpoint di sini hanya <b>membaca</b> identitas dari
 * token SKOOLIA, ditambah {@code /cabut} untuk mencabut token yang dikelola
 * platform (mis. akun dinonaktifkan, token bocor).
 */
@RestController
@RequestMapping("api/auth")
@RequiredArgsConstructor
@Slf4j
public class AuthController {

    private static final String BEARER = "Bearer ";

    private final TokenBlacklistPort blacklist;
    private final KantinJwtDecoder decoder;
    private final IdleSesiRedis idleSesi;

    /**
     * Kembalikan konteks pemanggil berdasarkan token yang sudah diverifikasi
     * filter. Berguna untuk FE memeriksa sesi & hak akses.
     */
    @GetMapping("me")
    public ResponseEntity<Response<KonteksResponse>> me(
            @AuthenticationPrincipal IdentitasKantin identitas) {

        KonteksResponse konteks = KonteksResponse.builder()
                .userId(identitas.getUserId())
                .nama(identitas.getNama())
                .sekolahId(identitas.getSekolahId())
                .peran(identitas.getPeran())
                .sumber(identitas.getSumber())
                .siswaId(identitas.getSiswaId())
                .punyaSekolah(identitas.punyaSekolah())
                .idleTimeoutSeconds(idleSesi.detik())
                .laporanDiizinkan(AksesLaporan.untuk(identitas.getPeran()))
                .build();

        return CommonResponse.data(konteks);
    }

    /**
     * Cabut token yang dipakai pada permintaan ini (self-revoke).
     *
     * <p>Berguna saat pengguna keluar perangkat bersama, token bocor, atau sesi
     * diakhiri karena idle. Terbuka untuk <b>semua peran terautentikasi</b>:
     * endpoint ini hanya bisa mencabut token pemanggil sendiri, jadi kasir pun
     * harus bisa mengakhiri sesinya (issue #469).
     *
     * <p>Token masuk blacklist sampai kedaluwarsa alaminya, dan kunci sesi idle
     * milik token itu ikut dihapus supaya tidak menumpuk sampai JWT habis.
     * Pencabutan hanya berlaku di kantin-be — layanan SKOOLIA lain tetap
     * menerima token sampai {@code exp} (batasan yang disetujui; lihat
     * {@code docs/OBSERVABILITY.md}).
     */
    @PostMapping("cabut")
    public ResponseEntity<Response<Void>> cabut(HttpServletRequest request,
                                                @AuthenticationPrincipal IdentitasKantin identitas) {
        String token = ambilToken(request);
        if (token == null) {
            return CommonResponse.badRequest("Tidak ada token untuk dicabut pada permintaan ini");
        }

        Verifikasi verifikasi = verifikasi(token);
        blacklist.cabut(token, verifikasi.sisaDetik());
        if (verifikasi.claims() != null) {
            idleSesi.hapus(verifikasi.claims(), token, verifikasi.sumber());
        }

        log.info("Token dicabut oleh aktor {} (sekolah {}), sisa umur {} detik",
                identitas.getUserId(), identitas.getSekolahId(), Math.max(verifikasi.sisaDetik(), 0));

        return CommonResponse.success("Token dicabut");
    }

    /** Hasil verifikasi token: klaim, issuer yang cocok, dan sisa umurnya. */
    private record Verifikasi(Claims claims, SumberToken sumber, long sisaDetik) {
    }

    /**
     * Verifikasi token ke tiap issuer. Klaim {@code null} bila tidak ada issuer
     * yang cocok — token rusak/asing tetap dicabut dengan TTL 0 agar blacklist
     * tidak menyimpan entri tanpa arti.
     */
    private Verifikasi verifikasi(String token) {
        try {
            for (SumberToken sumber : SumberToken.values()) {
                try {
                    Claims claims = decoder.verifikasi(token, sumber);
                    Instant exp = claims.getExpiration() == null
                            ? null : claims.getExpiration().toInstant();
                    long sisa = exp == null ? 0 : exp.getEpochSecond() - Instant.now().getEpochSecond();
                    return new Verifikasi(claims, sumber, sisa);
                } catch (JwtException ignored) {
                    // coba issuer berikutnya
                }
            }
        } catch (RuntimeException e) {
            log.warn("Gagal memverifikasi token saat mencabut: {}", e.getMessage());
        }
        return new Verifikasi(null, null, 0);
    }

    private String ambilToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(BEARER)) {
            String token = header.substring(BEARER.length()).trim();
            if (!token.isEmpty()) {
                return token;
            }
        }
        return null;
    }
}
