package com.asqi.scholia_kantin_be.config;

import com.asqi.scholia_kantin_be.helper.S3Storage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Penjaga kredensial object storage (MinIO/S3) di profil produksi — issue <b>#541</b>
 * (audit object storage SEC-O03).
 *
 * <p><b>Masalah yang dicegah:</b> {@link S3Storage} memperlakukan kredensial kosong
 * <i>dan</i> placeholder ({@code <GANTI_MINIO_ACCESS_KEY>}, {@code minioadmin})
 * sebagai "belum dikonfigurasi" lalu diam-diam jatuh ke {@code LocalStorage}.
 * Untuk lokal/demo itu benar (fallback memang disengaja), tetapi di
 * staging/produksi akibatnya berbeda: unggah nota/foto ditulis ke disk container
 * yang <b>hilang saat container dibuat ulang</b>, tanpa satu pun error di startup.
 *
 * <p>Karena itu pemeriksa ini <b>fail-closed</b> di profil produksi: aplikasi
 * menolak start bila {@code minio.access-key}/{@code minio.secret-key} kosong
 * atau masih placeholder. Di profil lain (dev/demo/test) hanya dicatat INFO,
 * supaya salinan {@code .env.example} tidak mematahkan pengembangan lokal.
 *
 * <p>Pola mengikuti {@code PemeriksaTopologiDatabase} dan
 * {@code PemeriksaIntegrasiProduksi}: pemeriksaan saat {@code ApplicationReadyEvent},
 * gagal = start digagalkan.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PemeriksaKredensialStorage {

    /**
     * Profil yang dianggap "produksi" untuk pemeriksaan ini.
     *
     * <p>Daftar positif (bukan "semua kecuali local") agar profil uji
     * ({@code test}, {@code local}, {@code demo}, {@code loadtest}) tidak pernah
     * ikut gagal — banyak IT menjalankan aplikasi dengan profil tersebut dan
     * tidak berurusan dengan MinIO.
     */
    static final List<String> PROFIL_PRODUKSI = List.of("staging", "produksi", "production", "prod");

    /**
     * Kredensial default bawaan image MinIO.
     *
     * <p>Sengaja <b>tidak</b> dimasukkan ke {@code S3Storage.kredensialTerisi}:
     * di lokal, memakai {@code minioadmin} untuk container dev adalah pilihan sah
     * dan sudah dikunci uji ({@code S3StorageKredensialTest}). Yang tidak boleh
     * adalah membawanya ke produksi — dan itulah yang diperiksa di sini.
     */
    static final List<String> KREDENSIAL_DEFAULT = List.of("minioadmin", "minioadmin123");

    private final Environment environment;

    @EventListener(ApplicationReadyEvent.class)
    public void periksa() {
        if (!profilProduksi(environment.getActiveProfiles())) {
            log.info("Penjaga kredensial storage NONAKTIF (profil aktif: {}). "
                            + "Pemeriksaan hanya berjalan di profil {} (issue #541).",
                    Arrays.toString(environment.getActiveProfiles()), PROFIL_PRODUKSI);
            return;
        }

        String accessKey = environment.getProperty("minio.access-key");
        String secretKey = environment.getProperty("minio.secret-key");

        List<String> masalah = new ArrayList<>();
        if (!S3Storage.kredensialTerisi(accessKey)) {
            masalah.add("minio.access-key kosong atau masih placeholder "
                    + "(MINIO_ACCESS_KEY / kantin.storage.* — pakai berkas secret, lihat README-DEV §5)");
        } else if (kredensialDefault(accessKey)) {
            masalah.add("minio.access-key memakai default bawaan image MinIO "
                    + "(MINIO_ACCESS_KEY) — ganti dengan kredensial asli");
        }
        if (!S3Storage.kredensialTerisi(secretKey)) {
            masalah.add("minio.secret-key kosong atau masih placeholder "
                    + "(MINIO_SECRET_KEY / kantin.storage.* — pakai berkas secret, lihat README-DEV §5)");
        } else if (kredensialDefault(secretKey)) {
            masalah.add("minio.secret-key memakai default bawaan image MinIO "
                    + "(MINIO_SECRET_KEY) — ganti dengan kredensial asli");
        }

        if (!masalah.isEmpty()) {
            throw new IllegalStateException(
                    "Kredensial object storage BELUM siap untuk profil produksi: "
                            + String.join("; ", masalah)
                            + ". Tanpa kredensial asli, unggah nota/foto jatuh ke LocalStorage "
                            + "(hilang saat container dibuat ulang) tanpa error apa pun. "
                            + "Buat berkas secret dengan scripts/siapkan-secret-minio.sh (issue #541).");
        }

        log.info("Penjaga kredensial storage: MinIO aktif dengan kredensial asli (issue #541).");
    }

    /** {@code true} bila nilai masih kredensial default bawaan image MinIO. */
    static boolean kredensialDefault(String nilai) {
        return nilai != null
                && KREDENSIAL_DEFAULT.contains(nilai.trim().toLowerCase(Locale.ROOT));
    }

    /** {@code true} bila salah satu profil aktif termasuk daftar produksi (case-insensitive). */
    static boolean profilProduksi(String[] profilAktif) {
        if (profilAktif == null) {
            return false;
        }
        for (String p : profilAktif) {
            if (p != null && PROFIL_PRODUKSI.contains(p.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
