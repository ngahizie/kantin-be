package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Penjaga {@code .env.example}: {@code MINIO_URL_FINAL} harus <b>kosong</b>
 * (issue #545 / SEC-O08).
 *
 * <p><b>Masalah yang dicegah:</b> bila diisi, {@code StorageService.susunUrl()}
 * mengembalikan URL absolut dan FE memakainya langsung ({@code res.url}),
 * sehingga gambar diambil dari MinIO — melewati {@code /api/storage/file} yang
 * menjadi satu-satunya penegak isolasi tenant. Agar URL itu berfungsi, bucket
 * harus public-read: seluruh objek (termasuk {@code nota} dan foto siswa) bisa
 * dibaca siapa pun yang tahu path-nya.
 *
 * <p>Sebelum perbaikan ini {@code .env.example} mengirim
 * {@code MINIO_URL_FINAL=http://localhost:9000/kantin/} aktif, jadi deployment
 * baru yang menyalin berkas itu apa adanya langsung menuju konfigurasi bocor.
 */
@DisplayName(".env.example: MINIO_URL_FINAL kosong (#545)")
class EnvExampleUrlFinalTest {

    private static final Path ENV_EXAMPLE = Path.of(".env.example");

    @Test
    @DisplayName("MINIO_URL_FINAL dikirim kosong, bukan URL absolut")
    void urlFinalKosong() throws Exception {
        assertThat(ENV_EXAMPLE)
                .as(".env.example wajib ada di root repo")
                .exists();

        Matcher m = Pattern.compile("(?m)^MINIO_URL_FINAL=(.*)$")
                .matcher(Files.readString(ENV_EXAMPLE));
        assertThat(m.find())
                .as("MINIO_URL_FINAL wajib ada di .env.example")
                .isTrue();

        assertThat(m.group(1).trim())
                .as("nilai MINIO_URL_FINAL harus kosong — mengisinya membuat gambar diambil "
                        + "langsung dari MinIO, melewati /api/storage/file (isolasi tenant)")
                .isEmpty();
    }

    @Test
    @DisplayName("komentarnya menjelaskan risiko bila diisi")
    void komentarMenjelaskanRisiko() throws Exception {
        String isi = Files.readString(ENV_EXAMPLE).toLowerCase();

        assertThat(isi)
                .as("komentar .env.example harus menyebut isolasi tenant & syarat bucket public-read")
                .contains("isolasi tenant")
                .contains("public-read");
    }
}
