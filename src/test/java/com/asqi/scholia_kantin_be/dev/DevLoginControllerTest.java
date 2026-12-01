package com.asqi.scholia_kantin_be.dev;

import com.asqi.scholia_kantin_be.component.exception.UnauthorizedException;
import com.asqi.scholia_kantin_be.config.ratelimit.RateLimitProperties;
import com.asqi.scholia_kantin_be.config.security.jwt.JwtConfigValues;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Uji shim login dev: token dikembalikan di body <b>dan</b> dipasang sebagai
 * cookie {@code skoolia-cookies} (parity admin-be), agar sumber daya yang
 * dimuat browser tanpa header Authorization (mis. {@code <img>} dari
 * {@code /api/storage/file}) tetap terautentikasi saat demo lokal.
 */
@DisplayName("Shim login dev — token + cookie")
class DevLoginControllerTest {

    private DevTokenService tokenService;
    private DevLoginValidator validator;
    private DevSekolahLookup sekolahLookup;
    private DevLoginLockout lockout;
    private DevLoginController controller;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        tokenService = mock(DevTokenService.class);
        validator = mock(DevLoginValidator.class);
        sekolahLookup = mock(DevSekolahLookup.class);
        JwtConfigValues jwtConfig = new JwtConfigValues(); // default "skoolia-cookies"
        lockout = mock(DevLoginLockout.class);
        controller = new DevLoginController(tokenService, validator, sekolahLookup,
                jwtConfig, lockout, new RateLimitProperties());
        response = new MockHttpServletResponse();

