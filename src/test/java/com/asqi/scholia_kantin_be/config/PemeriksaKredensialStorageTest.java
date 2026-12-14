package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga kredensial object storage (issue #541).
 *
 * <p>Yang dijaga bukan "apakah MinIO bisa dihubungi", melainkan satu hal yang
 * mudah lolos tanpa terlihat: di profil produksi, kredensial kosong/placeholder
 * membuat aplikasi <b>diam-diam</b> memakai {@code LocalStorage}, sehingga
 * unggah nota ditulis ke disk container dan hilang saat container dibuat ulang.
 */
@DisplayName("PemeriksaKredensialStorage — tolak placeholder di profil produksi (#541)")
class PemeriksaKredensialStorageTest {

    private static MockEnvironment env(String profil, String accessKey, String secretKey) {
        MockEnvironment e = new MockEnvironment();
        e.setActiveProfiles(profil);
        if (accessKey != null) {
            e.setProperty("minio.access-key", accessKey);
        }
        if (secretKey != null) {
            e.setProperty("minio.secret-key", secretKey);
        }
        return e;
    }

    @Test
    @DisplayName("profil staging + placeholder → start digagalkan, pesan menyebut berkas secret")
    void stagingPlaceholderGagal() {
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(
                env("staging", "<GANTI_MINIO_ACCESS_KEY>", "<GANTI_MINIO_SECRET_KEY>"));

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minio.access-key")
                .hasMessageContaining("minio.secret-key")
                .hasMessageContaining("siapkan-secret-minio.sh");
    }

    @Test
    @DisplayName("profil produksi + nilai kosong → gagal")
    void produksiKosongGagal() {
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(env("produksi", "", ""));

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minio.access-key");
    }

    @Test
    @DisplayName("default bawaan image MinIO (minioadmin) ditolak di produksi, tetap boleh di lokal")
    void placeholderLainDitolak() {
        // minioadmin sengaja TIDAK dianggap placeholder oleh S3Storage (dipakai dev
        // lokal), jadi penolakannya harus datang dari pemeriksa produksi.
        assertThatThrownBy(() -> new PemeriksaKredensialStorage(
                env("prod", "minioadmin", "minioadmin")).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("default bawaan image MinIO");

        assertThatThrownBy(() -> new PemeriksaKredensialStorage(
                env("staging", "kantin", "ganti-password-ini")).periksa())
                .isInstanceOf(IllegalStateException.class);

        // Di lokal, kredensial dev ini tetap diterima agar pengembangan tidak terhambat.
        assertThatCode(() -> new PemeriksaKredensialStorage(
                env("local", "minioadmin", "minioadmin")).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("profil produksi + kredensial asli → lolos")
    void produksiKredensialAsliLolos() {
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(
                env("staging", "a1b2c3d4e5f60718293a4b5c6d7e8f90", "0f1e2d3c4b5a69788796a5b4c3d2e1f0"));

        assertThatCode(pemeriksa::periksa).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("profil lokal/demo/test tidak pernah digagalkan, walau placeholder")
    void profilNonProduksiTidakDigagalkan() {
        for (String profil : new String[] {"local", "demo", "test", "loadtest", "local,loadtest"}) {
            PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(
                    env(profil, "<GANTI_MINIO_ACCESS_KEY>", "<GANTI_MINIO_SECRET_KEY>"));

            assertThatCode(pemeriksa::periksa)
                    .as("profil %s harus tetap bisa start (salinan .env.example)", profil)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("tanpa profil aktif sama sekali → dianggap non-produksi")
    void tanpaProfilTidakDigagalkan() {
        MockEnvironment e = new MockEnvironment();
        e.setProperty("minio.access-key", "");

        assertThatCode(() -> new PemeriksaKredensialStorage(e).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("deteksi profil tidak peka huruf besar/kecil dan spasi")
    void deteksiProfil() {
        assertThat(PemeriksaKredensialStorage.profilProduksi(new String[] {"STAGING"})).isTrue();
        assertThat(PemeriksaKredensialStorage.profilProduksi(new String[] {" local ", "Produksi"})).isTrue();
        assertThat(PemeriksaKredensialStorage.profilProduksi(new String[] {"local", "test"})).isFalse();
        assertThat(PemeriksaKredensialStorage.profilProduksi(null)).isFalse();
    }
}
