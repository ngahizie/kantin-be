package com.asqi.scholia_kantin_be.config.integrasi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga kesiapan integrasi produksi (issue <b>#164</b>) — memastikan
 * kantin-be menolak start bila masih ada {@code *Fallback} / public key RS256
 * belum terpasang, saat {@code kantin.integrasi.wajib-aktif=true}. Tanpa Spring
 * context (cepat).
 */
class PemeriksaIntegrasiProduksiTest {

    /** Properties dengan keenam adapter aktif + base-url terisi. */
    private IntegrasiRestProperties lengkap() {
        IntegrasiRestProperties p = new IntegrasiRestProperties();
        p.setWajibAktif(true);
        isi(p.getBukukas(), "https://admin-be.internal");
        isi(p.getNotifikasi(), "https://mobile-be.internal");
        isi(p.getKartuLookup(), "https://admin-be.internal");
        isi(p.getCariSiswa(), "https://admin-be.internal");
        isi(p.getStatusSiswa(), "https://admin-be.internal");
        isi(p.getUidSiswa(), "https://admin-be.internal");
        isi(p.getAktivasi(), "https://internal-be.internal");
        return p;
    }

    private void isi(IntegrasiRestProperties.Endpoint e, String baseUrl) {
        e.setEnabled(true);
        e.setBaseUrl(baseUrl);
    }

    /** Environment dengan public key RS256 admin & mobile terpasang. */
    private MockEnvironment envKunciLengkap() {
        MockEnvironment e = new MockEnvironment();
        // Profil non-dev: sejak #562 pemeriksaan dilewati di profil dev, jadi
        // uji yang ingin menguji penjaga harus memakai profil produksi.
        e.setActiveProfiles("staging");
        e.setProperty("jwt.admin-public-key", "MIIBIjANBgkq...admin");
        e.setProperty("jwt.mobile-public-key", "MIIBIjANBgkq...mobile");
        return e;
    }

    @Test
    @DisplayName("wajib-aktif=false di profil dev → lolos (dev/demo/test)")
    void nonaktifAman() {
        IntegrasiRestProperties kosong = new IntegrasiRestProperties();
        kosong.setWajibAktif(false); // semua fallback
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("local");
        var pemeriksa = new PemeriksaIntegrasiProduksi(kosong, env);

        assertThatCode(pemeriksa::periksa).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("default wajib-aktif = true (#562, fail-closed)")
    void defaultWajibAktifTrue() {
        assertThat(new IntegrasiRestProperties().isWajibAktif())
                .as("tanpa env var, penjaga integrasi wajib aktif")
                .isTrue();
    }

    @Test
    @DisplayName("#562: wajib-aktif=false di profil non-dev → start DIGAGALKAN")
    void nonaktifDiProfilNonDevGagal() {
        IntegrasiRestProperties p = lengkap();
        p.setWajibAktif(false);

        for (String profil : new String[] {"staging", "produksi", "prod", "local,staging"}) {
            MockEnvironment env = envKunciLengkap();
            env.setActiveProfiles(profil.split(","));
            var pemeriksa = new PemeriksaIntegrasiProduksi(p, env);

            assertThatThrownBy(pemeriksa::periksa)
                    .as("profil %s tidak boleh mematikan penjaga integrasi", profil)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("hanya boleh di profil dev");
        }
    }

    @Test
    @DisplayName("#562: wajib-aktif=false tanpa profil aktif → dianggap dev, lolos")
    void nonaktifTanpaProfilLolos() {
        IntegrasiRestProperties p = new IntegrasiRestProperties();
        p.setWajibAktif(false);

        assertThatCode(() -> new PemeriksaIntegrasiProduksi(p, new MockEnvironment()).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("wajib-aktif=true & lengkap (6 adapter + public key) → start lolos")
    void lengkapLolos() {
        var pemeriksa = new PemeriksaIntegrasiProduksi(lengkap(), envKunciLengkap());

        assertThatCode(pemeriksa::periksa).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("wajib-aktif=true & ada adapter belum aktif → start DIGAGALKAN, sebut nama adapter")
    void adapterBelumAktif() {
        IntegrasiRestProperties p = lengkap();
        p.getBukukas().setEnabled(false); // Buku Kas masih *Fallback
        var pemeriksa = new PemeriksaIntegrasiProduksi(p, envKunciLengkap());

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Buku Kas")
                .hasMessageContaining("bukukas");
    }

    @Test
    @DisplayName("wajib-aktif=true & pencarian siswa belum aktif → DIGAGALKAN")
    void pencarianSiswaBelumAktif() {
        IntegrasiRestProperties p = lengkap();
        p.getCariSiswa().setEnabled(false);
        var pemeriksa = new PemeriksaIntegrasiProduksi(p, envKunciLengkap());

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Pencarian siswa")
                .hasMessageContaining("cari-siswa");
    }

    @Test
    @DisplayName("wajib-aktif=true & adapter aktif tapi base-url kosong → DIGAGALKAN")
    void baseUrlKosong() {
        IntegrasiRestProperties p = lengkap();
        p.getNotifikasi().setBaseUrl("");
        var pemeriksa = new PemeriksaIntegrasiProduksi(p, envKunciLengkap());

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Notifikasi")
                .hasMessageContaining("base-url");
    }

    @Test
    @DisplayName("wajib-aktif=true & public key RS256 admin kosong → DIGAGALKAN")
    void kunciAdminKosong() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("staging");
        env.setProperty("jwt.mobile-public-key", "MIIBIjANBgkq...mobile"); // admin kosong
        var pemeriksa = new PemeriksaIntegrasiProduksi(lengkap(), env);

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("admin-be");
    }

    @Test
    @DisplayName("wajib-aktif=true & public key RS256 mobile kosong → DIGAGALKAN")
    void kunciMobileKosong() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("staging");
        env.setProperty("jwt.admin-public-key", "MIIBIjANBgkq...admin"); // mobile kosong
        var pemeriksa = new PemeriksaIntegrasiProduksi(lengkap(), env);

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mobile-be");
    }

    @Test
    @DisplayName("profil non-dev + wajib-aktif & shim login dev aktif → DIGAGALKAN (#560)")
    void shimDevAktifDigagalkan() {
        MockEnvironment env = envKunciLengkap();
        env.setActiveProfiles("prod");
        env.setProperty("kantin.dev-login.enabled", "true");
        var pemeriksa = new PemeriksaIntegrasiProduksi(lengkap(), env);

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kantin.dev-login.enabled=true")
                .hasMessageContaining("wajib-aktif=true");
    }

    @Test
    @DisplayName("profil dev (local) → penjaga dilewati, shim login dev tetap boleh (#560/#562)")
    void shimDevDiProfilDevLolos() {
        // Di profil dev shim memang disengaja hidup (DevLoginController @Profile("local"));
        // penjaga produksi dilewati lebih dulu (#562) sehingga tidak menggagalkan start.
        MockEnvironment env = envKunciLengkap();
        env.setActiveProfiles("local");
        env.setProperty("kantin.dev-login.enabled", "true");
        var pemeriksa = new PemeriksaIntegrasiProduksi(lengkap(), env);

        assertThatCode(pemeriksa::periksa).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("#561: base-url http:// non-loopback saat wajib-aktif → start DIGAGALKAN")
    void httpNonLoopbackDigagalkan() {
        IntegrasiRestProperties p = lengkap();
        p.getBukukas().setBaseUrl("http://admin-be.internal");
        var pemeriksa = new PemeriksaIntegrasiProduksi(p, envKunciLengkap());

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Buku Kas")
                .hasMessageContaining("http:// non-loopback")
                .hasMessageContaining("wajib https");
    }

    @Test
    @DisplayName("#561: base-url https:// lolos")
    void httpsLolos() {
        assertThatCode(() -> new PemeriksaIntegrasiProduksi(lengkap(), envKunciLengkap()).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("#561: http://localhost di profil dev → lolos")
    void httpLoopbackDiProfilDevLolos() {
        IntegrasiRestProperties p = lengkap();
        p.getBukukas().setBaseUrl("http://localhost:8081");
        MockEnvironment env = envKunciLengkap();
        env.setActiveProfiles("local");

        assertThatCode(() -> new PemeriksaIntegrasiProduksi(p, env).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("#561: helper httpNonLoopback — loopback & https aman, host lain ditolak")
    void helperHttpNonLoopback() {
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("https://admin-be.internal")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://localhost:8081")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://127.0.0.1:8081")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://[::1]:8081")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://admin-be.internal")).isTrue();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://10.0.0.5:8081/api")).isTrue();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://localhost.evil.com")).isTrue();
        // review #568: userinfo tidak boleh membuat host loopback palsu lolos
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://localhost:8081@evil.com/path"))
                .isTrue();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://127.0.0.1@evil.com")).isTrue();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://user@evil.com:8080")).isTrue();
        // userinfo ke host loopback tetap diizinkan (host sebenarnya loopback)
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://user:pass@localhost:8081")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("http://localhost?x=1")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback("")).isFalse();
        assertThat(PemeriksaIntegrasiProduksi.httpNonLoopback(null)).isFalse();
    }
}
