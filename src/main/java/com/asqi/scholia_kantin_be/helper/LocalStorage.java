package com.asqi.scholia_kantin_be.helper;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.util.Objects.isNull;

/**
 * Implementasi object storage berbasis lokal (fallback untuk demo).
 * File disimpan di ${minio.upload-dir} (default: ./tmp/kantin-uploads).
 * Digunakan saat MinIO/S3 tidak dikonfigurasi atau untuk development/demo.
 */
@Service
@Slf4j
public class LocalStorage {

    private static final Set<String> ALLOWED_EXTENSIONS =
            Set.of(".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg",
                    ".pdf", ".doc", ".docx", ".xls", ".xlsx",
                    ".mp4", ".mp3", ".zip");

    @Value("${minio.bucket-name:kantin}")
    private String bucketName;

    @Value("${minio.upload-dir:./tmp/kantin-uploads}")
    private String uploadDir;

    private Path rootDir;

    /**
     * Dipakai untuk tahu profil aktif & apakah MinIO dikonfigurasi, supaya
     * fallback di profil non-dev bisa memperingatkan bahwa berkas tidak
     * persisten (issue #547). Opsional: tanpa Spring (unit test) nilainya null
     * dan dianggap dev — tidak ada peringatan.
     */
    private Environment environment;

    @Autowired(required = false)
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    public void init() {
        this.rootDir = Path.of(uploadDir);
        Path absolut = rootDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(rootDir);
            if (fallbackTidakPersistenDiProfilNonDev()) {
                // Bukan error: fallback memang sengaja ada untuk demo. Tetapi di
                // profil non-dev, berkas yang ditulis ke sini HILANG saat container
                // dibuat ulang, dan sebelumnya hanya tercatat sebagai INFO biasa.
                log.warn("LocalStorage AKTIF sebagai fallback di profil {}: berkas ditulis ke {} "
                                + "dan TIDAK PERSISTEN (hilang saat container dibuat ulang). "
                                + "Konfigurasikan MinIO (MINIO_ACCESS_KEY/MINIO_SECRET_KEY) atau "
                                + "mount volume untuk direktori itu (issue #547).",
                        profilAktif(), absolut);
            } else {
                log.info("LocalStorage root directory: {}", absolut);
            }
        } catch (IOException e) {
            throw new RuntimeException("Gagal membuat direktori storage lokal: " + uploadDir, e);
        }
    }

    /**
     * {@code true} bila LocalStorage benar-benar menjadi fallback (MinIO tidak
     * dikonfigurasi) di profil yang bukan dev.
     */
    private boolean fallbackTidakPersistenDiProfilNonDev() {
        if (environment == null) {
            return false;
        }
        // Daftar profil dev dibaca dari properti yang SAMA dengan
        // PemeriksaKredensialStorage (#547): kalau operator mengubahnya, kedua
        // penjaga tidak boleh berbeda pendapat soal profil mana yang dev.
        List<String> dev = ProfilDev.daftar(environment.getProperty(ProfilDev.PROPERTI, ProfilDev.DEFAULT));
        if (ProfilDev.apakah(environment.getActiveProfiles(), dev)) {
            return false;
        }
        boolean minioSiap = S3Storage.kredensialTerisi(environment.getProperty("minio.access-key"))
                && S3Storage.kredensialTerisi(environment.getProperty("minio.secret-key"));
        return !minioSiap;
    }

    private String profilAktif() {
        return environment == null ? "-" : Arrays.toString(environment.getActiveProfiles());
    }

    /** Validasi ekstensi file */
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

    /** Validasi nama object (anti path-traversal / IDOR) */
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

    /** Simpan file ke disk lokal */
    public String uploadFile(String folderName, MultipartFile file) throws Exception {
        try {
            String originalFileName = file.getOriginalFilename();
            if (isNull(originalFileName)) {
                throw new IllegalArgumentException("Nama file tidak boleh null");
            }
            String extension = validateAndExtractExtension(originalFileName);
            String fileName = UUID.randomUUID().toString().replace("-", "") + extension;
            String objectName = folderName + "/" + fileName;

            validasiObjectName(objectName);

            Path target = rootDir.resolve(objectName);
            Files.createDirectories(target.getParent());
            try (InputStream inputStream = file.getInputStream()) {
                Files.copy(inputStream, target, StandardCopyOption.REPLACE_EXISTING);
            }

            log.info("File unggah disimpan lokal: {} (tipe: {})", target, file.getContentType());
            return objectName;
        } catch (IOException e) {
            throw new Exception("Gagal menyimpan file ke storage lokal", e);
        }
    }

    /** Hapus file dari disk lokal */
    public void deleteFile(String objectName) throws Exception {
        validasiObjectName(objectName);
        Path filePath = rootDir.resolve(objectName);
        if (Files.exists(filePath)) {
            Files.delete(filePath);
            log.info("File dihapus dari storage lokal: {}", filePath);
        } else {
            log.warn("File tidak ditemukan untuk dihapus: {}", filePath);
        }
    }

    /** Baca input stream file dari disk lokal */
    public InputStream viewFile(String objectName) throws Exception {
        validasiObjectName(objectName);
        Path filePath = rootDir.resolve(objectName);
        if (!Files.isRegularFile(filePath)) {
            // Berkas memang tidak ada → 404 (issue #575), bukan gangguan storage.
            throw new NotFoundEntity("Berkas tidak ditemukan");
        }
        return new BufferedInputStream(Files.newInputStream(filePath));
    }

}