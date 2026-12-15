package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Penjaga image object storage dipatok <b>digest</b> (issue #542).
 *
 * <p><b>Masalah yang dicegah:</b> {@code image: cleanstart/minio:latest} di
 * {@code _local-run/docker-compose.apps.yml} tidak reproducible dan tidak bisa
 * dipindai. MinIO Community Edition sejak Okt 2025 source-only dan repo-nya
 * diarsipkan (Apr 2026); image resmi {@code minio/minio} sudah dihapus dari
 * Docker Hub. Lebih buruk lagi, image lama tidak punya metadata OS maupun
 * buildinfo modul Go sehingga Trivy melaporkan <i>"Not scanned"</i> — gate CI
 * hijau <b>tanpa data</b> (pelajaran yang sama dengan #531).
 *
 * <p><b>Aturan yang ditegakkan:</b>
 * <ol>
 *   <li>{@code env.MINIO_IMAGE} di {@code .github/workflows/ci.yml} berbentuk
 *       {@code <repo>@sha256:<64 hex>} — bukan tag yang bisa bergeser.</li>
 *   <li>Service MinIO di {@code _local-run/*.yml} (bila direktori itu ada, yaitu
 *       di mesin dev) memakai digest yang <b>sama persis</b> dengan pin CI.
 *       Di CI direktori itu tidak ada → di-skip lewat {@link Assumptions}.</li>
 *   <li>{@code README-DEV.md} menyebut digest yang sama, supaya perintah
 *       {@code docker run} di dokumen tidak menunjuk image lain.</li>
 * </ol>
 *
 * <p>Yang tidak bisa dibuktikan uji ini: isi image yang benar-benar berjalan di
 * mesin dev. Itu diverifikasi manual dengan
 * {@code docker inspect kantin-minio --format '{{.Image}}'} (lihat README-DEV §5).
 */
@DisplayName("Image object storage dipatok digest (#542)")
class ComposeImageDigestTest {

    /** Satu-satunya bentuk yang diterima: repo@sha256:<64 heksadesimal kecil>. */
    private static final String POLA_DIGEST = "^[a-z0-9][a-z0-9./_-]*@sha256:[0-9a-f]{64}$";

    private static final Path CI = Path.of(".github", "workflows", "ci.yml");
    private static final Path README = Path.of("README-DEV.md");

    @Test
    @DisplayName("ci.yml mematok image object storage dengan digest, bukan tag")
    void pinCiBerupaDigest() throws Exception {
        assertThat(pinCi())
                .as("env.MINIO_IMAGE di %s harus berbentuk <repo>@sha256:<64 hex>", CI)
                .matches(POLA_DIGEST);
    }

    @Test
    @DisplayName("service MinIO di _local-run memakai digest yang sama dengan pin CI")
    void composeLocalRunMemakaiDigestYangSama() throws Exception {
        List<Path> berkas = berkasComposeLocalRun();
        Assumptions.assumeFalse(berkas.isEmpty(),
                "_local-run/ tidak ada di mesin ini — verifikasi 'docker inspect' tetap wajib (README-DEV §5)");

        String pin = pinCi();
        List<String> pelanggaran = new ArrayList<>();
        for (Path p : berkas) {
            for (Map.Entry<String, Object> layanan : layanan(muat(p)).entrySet()) {
                if (!layananMinio(layanan.getKey(), layanan.getValue())) {
                    continue;
                }
                Object image = ((Map<?, ?>) layanan.getValue()).get("image");
                String nilai = image == null ? "" : image.toString().trim();
                if (!nilai.contains("@sha256:")) {
                    pelanggaran.add(p.getFileName() + " [" + layanan.getKey() + "] bukan digest: " + nilai);
                } else if (!nilai.equals(pin)) {
                    pelanggaran.add(p.getFileName() + " [" + layanan.getKey() + "] beda dengan pin CI: "
                            + nilai + " != " + pin);
                }
            }
        }

        assertThat(pelanggaran)
                .as("image object storage wajib memakai digest yang sama dengan env.MINIO_IMAGE (issue #542): %s",
                        pelanggaran)
                .isEmpty();
    }

    @Test
    @DisplayName("README-DEV menyebut digest yang sama dengan pin CI")
    void readmeMenyebutDigestYangSama() throws Exception {
        String pin = pinCi();
        assertThat(Files.readString(README))
                .as("README-DEV.md harus menyebut digest %s supaya perintah docker run tidak menunjuk image lain", pin)
                .contains(pin);
    }

    // ---------------------------------------------------------------- isi

    /** Pin tunggal di {@code env:} workflow CI — sumber kebenaran untuk uji ini. */
    @SuppressWarnings("unchecked")
    private static String pinCi() throws Exception {
        Object isi = new Yaml().load(Files.readString(CI));
        assertThat(isi).as("%s harus berupa mapping YAML", CI).isInstanceOf(Map.class);
        Object env = ((Map<String, Object>) isi).get("env");
        assertThat(env).as("%s wajib punya blok env:", CI).isInstanceOf(Map.class);
        Object pin = ((Map<String, Object>) env).get("MINIO_IMAGE");
        assertThat(pin).as("env.MINIO_IMAGE wajib ada di %s", CI).isNotNull();
        return String.valueOf(pin).trim();
    }

    /**
     * Berkas compose di {@code ../_local-run/} (di luar repo, hanya ada di mesin
     * dev). Kosong berarti direktori tidak ada → uji di-skip.
     */
    private static List<Path> berkasComposeLocalRun() throws Exception {
        Path dir = Path.of("..", "_local-run");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> isi = Files.list(dir)) {
            return isi
                    .filter(p -> p.getFileName().toString().matches("docker-compose.*\\.ya?ml"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        }
    }

    /** Service object storage: dikenali dari nama service atau nama image. */
    private static boolean layananMinio(String nama, Object layanan) {
        if (!(layanan instanceof Map<?, ?> peta)) {
            return false;
        }
        Object image = peta.get("image");
        return nama.toLowerCase().contains("minio")
                || (image != null && image.toString().toLowerCase().contains("minio"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> muat(Path berkas) throws Exception {
        // Tag lokal compose (`!override`, `!reset`) bukan YAML standar dan tidak
        // dikenal SnakeYAML — normalkan dulu seperti ComposePortLoopbackTest.
        String teks = Files.readString(berkas)
                .replace("!override", "")
                .replace("!reset", "");
        Object isi = new Yaml().load(teks);
        assertThat(isi).as("%s harus berupa mapping YAML", berkas.getFileName()).isInstanceOf(Map.class);
        return (Map<String, Object>) isi;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> layanan(Map<String, Object> isi) {
        Object services = isi.get("services");
        assertThat(services).as("compose wajib punya blok services").isInstanceOf(Map.class);
        return (Map<String, Object>) services;
    }
}
