package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga startup Redis (issue #501 password, #502 TLS /
 * OWASP A02:2025, A04:2025, A10:2025).
 *
 * <p>Aturan yang dikunci:
 * <ul>
 *   <li>password kosong <b>selalu</b> menggagalkan start, kecuali opt-in eksplisit
 *       {@code kantin.redis.izinkan-tanpa-password=true};</li>
 *   <li>Redis non-loopback tanpa TLS <b>selalu</b> menggagalkan start, kecuali
 *       opt-out eksplisit {@code kantin.redis.izinkan-plaintext-non-lokal=true}.</li>
 * </ul>
 * Tidak ada inferensi profil — {@code spring.profiles.active} default
 * {@code local}, sehingga produksi yang lupa menyetel profil tidak boleh
 * dianggap dev. Tanpa Spring context (cepat).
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

    /** Password terisi, TLS aktif lewat {@code spring.data.redis.ssl.enabled}. */
    private PemeriksaRedis pemeriksaSsl(String sandi, String host) {
        MockEnvironment e = env(sandi, host);
        e.setProperty(PemeriksaRedis.PROPERTI_SSL_ENABLED, "true");
        return new PemeriksaRedis(e);
    }

    /** Password terisi, TLS aktif lewat bundle (tanpa flag enabled). */
    private PemeriksaRedis pemeriksaBundle(String host) {
        MockEnvironment e = env("rahasia", host);
        e.setProperty(PemeriksaRedis.PROPERTI_SSL_BUNDLE, "redis-produksi");
        return new PemeriksaRedis(e);
    }

    /** Password terisi, plaintext non-loopback diizinkan lewat opt-out. */
    private PemeriksaRedis pemeriksaOptOutTls(String host) {
        MockEnvironment e = env("rahasia", host);
        e.setProperty(PemeriksaRedis.PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL, "true");
        return new PemeriksaRedis(e);
    }

    /** Opt-in password eksplisit (dev/uji). */
    private PemeriksaRedis pemeriksaOptInPassword(String sandi, String host, boolean izinkan) {
        MockEnvironment e = env(sandi, host);
        e.setProperty(PemeriksaRedis.PROPERTI_IZINKAN_TANPA_PASSWORD, Boolean.toString(izinkan));
        return new PemeriksaRedis(e);
    }

    // -------------------------------------------------------- password terisi

    @Test
    @DisplayName("Password terisi + host loopback plaintext → lolos (satu mesin)")
    void passwordTerisiLoopback() {
        assertThatCode(() -> pemeriksa("rahasia", "localhost", "local").periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksa("rahasia", "127.0.0.1", "prod").periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Password terisi + host remote + TLS aktif → lolos")
    void passwordTerisiHostRemoteDenganTls() {
        assertThatCode(() -> pemeriksaSsl("rahasia", HOST_REMOTE).periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksaBundle(HOST_REMOTE).periksa())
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
    @DisplayName("Opt-in password diset false → tetap DIGAGALKAN")
    void optInFalseDitolak() {
        assertThatThrownBy(() -> pemeriksaOptInPassword("", "localhost", false).periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Opt-in password true + password kosong → boleh untuk dev lokal")
    void optInEksplisitBoleh() {
        assertThatCode(() -> pemeriksaOptInPassword("", "localhost", true).periksa())
                .doesNotThrowAnyException();
        assertThatCode(() -> pemeriksaOptInPassword("", "127.0.0.1", true).periksa())
                .doesNotThrowAnyException();
    }

    /**
     * Dua pengecualian itu independen: mengizinkan password kosong tidak otomatis
     * mengizinkan plaintext ke host jaringan. Host remote tetap wajib TLS.
     */
    @Test
    @DisplayName("Opt-in password true TIDAK meloloskan plaintext host remote → DIGAGALKAN")
    void optInPasswordTidakMelewatiGuardTls() {
        assertThatThrownBy(() -> pemeriksaOptInPassword("", HOST_REMOTE, true).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("issue #502");
    }

    // ------------------------------------------------------- guard TLS (#502)

    @Test
    @DisplayName("Host loopback dikenali case-insensitive dan boleh plaintext")
    void hostLokalDikenali() {
        assertThat(PemeriksaRedis.hostLokal("localhost")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("LOCALHOST")).isTrue();
        assertThat(PemeriksaRedis.hostLokal(" 127.0.0.1 ")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("::1")).isTrue();
        assertThat(PemeriksaRedis.hostLokal("[::1]")).isTrue();
        assertThat(PemeriksaRedis.hostLokal(HOST_REMOTE)).isFalse();
        assertThat(PemeriksaRedis.hostLokal(null)).isFalse();
    }

    @Test
    @DisplayName("Host remote + plaintext + password terisi → DIGAGALKAN (A04:2025, #502)")
    void hostRemotePlaintextDitolak() {
        assertThatThrownBy(() -> pemeriksa("rahasia", HOST_REMOTE, "prod").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(HOST_REMOTE)
                .hasMessageContaining("TLS")
                .hasMessageContaining("plaintext")
                .hasMessageContaining("A04:2025")
                .hasMessageContaining("issue #502")
                .hasMessageContaining(PemeriksaRedis.PROPERTI_SSL_ENABLED)
                .hasMessageContaining(PemeriksaRedis.PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL);
    }

    @Test
    @DisplayName("Host remote + ssl.enabled=true → lolos")
    void hostRemoteTlsEnabledBoleh() {
        assertThatCode(() -> pemeriksaSsl("rahasia", HOST_REMOTE).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Host remote + bundle TLS diset (tanpa flag enabled) → lolos")
    void hostRemoteBundleTlsBoleh() {
        assertThatCode(() -> pemeriksaBundle(HOST_REMOTE).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Host remote + plaintext + opt-out eksplisit → lolos (VPC privat terdokumentasi)")
    void hostRemotePlaintextOptOutBoleh() {
        assertThatCode(() -> pemeriksaOptOutTls(HOST_REMOTE).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Opt-out TLS tidak meloloskan password kosong → DIGAGALKAN (#501 tetap berlaku)")
    void optOutTlsTidakMelewatiGuardPassword() {
        MockEnvironment e = env("", HOST_REMOTE);
        e.setProperty(PemeriksaRedis.PROPERTI_IZINKAN_PLAINTEXT_NON_LOKAL, "true");
        assertThatThrownBy(() -> new PemeriksaRedis(e).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD");
    }

    @Test
    @DisplayName("Password kosong + TLS aktif + host remote → tetap DIGAGALKAN (guard password lebih dulu)")
    void passwordKosongTetapDitolakWalauTlsAktif() {
        assertThatThrownBy(() -> pemeriksaSsl("", HOST_REMOTE).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REDIS_PASSWORD")
                .hasMessageContaining("issue #501");
    }

    @Test
    @DisplayName("Host remote dengan spasi tepi tetap dianggap remote → DIGAGALKAN")
    void hostSpasiTetapRemote() {
        assertThatThrownBy(() -> pemeriksa("rahasia", "  " + HOST_REMOTE + "  ").periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(HOST_REMOTE);
    }

    /**
     * Variabel environment yang ada tetapi kosong menghasilkan properti kosong
     * (bukan tidak ada) — persis jebakan yang ditutup #452/#501. Properti TLS
     * kosong harus dibaca sebagai "TLS nonaktif", bukan error konversi.
     */
    @Test
    @DisplayName("ssl.enabled / ssl.bundle kosong → dianggap TLS nonaktif, tetap DIGAGALKAN")
    void sslKosongDianggapNonaktif() {
        MockEnvironment e = env("rahasia", HOST_REMOTE);
        e.setProperty(PemeriksaRedis.PROPERTI_SSL_ENABLED, "");
        e.setProperty(PemeriksaRedis.PROPERTI_SSL_BUNDLE, "");
        assertThatThrownBy(() -> new PemeriksaRedis(e).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("issue #502");
    }

    // -------------------------------------------- guard TLS lewat URL (#502)

    /**
     * {@code spring.data.redis.url} menang atas {@code host}/{@code port}/{@code password}:
     * Boot memakai URL apa adanya. Tanpa membaca URL, penjaga melihat host default
     * {@code localhost} dan meloloskan plaintext ke host remote tanpa suara.
     */
    @Test
    @DisplayName("URL redis:// ke host remote → DIGAGALKAN walau host=localhost")
    void urlRemotePlaintextDitolak() {
        MockEnvironment e = env("rahasia", "localhost");
        e.setProperty(PemeriksaRedis.PROPERTI_URL, "redis://" + HOST_REMOTE + ":6379/0");
        assertThatThrownBy(() -> new PemeriksaRedis(e).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(HOST_REMOTE)
                .hasMessageContaining("issue #502");
    }

    @Test
    @DisplayName("URL rediss:// ke host remote → lolos (TLS aktif lewat skema)")
    void urlRedissBoleh() {
        MockEnvironment e = env("rahasia", "localhost");
        e.setProperty(PemeriksaRedis.PROPERTI_URL, "rediss://" + HOST_REMOTE + ":6380/0");
        assertThatCode(() -> new PemeriksaRedis(e).periksa()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("URL redis:// ke loopback → lolos (satu mesin)")
    void urlLoopbackBoleh() {
        MockEnvironment e = env("rahasia", null);
        e.setProperty(PemeriksaRedis.PROPERTI_URL, "redis://127.0.0.1:6379/0");
        assertThatCode(() -> new PemeriksaRedis(e).periksa()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("hostDariUrl mengambil host; URL rusak diperlakukan non-loopback (fail-closed)")
    void hostDariUrl() {
        assertThat(PemeriksaRedis.hostDariUrl("redis://" + HOST_REMOTE + ":6379/0"))
                .isEqualTo(HOST_REMOTE);
        assertThat(PemeriksaRedis.hostDariUrl("rediss://pengguna:rahasia@" + HOST_REMOTE + ":6380"))
                .isEqualTo(HOST_REMOTE);
        assertThat(PemeriksaRedis.hostDariUrl("redis://127.0.0.1:6379")).isEqualTo("127.0.0.1");
        assertThat(PemeriksaRedis.hostLokal(PemeriksaRedis.hostDariUrl("redis://localhost:6379/0")))
                .isTrue();
        // Teks rusak tidak boleh diam-diam jadi "localhost".
        assertThat(PemeriksaRedis.hostLokal(PemeriksaRedis.hostDariUrl("bukan-url")))
                .isFalse();
    }
}
