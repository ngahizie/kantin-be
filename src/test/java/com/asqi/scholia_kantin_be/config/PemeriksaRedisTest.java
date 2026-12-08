package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga startup Redis (issue #501 / OWASP A02:2025 &amp; A10:2025).
 *
 * <p>Aturan yang dikunci: password kosong <b>selalu</b> menggagalkan start,
 * kecuali opt-in eksplisit {@code kantin.redis.izinkan-tanpa-password=true}.
 * Tidak ada inferensi profil/host — {@code spring.profiles.active} default
 * {@code local}, sehingga produksi yang lupa menyetel profil tidak boleh
 * dianggap dev. Tanpa Spring context (cepat).
 */
class PemeriksaRedisTest {

    private static final String HOST_REMOTE = "redis.internal";

    private MockEnvironment env(String sandi, String host, Boolean izinkan, String... profil) {
        MockEnvironment e = new MockEnvironment();
        if (sandi != null) {
            e.setProperty(PemeriksaRedis.PROPERTI_PASSWORD, sandi);
        }
        if (host != null) {
            e.setProperty(PemeriksaRedis.PROPERTI_HOST, host);
        }
        if (izinkan != null) {
            e.setProperty(PemeriksaRedis.PROPERTI_IZINKAN_TANPA_PASSWORD, izinkan.toString());
        }
        if (profil.length > 0) {
            e.setActiveProfiles(profil);
        }
        return e;
    }

    /** Tanpa opt-in (properti tidak diset). */
    private PemeriksaRedis pemeriksa(String sandi, String host, String... profil) {
        return new PemeriksaRedis(env(sandi, host, null, profil));
    }

    /** Dengan opt-in eksplisit. */
    private PemeriksaRedis pemeriksaOptIn(String sandi, String host, boolean izinkan, String... profil) {
        return new PemeriksaRedis(env(sandi, host, izinkan, profil));
    }

    // -------------------------------------------------------- password terisi

    @Test
    @DisplayName("Password terisi → lolos di profil & host apa pun, dengan/tanpa opt-in")
    void passwordTerisi() {
        assertThatCode(() -> pemeriksa("rahasia", HOST_REMOTE, "prod").periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksa("rahasia", "localhost", "local").periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksaOptIn("rahasia", "localhost", true, "local").periksa())
                .doesNotThrowAnyException();
    }

    // ------------------------------------------------- password kosong: ditolak

    @Test
    @DisplayName("Profil prod + host remote + password kosong → DIGAGALKAN dengan pesan jelas")
    void prodTanpaPassword() {
        assertThatThrownBy(() -> pemeriksa("", HOST_REMOTE, "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD")
                .hasMessageContaining("fail-open")
                .hasMessageContaining("token")
                .hasMessageContaining("A02:2025")
                .hasMessageContaining("issue #501")
                .hasMessageContaining(PemeriksaRedis.PROPERTI_IZINKAN_TANPA_PASSWORD)
                .hasMessageContaining(HOST_REMOTE);
    }

    @Test
    @DisplayName("Profil prod + host loopback + password kosong → tetap DIGAGALKAN")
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

    /**
     * Inti perbaikan review (#511): profil {@code local} + host {@code localhost}
     * BUKAN alasan untuk lolos. Ini konfigurasi default deployment satu server
     * (app + Redis di mesin yang sama) yang lupa menyetel
     * {@code SPRING_PROFILES_ACTIVE} — persis skenario fail-open senyap yang
     * ingin ditutup #501.
     */
    @Test
    @DisplayName("Profil local + host loopback + password kosong TANPA opt-in → DIGAGALKAN")
    void lokalLoopbackTanpaOptInDitolak() {
        assertThatThrownBy(() -> pemeriksa("", "localhost", "local").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD")
                .hasMessageContaining(PemeriksaRedis.PROPERTI_IZINKAN_TANPA_PASSWORD);
    }

    @Test
    @DisplayName("Profil dev lain (test/demo/loadtest) + host loopback tanpa opt-in → DIGAGALKAN")
    void semuaProfilDevTanpaOptInDitolak() {
        for (String profil : new String[]{"test", "demo", "loadtest"}) {
            assertThatThrownBy(() -> pemeriksa("", "127.0.0.1", profil).periksa())
                    .as("profil %s", profil)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @DisplayName("Tanpa profil aktif + host loopback + password kosong → DIGAGALKAN")
    void tanpaProfilLokalDitolak() {
        assertThatThrownBy(() -> pemeriksa("", "localhost").periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Tanpa profil aktif + host remote + password kosong → DIGAGALKAN")
    void tanpaProfilHostRemote() {
        assertThatThrownBy(() -> pemeriksa("", HOST_REMOTE).periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Host tidak diset → pesan menyebut localhost, tetap DIGAGALKAN")
    void hostDefault() {
        assertThatThrownBy(() -> pemeriksa("", null, "local").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("localhost");
        assertThatThrownBy(() -> pemeriksa("", null, "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("localhost");
    }

    @Test
    @DisplayName("Profil dev dicampur profil produksi + password kosong → DIGAGALKAN")
    void profilCampuran() {
        assertThatThrownBy(() -> pemeriksa("", "localhost", "local", "prod").periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Opt-in eksplisit diset false → tetap DIGAGALKAN")
    void optInFalseDitolak() {
        assertThatThrownBy(() -> pemeriksaOptIn("", "localhost", false, "local").periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------- opt-in eksplisit: lolos

    @Test
    @DisplayName("Opt-in eksplisit true + password kosong → boleh (dev/uji), profil & host apa pun")
    void optInEksplisitBoleh() {
        assertThatCode(() -> pemeriksaOptIn("", "localhost", true, "local").periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksaOptIn("", "127.0.0.1", true, "test").periksa())
                .doesNotThrowAnyException();
        // opt-in adalah keputusan operator: berlaku juga untuk host remote,
        // tetapi hanya bila ditulis eksplisit.
        assertThatCode(() -> pemeriksaOptIn("", HOST_REMOTE, true, "prod").periksa())
                .doesNotThrowAnyException();
    }
}
