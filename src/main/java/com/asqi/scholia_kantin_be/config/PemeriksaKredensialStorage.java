package com.asqi.scholia_kantin_be.config;

import com.asqi.scholia_kantin_be.helper.S3Storage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
 * <p>Karena itu pemeriksa ini <b>fail-closed</b>: aplikasi menolak start bila
 * {@code minio.access-key}/{@code minio.secret-key} kosong, placeholder, atau
 * default bawaan image — <b>kecuali</b> seluruh profil aktif termasuk daftar
 * pengecualian dev ({@code kantin.storage.dikecualikan-profil}, default
 * {@code local,test,demo,loadtest}). Profil yang tidak dikenal (mis. nama profil
 * server/sekolah) karena itu <b>tetap diperiksa</b> — versi pertama pemeriksa ini
 * memakai daftar positif {@code staging/produksi/prod}, sehingga profil tak
 * terdaftar lolos diam-diam ke {@code LocalStorage}; itu justru kegagalan yang
 * mau dicegah (review PR #550).
 *
 * <p>Logika pengecualian mengikuti {@code PemeriksaTlsDatabase.profilDev()}:
 * tanpa profil aktif sama sekali dianggap dev (unit/IT tanpa profil), selain itu
 * <b>semua</b> profil aktif harus ada di daftar pengecualian.
 *
 * <p>Pola mengikuti {@code PemeriksaTopologiDatabase} dan
 * {@code PemeriksaIntegrasiProduksi}: pemeriksaan saat {@code ApplicationReadyEvent},
 * gagal = start digagalkan.
 */
@Component
@Slf4j
public class PemeriksaKredensialStorage {

    /** Default daftar pengecualian dev bila properti tidak diset. */
    static final String DIKECUALIKAN_DEFAULT = "local,test,demo,loadtest";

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

    /** Profil yang dikecualikan (dev/uji); semua profil aktif harus ada di sini. */
    private final List<String> dikecualikanProfil;

    /**
     * Konstruktor Spring. {@code @Autowired} wajib eksplisit karena ada konstruktor
     * kedua untuk unit test di bawah: tanpa penanda ini Spring tidak bisa memilih
     * konstruktor mana yang dipakai dan konteks gagal start (CI PR #550 pada
     * {@code 6c8fa9f}, ketika {@code @RequiredArgsConstructor} ikut membangkitkan
     * konstruktor {@code (Environment, List)} di samping konstruktor ini).
     */
    @Autowired
    public PemeriksaKredensialStorage(Environment environment,
            @Value("${kantin.storage.dikecualikan-profil:" + DIKECUALIKAN_DEFAULT + "}")
            String dikecualikanProfil) {
        this.environment = environment;
        this.dikecualikanProfil = Arrays.stream(dikecualikanProfil.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /** Konstruktor unit test: daftar pengecualian diberikan langsung, tanpa Spring. */
    PemeriksaKredensialStorage(Environment environment, List<String> dikecualikanProfil) {
        this.environment = environment;
        this.dikecualikanProfil = List.copyOf(dikecualikanProfil);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void periksa() {
        if (profilDev(environment.getActiveProfiles(), dikecualikanProfil)) {
            log.info("Penjaga kredensial storage NONAKTIF (profil aktif: {}, dikecualikan: {}). "
                            + "Aktifkan kredensial MinIO asli sebelum deploy ke profil lain (issue #541).",
                    Arrays.toString(environment.getActiveProfiles()), dikecualikanProfil);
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

    /**
     * {@code true} bila konfigurasi ini boleh memakai kredensial placeholder:
     * tanpa profil aktif sama sekali, atau <b>seluruh</b> profil aktif termasuk
     * daftar pengecualian. Profil campuran ({@code local,server}) dan profil tak
     * dikenal ({@code server}) menghasilkan {@code false} — fail-closed.
     */
    static boolean profilDev(String[] profilAktif, List<String> dikecualikan) {
        if (profilAktif == null || profilAktif.length == 0) {
            return true; // unit/IT tanpa profil: pola PemeriksaTlsDatabase.profilDev()
        }
        if (dikecualikan == null || dikecualikan.isEmpty()) {
            return false;
        }
        return Arrays.stream(profilAktif)
                .allMatch(p -> p != null && dikecualikan.stream()
                        .anyMatch(d -> d.equalsIgnoreCase(p.trim())));
    }
}
