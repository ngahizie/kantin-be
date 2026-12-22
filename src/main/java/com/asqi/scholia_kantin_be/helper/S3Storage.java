package com.asqi.scholia_kantin_be.helper;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Object storage MinIO/S3 untuk foto menu & nota barang masuk, dengan
 * fallback ke {@link LocalStorage} saat kredensial MinIO belum diisi
 * (development/demo tanpa MinIO berjalan).
 *
 * <p>Parity dengan admin-be (helper/S3Storage). Lihat AGENTS.md §2.
 *
 * <p><b>Lazy init:</b> klien MinIO baru dibuat saat benar-benar dipakai.
 * Saat kredensial kosong <b>atau masih placeholder</b> (mis. {@code <GANTI_...>}
 * dari file contoh), {@link LocalStorage} dipakai agar aplikasi tetap
 * bisa menyimpan/membaca berkas di direktori lokal tanpa MinIO.
 */
@Service
@Slf4j
public class S3Storage {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(
        ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg",
        ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx",
        ".mp4", ".mp3", ".zip"
    );

    /**
     * Content-Type ditentukan server-side dari ekstensi yang sudah lolos
     * allowlist. Jangan memakai {@code file.getContentType()} dari klien:
     * berkas {@code .png} dengan header {@code text/html} bisa menjadi stored
     * XSS bila bucket MinIO publik (M-02).
     */
    private static final Map<String, String> CONTENT_TYPE_BY_EXTENSION = Map.ofEntries(
        Map.entry(".jpg", "image/jpeg"),
        Map.entry(".jpeg", "image/jpeg"),
        Map.entry(".png", "image/png"),
        Map.entry(".gif", "image/gif"),
        Map.entry(".webp", "image/webp"),
        // SVG sengaja TIDAK dipetakan ke image/svg+xml: berkas SVG bisa memuat
        // <script> dan dieksekusi bila dibuka langsung dari bucket publik.
        // octet-stream membuat browser mengunduhnya, bukan merendernya.
        Map.entry(".svg", "application/octet-stream"),
        Map.entry(".pdf", "application/pdf"),
        Map.entry(".doc", "application/msword"),
        Map.entry(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry(".xls", "application/vnd.ms-excel"),
        Map.entry(".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry(".ppt", "application/vnd.ms-powerpoint"),
        Map.entry(".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry(".mp4", "video/mp4"),
        Map.entry(".mp3", "audio/mpeg"),
        Map.entry(".zip", "application/zip")
    );

    /**
     * Nilai contoh yang tidak boleh diperlakukan sebagai kredensial asli.
     * Berasal dari {@code .env.example} / {@code application-local.properties.example}.
     */
    private static final Set<String> NILAI_PLACEHOLDER = Set.of(
        "changeme", "change-me", "todo", "xxx", "placeholder",
        "your-key", "yourkey", "your-access-key", "your-secret-key",
        "minio-access-key", "minio-secret-key"
    );

    private final String url;
    private final String accessKey;
    private final String secretKey;

    /** Dapat dipakai bila kredensial MinIO kosong. */
    private final LocalStorage localStorage;

    /** Klien dibuat malas (double-checked locking) pada pemakaian pertama. */
    private volatile MinioClient client;

    /** Penanda bucket tujuan sudah dipastikan ada (dicek sekali per instance). */
    private volatile boolean bucketSiap;

    @Value("${minio.bucket-name}")
    private String bucketName;

    /**
     * Buat bucket otomatis bila belum ada. Default {@code false} (#540): kredensial
     * aplikasi yang least-privilege tidak punya hak {@code s3:CreateBucket}/
     * {@code s3:ListBucket}, jadi bucket wajib dibuat lewat provisioning
     * (console/`mc mb`). Aktifkan hanya di lokal.
     */
    @Value("${minio.buat-bucket-otomatis:false}")
    private boolean buatBucketOtomatis;

    public S3Storage(@Value("${minio.url}") String url,
                     @Value("${minio.access-key}") String accessKey,
                     @Value("${minio.secret-key}") String secretKey,
                     LocalStorage localStorage) {
        this.url = url;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.localStorage = localStorage;

        if (kredensialTerisi(accessKey) && kredensialTerisi(secretKey)) {
            log.info("S3Storage: MinIO diaktifkan (endpoint={})", url);
        } else {
            log.info("S3Storage: kredensial MinIO kosong/placeholder — pakai LocalStorage fallback");
        }
    }

    /**
     * Apakah nilai kredensial benar-benar diisi?
     *
     * <p>Nilai kosong <b>dan</b> nilai contoh diperlakukan sama: belum dikonfigurasi.
     * Tanpa ini, menyalin {@code .env.example} apa adanya (mis. {@code <GANTI_MINIO_ACCESS_KEY>})
     * membuat aplikasi mencoba menghubungi MinIO yang tidak berjalan, lalu unggah gagal —
     * padahal fallback {@link LocalStorage} tersedia dan cukup untuk lokal/demo.
     *
     * @param nilai nilai konfigurasi mentah ({@code minio.access-key}/{@code minio.secret-key})
     * @return {@code true} bila nilai bisa dipakai sebagai kredensial asli
     */
    // Public sejak #541: PemeriksaKredensialStorage memakai predikat yang SAMA
    // agar aturan "apa itu placeholder" tidak bercabang dua tempat.
    public static boolean kredensialTerisi(String nilai) {
        if (nilai == null || nilai.isBlank()) {
            return false;
        }
        String bersih = nilai.trim().toLowerCase(Locale.ROOT);
        if (bersih.startsWith("<") && bersih.endsWith(">")) {
            return false; // placeholder bergaya <GANTI_...>
        }
        if (bersih.contains("ganti")) {
            return false; // placeholder berbahasa Indonesia
        }
        return !NILAI_PLACEHOLDER.contains(bersih);
    }

    /** @return klien MinIO siap pakai; null bila fallback aktif. */
    private MinioClient client() {
        MinioClient local = this.client;
        if (local == null) {
            synchronized (this) {
                local = this.client;
                if (local == null) {
                    if (!kredensialTerisi(accessKey) || !kredensialTerisi(secretKey)) {
                        return null; // fallback akan dihandle oleh pemanggil
                    }
                    local = MinioClient.builder()
                            .endpoint(url)
                            .credentials(accessKey, secretKey)
                            .build();
                    this.client = local;
                }
            }
        }
        return local;
    }

    private boolean useLocalStorage() {
        return client() == null;
    }

    /**
     * Pastikan bucket tujuan ada, buat bila belum — <b>hanya bila</b>
     * {@code minio.buat-bucket-otomatis=true} (#540).
     *
     * <p>Default {@code false}: aplikasi memakai kredensial least-privilege yang
     * tidak boleh punya hak {@code s3:CreateBucket}/{@code s3:ListBucket}; bucket
     * dibuat lewat provisioning (README-DEV.md §5). Pemeriksaan/pembuatan
     * dilakukan sekali per instance lalu di-cache pada {@link #bucketSiap}.
     *
     * @param klien klien MinIO aktif
     * @throws Exception bila pemeriksaan/pembuatan bucket gagal (mis. kredensial
     *                   tidak berhak membuat bucket) — kesalahan ini tetap
     *                   dilaporkan ke pemanggil, bukan ditelan
     */
    void pastikanBucket(MinioClient klien) throws Exception {
        if (!buatBucketOtomatis || bucketSiap) {
            return;
        }
        synchronized (this) {
            if (bucketSiap) {
                return;
            }
            boolean ada = klien.bucketExists(
                    BucketExistsArgs.builder().bucket(bucketName).build());
            if (!ada) {
                klien.makeBucket(MakeBucketArgs.builder().bucket(bucketName).build());
                log.info("S3Storage: bucket '{}' belum ada — dibuat otomatis", bucketName);
            }
            bucketSiap = true;
        }
    }

    private String validateAndExtractExtension(String originalFileName) {
        if (originalFileName == null || !originalFileName.contains(".")) {
            throw new IllegalArgumentException("File harus memiliki ekstensi");
        }
        String ext = originalFileName.substring(originalFileName.lastIndexOf(".")).toLowerCase();
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("Tipe file tidak diizinkan: " + ext);
        }
        return ext;
    }

    /**
     * Petakan ekstensi ke Content-Type tepercaya. Ekstensi tak dikenal menjadi
     * {@code application/octet-stream} agar tidak dieksekusi browser.
     *
     * @param extension ekstensi lowercase berawalan titik
     * @return Content-Type untuk disimpan di object storage
     */
    static String contentTypeUntuk(String extension) {
        return CONTENT_TYPE_BY_EXTENSION.getOrDefault(extension, "application/octet-stream");
    }

    /** Validasi nama objek agar tak bisa keluar dari namespace yang diizinkan (anti path-traversal/IDOR). */
    private void validasiObjectName(String objectName) {
        if (objectName == null || objectName.isBlank()) {
            throw new IllegalArgumentException("Nama objek wajib diisi");
        }
        if (objectName.startsWith("/") || objectName.contains("\\") || objectName.contains("\0")) {
            throw new IllegalArgumentException("Nama objek tidak valid");
        }
        for (String segmen : objectName.split("/")) {
            if (segmen.isEmpty() || segmen.equals(".") || segmen.equals("..")) {
                throw new IllegalArgumentException("Nama objek tidak valid (segmen terlarang)");
            }
            if (!segmen.matches("[A-Za-z0-9._-]+")) {
                throw new IllegalArgumentException("Nama objek memuat karakter tidak diizinkan: " + segmen);
            }
        }
    }

    public String uploadFile(String folderName, MultipartFile file) throws Exception {
        String originalFileName = file.getOriginalFilename();
        if (originalFileName == null) {
            throw new IllegalArgumentException("Nama file tidak boleh null");
        }
        String extension = validateAndExtractExtension(originalFileName);
        String fileName = UUID.randomUUID().toString().replace("-", "") + extension;
        String objectName = folderName + "/" + fileName;
        validasiObjectName(objectName);

        if (useLocalStorage()) {
            return localStorage.uploadFile(folderName, file);
        }

        MinioClient klien = client();
        pastikanBucket(klien);

        try (InputStream inputStream = file.getInputStream()) {
            klien.putObject(
                    PutObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .stream(inputStream, file.getSize(), -1)
                            .contentType(contentTypeUntuk(extension))
                            .build()
            );
            return objectName;
        } catch (ErrorResponseException e) {
            if (e.errorResponse() != null && "NoSuchBucket".equals(e.errorResponse().code())) {
                throw new Exception("Bucket '" + bucketName + "' belum ada di object storage. "
                        + "Buat bucket lewat provisioning (README-DEV.md §5) atau aktifkan "
                        + "minio.buat-bucket-otomatis=true di profil lokal.", e);
            }
            throw new Exception("Error while uploading file to MinIO", e);
        } catch (MinioException e) {
            throw new Exception("Error while uploading file to MinIO", e);
        }
    }

    public void deleteFile(String objectName) throws Exception {
        validasiObjectName(objectName);

        if (useLocalStorage()) {
            localStorage.deleteFile(objectName);
            return;
        }

        client().removeObject(
                RemoveObjectArgs.builder()
                        .bucket(bucketName)
                        .object(objectName)
                        .build()
        );
    }

    public InputStream viewFile(String objectName) throws Exception {
        validasiObjectName(objectName);

        if (useLocalStorage()) {
            return localStorage.viewFile(objectName);
        }

        try {
            GetObjectResponse response = client().getObject(
                    GetObjectArgs.builder()
                            .bucket(bucketName)
                            .object(objectName)
                            .build()
            );
            return new BufferedInputStream(response);
        } catch (ErrorResponseException e) {
            // Objek memang tidak ada → 404, bukan gangguan storage (issue #575).
            // MinIO/S3 memakai kode NoSuchKey; sebagian implementasi S3-compatible
            // memakai NoSuchObject. Keduanya berarti "berkas tidak ada", bukan
            // "MinIO bermasalah", sehingga tidak boleh dibungkus jadi 400/503.
            String kode = e.errorResponse() != null ? e.errorResponse().code() : null;
            if ("NoSuchKey".equals(kode) || "NoSuchObject".equals(kode)) {
                throw new NotFoundEntity("Berkas tidak ditemukan");
            }
            throw new Exception("Gagal mengambil file dari MinIO: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new Exception("Gagal mengambil file dari MinIO: " + e.getMessage(), e);
        }
    }
}