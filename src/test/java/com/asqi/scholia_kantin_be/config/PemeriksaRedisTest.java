package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga startup Redis (issue #501 / OWASP A02:2025 &amp; A10:2025).
 *
 * <p>Memastikan aplikasi <b>menolak start</b> tanpa {@code REDIS_PASSWORD} pada
 * lingkungan non-dev, sementara dev lokal yang benar-benar loopback tetap bisa
 * berjalan tanpa password. Tanpa Spring context (cepat).
 */
class PemeriksaRedisTest {

    private static final String HOST_REMOTE = "redis.internal";

    private MockEnvironment env(String sandi, String host, String... profil) {
        MockEnvironment e = new MockEnvironment();
        if (sandi != null) {
            e.setProperty(PemeriksaRedis.PROPERTI_PASSWORD, sandi);
        }
        if (host != null) {
            e.setProperty(PemeriksaRedis.PROPERTI_HOST, host);
        }
        if (profil.length > 0) {
            e.setActiveProfiles(profil);
        }
        return e;
    }

    private PemeriksaRedis pemeriksa(String sandi, String host, String... profil) {
        return new PemeriksaRedis(env(sandi, host, profil));
    }

    // ------------------------------------------------------------ host lokal

    @Test
    @DisplayName("Host loopback dikenali; host jaringan biasa tidak")
    void hostLokal() {
        assertThat(PemeriksaRedis.hostLokal("localhost")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("LOCALHOST")).isTrue();
        assertThat(PemeriksaRedis.hostLokal(" 127.0.0.1 ")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("::1")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("[::1]")).isTrue();
        assertThat(PemeriksaRedis.hostLokal(HOST_REMOTE)).isFalse();
        assertThat(PemeriksaRedis.hostLokal(null)).isFalse();
    }

    // -------------------------------------------------------- password terisi

    @Test
    @DisplayName("Password terisi → lolos di profil & host apa pun")
    void passwordTerisi() {
        assertThatCode(() -> pemeriksa("rahasia", HOST_REMOTE, "prod").periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksa("rahasia", "localhost", "local").periksa())
                .doesNotThrowAnyException();
    }

    // ------------------------------------------------- lingkungan non-dev

    @Test
    @DisplayName("Profil prod + host remote + password kosong → start DIGAGALKAN dengan pesan jelas")
    void prodTanpaPassword() {
        assertThatThrownBy(() -> pemeriksa("", HOST_REMOTE, "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD")
                .hasMessageContaining("fail-open")
                .hasMessageContaining("token")
                .hasMessageContaining("A02:2025")
                .hasMessageContaining("issue #501")
                .hasMessageContaining(HOST_REMOTE);
    }

    @Test
    @DisplayName("Profil prod + host loopback + password kosong → tetap DIGAGALKAN (auth Redis wajib)")
    void prodLokalTanpaPassword() {
        assertThatThrownBy(() -> pemeriksa("", "localhost", "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD");
    }

    @Test
    @DisplayName("Password berisi spasi saja dihitung kosong → DIGAGALKAN")
    void passwordSpasi() {
        assertThatThrownBy(() -> pemeriksa("   ", HOST_REMOTE, "staging").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD");
    }

    @Test
    @DisplayName("Tanpa profil aktif (konteks uji) + host remote + password kosong → DIGAGALKAN")
    void tanpaProfilHostRemote() {
        assertThatThrownBy(() -> pemeriksa("", HOST_REMOTE).periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Profil dev dicampur profil produksi → tidak dianggap dev")
    void profilCampuran() {
        assertThatThrownBy(() -> pemeriksa("", "localhost", "local", "prod").periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------------------ profil dev

    @Test
    @DisplayName("Profil local + host loopback + password kosong → boleh (docker compose lokal)")
    void lokalLoopback() {
        assertThatCode(() -> pemeriksa("", "localhost", "local").periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Profil dev (test/demo/loadtest) + host loopback → boleh")
    void semuaProfilDev() {
        for (String profil : PemeriksaRedis.PROFIL_DEV) {
            assertThatCode(() -> pemeriksa("", "127.0.0.1", profil).periksa())
                    .as("profil %s", profil)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("Tanpa profil aktif + host loopback → boleh (unit/CI tanpa profil)")
    void tanpaProfilLokal() {
        assertThatCode(() -> pemeriksa("", "localhost").periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Host tidak diset → dianggap localhost; profil dev boleh, profil prod tetap ditolak")
    void hostDefault() {
        assertThatCode(() -> pemeriksa("", null, "local").periksa())
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> pemeriksa("", null, "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("localhost");
    }

    @Test
    @DisplayName("Profil local TAPI host Redis remote → tetap divalidasi (produksi yang lupa ganti profil)")
    void lokalTapiHostRemote() {
        assertThatThrownBy(() -> pemeriksa("", HOST_REMOTE, "local").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(HOST_REMOTE);
    }
}