        // Default: sekolah 1 seperti hasil seed dev (nama & logo dari tabel sekolah).
        when(sekolahLookup.cari(anyLong()))
                .thenReturn(new DevSekolahLookup.InfoSekolah(
                        1L, "SMP Negeri 1 Skoolia", "https://contoh.test/logo-sekolah-1.png"));
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("10.1.2.3");
        return req;
    }

    @Test
    @DisplayName("Login berhasil → body berisi token + Set-Cookie HttpOnly SameSite=Lax")
    void loginMemasangCookie() {
        when(validator.autentikasi("pengelola1", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        3L, 1L, "pengelola1", "Deryl Fabiensyah (Pengelola)", "PENGELOLA")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-uji");

        var hasil = controller.login(
                new DevLoginRequest(null, "pengelola1", "Kantin#2026"), request(), response);

        assertThat(hasil.getBody()).isNotNull();
        assertThat(hasil.getBody().getData().token()).isEqualTo("token-uji");

        String cookie = response.getHeader("Set-Cookie");
        assertThat(cookie)
                .as("cookie harus memakai nama parity admin-be + atribut aman")
                .startsWith("skoolia-cookies=token-uji")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/");
    }

    @Test
    @DisplayName("Password salah → 401 dan TIDAK ada cookie yang dipasang")
    void loginGagalTidakMemasangCookie() {
        when(validator.autentikasi(anyString(), anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.login(
                new DevLoginRequest(null, "salah", "salah"), request(), response))
                .isInstanceOf(UnauthorizedException.class);

        assertThat(response.getHeader("Set-Cookie")).isNull();
        verify(tokenService, never())
                .terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Username kosong → memakai field email")
    void fallbackKeEmail() {
        when(validator.autentikasi("tu1", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        2L, 1L, "tu1", "Sri Wahyuni (TU)", "TATA_USAHA")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-tu");

        controller.login(new DevLoginRequest("tu1", null, "Kantin#2026"), request(), response);

        verify(validator).autentikasi("tu1", "Kantin#2026");
    }

    @Test
    @DisplayName("Respons login memuat nama & logo sekolah dari tabel sekolah, bukan hardcode")
    void loginMengirimIdentitasSekolahDariTabel() {
        when(validator.autentikasi("kasir10", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        14L, 10L, "kasir10", "Rizky Pratama (Kasir)", "PETUGAS")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-kasir10");
        when(sekolahLookup.cari(10L))
                .thenReturn(new DevSekolahLookup.InfoSekolah(
                        10L,
                        "SMP Negeri 10 Skoolia",
                        "https://contoh.test/logo-sekolah-10.png"));

        var hasil = controller.login(
                new DevLoginRequest(null, "kasir10", "Kantin#2026"), request(), response);

        assertThat(hasil.getBody()).isNotNull();
        DevLoginResponse.Sekolah sekolah = hasil.getBody().getData().user().sekolah();
        assertThat(sekolah.id()).isEqualTo(10L);
        assertThat(sekolah.nama())
                .as("nama sekolah harus berasal dari tabel sekolah, bukan switch hardcode")
                .isEqualTo("SMP Negeri 10 Skoolia");
        assertThat(sekolah.logoUrl())
                .as("logo sekolah (sekolah.logo_url) harus ikut dikirim ke FE")
                .isEqualTo("https://contoh.test/logo-sekolah-10.png");
    }

    @Test
    @DisplayName("Kunci aktif → 429 dengan Retry-After, token tidak diterbitkan")
    void kunciAktifDitolak429() {
        when(lockout.terkunci("10.1.2.3", "kasir10")).thenReturn(true);
        when(lockout.sisaDetik("10.1.2.3", "kasir10")).thenReturn(7L);

        var hasil = controller.login(
                new DevLoginRequest(null, "kasir10", "Kantin#2026"), request(), response);

        assertThat(hasil.getStatusCode().value()).isEqualTo(429);
        assertThat(hasil.getBody().getCode()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("7");
        assertThat(hasil.getBody().getMessage()).contains("7 detik");
        verify(tokenService, never())
                .terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Password salah → kegagalan dicatat di lockout")
    void gagalLoginDicatat() {
        when(validator.autentikasi(anyString(), anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> controller.login(
                new DevLoginRequest(null, "kasir10", "salah"), request(), response))
                .isInstanceOf(UnauthorizedException.class);
        verify(lockout).catatGagal("10.1.2.3", "kasir10");
    }

    @Test
    @DisplayName("Login berhasil → lockout dibersihkan")
    void loginBerhasilBersihkanLockout() {
        when(validator.autentikasi("kasir10", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        14L, 10L, "kasir10", "Rizky Pratama", "PETUGAS")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-kasir10");

        controller.login(new DevLoginRequest(null, "kasir10", "Kantin#2026"), request(), response);

        verify(lockout).bersihkan("10.1.2.3", "kasir10");
    }

    @Test
    @DisplayName("kepsek10 → currentRole kepsek dan roles ROLE_KEPSEK")
    void kepsek10DipetakanKeKepsek() {
        when(validator.autentikasi("kepsek10", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        11L, 10L, "kepsek10", "Hendra Kusuma (Kepsek)", "KEPSEK")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-kepsek10");
        when(sekolahLookup.cari(10L))
                .thenReturn(new DevSekolahLookup.InfoSekolah(
                        10L, "SMP Negeri 10 Skoolia", null));

        var hasil = controller.login(
                new DevLoginRequest(null, "kepsek10", "Kantin#2026"), request(), response);

        assertThat(hasil.getBody().getData().user().currentRole()).isEqualTo("kepsek");
        assertThat(hasil.getBody().getData().user().roles()).containsExactly("ROLE_KEPSEK");
        verify(tokenService).terbitkan(eq("kepsek10"), eq(11L), anyString(),
                eq("KEPSEK"), eq(10L));
    }

    @ParameterizedTest(name = "{0} → currentRole {1}, roles ROLE_{2}")
    @CsvSource({
            "kasir1, kasir, PETUGAS",
            "pengelola1, pengelola, PENGELOLA",
            "tu1, tu, TATA_USAHA",
            "bendahara1, bendahara, BENDAHARA",
            "kepsek10, kepsek, KEPSEK",
            "admin10, admin, ADMIN_SEKOLAH",
    })
    @DisplayName("Regresi pemetaan semua peran akun seed")
    void semuaPeranSeedTerpetakan(String username, String peranFe, String peranToken) {
        when(validator.autentikasi(username, "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        1L, 1L, username, "Penguji", peranToken)));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-" + peranToken);

        var hasil = controller.login(
                new DevLoginRequest(null, username, "Kantin#2026"), request(), response);

        assertThat(hasil.getBody().getData().user().currentRole()).isEqualTo(peranFe);
        assertThat(hasil.getBody().getData().user().roles())
                .containsExactly("ROLE_" + peranToken);
    }

    @Test
    @DisplayName("Peran tak dikenali → 401 dan token tidak diterbitkan")
    void peranTakDikenaliDitolak() {
        when(validator.autentikasi("aneh", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        99L, 1L, "aneh", "Penguji", "TIDAK_DIKENAL")));

        assertThatThrownBy(() -> controller.login(
                new DevLoginRequest(null, "aneh", "Kantin#2026"), request(), response))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("tidak dikenali");
        assertThat(response.getHeader("Set-Cookie")).isNull();
        verify(tokenService, never())
                .terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong());
        verify(lockout, never()).bersihkan(anyString(), anyString());
    }

    @Test
    @DisplayName("Peran null → 401 (fail-closed), bukan NPE/500")
    void peranNullDitolak() {
        when(validator.autentikasi("tanpaperan", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        98L, 1L, "tanpaperan", "Penguji", null)));

        assertThatThrownBy(() -> controller.login(
                new DevLoginRequest(null, "tanpaperan", "Kantin#2026"), request(), response))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("tidak dikenali");

        assertThat(response.getHeader("Set-Cookie")).isNull();
        verify(tokenService, never())
                .terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Peran kotor dinormalisasi sekali: currentRole, roles[], dan klaim token konsisten")
    void peranKotorDinormalisasiSekali() {
        when(validator.autentikasi("kepsek10", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        11L, 10L, "kepsek10", "Hendra Kusuma (Kepsek)", " kepsek ")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-kepsek10");

        var hasil = controller.login(
                new DevLoginRequest(null, "kepsek10", "Kantin#2026"), request(), response);

        assertThat(hasil.getBody().getData().user().currentRole()).isEqualTo("kepsek");
        assertThat(hasil.getBody().getData().user().roles()).containsExactly("ROLE_KEPSEK");
        verify(tokenService).terbitkan(eq("kepsek10"), eq(11L), anyString(),
                eq("KEPSEK"), eq(10L));
    }

    @Test
    @DisplayName("Sekolah tanpa logo → logoUrl null agar FE memakai fallback")
    void loginTanpaLogoTetapBerhasil() {
        when(validator.autentikasi("admin1", "Kantin#2026"))
                .thenReturn(Optional.of(new DevLoginValidator.AkunDev(
                        1L, 1L, "admin1", "Wibisana Bama (Kepsek)", "KEPSEK")));
        when(tokenService.terbitkan(anyString(), anyLong(), anyString(), anyString(), anyLong()))
                .thenReturn("token-admin1");
        when(sekolahLookup.cari(1L))
                .thenReturn(new DevSekolahLookup.InfoSekolah(1L, "SMP Negeri 1 Skoolia", null));

        var hasil = controller.login(
                new DevLoginRequest(null, "admin1", "Kantin#2026"), request(), response);

        assertThat(hasil.getBody().getData().user().sekolah().logoUrl()).isNull();
        assertThat(hasil.getBody().getData().user().sekolah().nama()).isEqualTo("SMP Negeri 1 Skoolia");
    }
}
