package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji penjaga kredensial object storage (issue #541).
 *
 * <p>Yang dijaga bukan "apakah MinIO bisa dihubungi", melainkan satu hal yang
 * mudah lolos tanpa terlihat: kredensial kosong/placeholder membuat aplikasi
 * <b>diam-diam</b> memakai {@code LocalStorage}, sehingga unggah nota ditulis ke
 * disk container dan hilang saat container dibuat ulang.
 *
 * <p>Sejak review PR #550 aturannya <b>fail-closed</b>: yang dibebaskan hanya
 * profil dev yang disebut eksplisit ({@code local,test,demo,loadtest}), sehingga
 * profil tak dikenal seperti {@code server} tetap diperiksa.
 */
@DisplayName("PemeriksaKredensialStorage — tolak placeholder di luar profil dev (#541)")
class PemeriksaKredensialStorageTest {

    private static final List<String> DIKECUALIKAN = List.of("local", "test", "demo", "loadtest");

    private static MockEnvironment env(String profil, String accessKey, String secretKey) {
        MockEnvironment e = new MockEnvironment();
        // Spring memecah "local,loadtest" menjadi dua profil; MockEnvironment
        // tidak, jadi pecah di sini agar perilakunya sama dengan runtime.
        e.setActiveProfiles(profil.split(","));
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
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(env("staging", "<GANTI_MINIO_ACCESS_KEY>", "<GANTI_MINIO_SECRET_KEY>"), DIKECUALIKAN);

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minio.access-key")
                .hasMessageContaining("minio.secret-key")
                .hasMessageContaining("siapkan-secret-minio.sh");
    }

    @Test
    @DisplayName("profil produksi + nilai kosong → gagal")
    void produksiKosongGagal() {
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(env("produksi", "", ""), DIKECUALIKAN);

        assertThatThrownBy(pemeriksa::periksa)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minio.access-key");
    }

    @Test
    @DisplayName("default bawaan image MinIO (minioadmin) ditolak di produksi, tetap boleh di lokal")
    void placeholderLainDitolak() {
        // minioadmin sengaja TIDAK dianggap placeholder oleh S3Storage (dipakai dev
        // lokal), jadi penolakannya harus datang dari pemeriksa produksi.
        assertThatThrownBy(() -> new PemeriksaKredensialStorage(env("prod", "minioadmin", "minioadmin"), DIKECUALIKAN).periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("default bawaan image MinIO");

        assertThatThrownBy(() -> new PemeriksaKredensialStorage(env("staging", "kantin", "ganti-password-ini"), DIKECUALIKAN).periksa())
                .isInstanceOf(IllegalStateException.class);

        // Di lokal, kredensial dev ini tetap diterima agar pengembangan tidak terhambat.
        assertThatCode(() -> new PemeriksaKredensialStorage(env("local", "minioadmin", "minioadmin"), DIKECUALIKAN).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("profil produksi + kredensial asli → lolos")
    void produksiKredensialAsliLolos() {
        PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(env("staging", "a1b2c3d4e5f60718293a4b5c6d7e8f90", "0f1e2d3c4b5a69788796a5b4c3d2e1f0"), DIKECUALIKAN);

        assertThatCode(pemeriksa::periksa).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("profil dev (local/demo/test/loadtest) tidak digagalkan, walau placeholder")
    void profilDevTidakDigagalkan() {
        for (String profil : new String[] {"local", "demo", "test", "loadtest", "local,loadtest"}) {
            PemeriksaKredensialStorage pemeriksa = new PemeriksaKredensialStorage(env(profil, "<GANTI_MINIO_ACCESS_KEY>", "<GANTI_MINIO_SECRET_KEY>"), DIKECUALIKAN);

            assertThatCode(pemeriksa::periksa)
                    .as("profil %s harus tetap bisa start (salinan .env.example)", profil)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("tanpa profil aktif sama sekali → dianggap dev (pola PemeriksaTlsDatabase)")
    void tanpaProfilDianggapDev() {
        MockEnvironment e = new MockEnvironment();
        e.setProperty("minio.access-key", "");

        assertThatCode(() -> new PemeriksaKredensialStorage(e, String.join(",", DIKECUALIKAN)).periksa())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("predikat profil: kosong = dev; SEMUA profil aktif harus termasuk daftar")
    void predikatProfil() {
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {}, DIKECUALIKAN)).isTrue();
        assertThat(PemeriksaKredensialStorage.profilDev(null, DIKECUALIKAN)).isTrue();
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {"LOCAL"}, DIKECUALIKAN)).isTrue();
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {"local", "test"}, DIKECUALIKAN))
                .isTrue();
        // Profil campuran & profil tak dikenal TIDAK dibebaskan (fail-closed, review #550).
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {"local", "server"}, DIKECUALIKAN))
                .isFalse();
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {"server"}, DIKECUALIKAN)).isFalse();
        assertThat(PemeriksaKredensialStorage.profilDev(new String[] {"local"}, List.of())).isFalse();
    }

    @Test
    @DisplayName("profil tak dikenal (server) + placeholder → gagal, bukan lolos diam-diam")
    void profilTakDikenalGagal() {
        // Inti temuan review #550: daftar positif staging/produksi membuat profil
        // apa pun di luar daftar itu fail-open ke LocalStorage.
        assertThatThrownBy(() -> new PemeriksaKredensialStorage(env("server", "", ""), DIKECUALIKAN)
                .periksa())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("minio.access-key");
    }

    @Test
    @DisplayName("profil campuran local,server + placeholder → gagal")
    void profilCampuranGagal() {
        assertThatThrownBy(() -> new PemeriksaKredensialStorage(
                env("local,server", "<GANTI_MINIO_ACCESS_KEY>", "asli-123"), DIKECUALIKAN).periksa())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("daftar pengecualian bisa dikonfigurasi lewat properti")
    void daftarPengecualianKonfigurabel() {
        assertThatCode(() -> new PemeriksaKredensialStorage(
                env("server", "<GANTI_MINIO_ACCESS_KEY>", "x"), "server").periksa())
                .doesNotThrowAnyException();
    }
}
