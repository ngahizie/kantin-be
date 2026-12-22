package com.asqi.scholia_kantin_be.service.storage;

import com.asqi.scholia_kantin_be.component.exception.InvalidOperationException;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.component.exception.StorageUnavailableException;
import com.asqi.scholia_kantin_be.dto.storage.UploadResponse;
import com.asqi.scholia_kantin_be.helper.PathFotoStorage;
import com.asqi.scholia_kantin_be.helper.S3Storage;
import com.asqi.scholia_kantin_be.helper.StorageFolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.Locale;
import java.util.Set;

/**
 * Unggah/ambil berkas ke object storage (MinIO/S3) untuk foto menu (PRD §7.1)
 * dan nota barang masuk (PRD §7.2).
 *
 * <p><b>Isolasi tenant (PRD §11.4, B19):</b> setiap objek <b>wajib</b> berada
 * di bawah prefix {@code sekolah-<id>/} milik pemanggil. Prefix dibentuk di
 * sini — bukan dari input klien — sehingga sekolah lain tak bisa menulis atau
 * membaca objek di luar namespace-nya (mencegah path-traversal/IDOR).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageService {

    /**
     * Folder yang boleh dipakai klien. Sengaja berupa allowlist agar klien tak
     * bisa membuat struktur folder sembarang di dalam namespace tenant.
     *
     * <p>Daftar + alasannya ada di {@link StorageFolder} (issue #547): di sana
     * juga dinyatakan kenapa {@code siswa} tidak boleh menjadi {@code fotoUrl}
     * menu, supaya daftar ini dan regex DTO tidak lagi berbeda tanpa penjelasan.
     */
    private static final Set<String> FOLDER_DIIZINKAN = Set.copyOf(StorageFolder.DIIZINKAN);

    private static final String FOLDER_DEFAULT = StorageFolder.DEFAULT;

    /** Folder foto menu & siswa punya batas lebih ketat daripada nota/berkas lain. */
    private static final Set<String> FOLDER_FOTO_RASTER =
            Set.of(StorageFolder.MENU, StorageFolder.SISWA);

    /** Batas ukuran foto menu (M-01) — FE sudah membatasi 2 MB, BE mengunci 5 MB. */
    private static final long UKURAN_MAKS_MENU_BYTES = 5L * 1024 * 1024;

    /** Batas ukuran folder lain; harus konsisten dengan multipart servlet (10 MB). */
    private static final long UKURAN_MAKS_DEFAULT_BYTES = 10L * 1024 * 1024;

    /**
     * Foto menu hanya boleh berupa gambar raster. SVG dan arsip/multimedia
     * ditolak karena berpotensi memuat script atau memperbesar permukaan serangan
     * (M-02).
     */
    private static final Set<String> EKSTENSI_MENU = Set.of(".jpg", ".jpeg", ".png", ".webp");

    private final S3Storage storage;

    /** Basis URL publik (mis. {@code https://cdn.sekolah.id/kantin/}); boleh kosong. */
    @Value("${minio.url-final:}")
    private String urlFinal;

    /**
     * Unggah satu berkas atas nama tenant pemanggil.
     *
     * @param sekolahId tenant dari JWT
     * @param folder    folder logis ({@code menu}/{@code nota}/...); default {@code lain}
     * @param file      berkas multipart (wajib, tidak boleh kosong)
     * @return path objek + URL siap pakai untuk disimpan FE (mis. ke {@code fotoUrl})
     */
    public UploadResponse unggah(Long sekolahId, String folder, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new InvalidOperationException("Berkas wajib diunggah dan tidak boleh kosong");
        }
        String folderBersih = normalisasiFolder(folder);
        validasiUkuran(folderBersih, file);
        validasiEkstensi(folderBersih, file);
        // Prefix tenant dibentuk server-side (bukan dari input) — B19.
        String prefix = "sekolah-" + sekolahId + "/" + folderBersih;

        String path;
        try {
            path = storage.uploadFile(prefix, file);
        } catch (IllegalArgumentException e) {
            // Validasi ekstensi/nama objek dari S3Storage → kesalahan input klien.
            throw new InvalidOperationException(e.getMessage());
        } catch (Exception e) {
            // Detail (mis. MinIO belum dikonfigurasi / jaringan) hanya ke log server.
            log.error("Gagal mengunggah berkas ke object storage (sekolah={}, folder={})",
                    sekolahId, folderBersih, e);
            throw new InvalidOperationException(
                    "Gagal mengunggah berkas ke penyimpanan. Periksa konfigurasi MinIO atau coba lagi.");
        }

        return UploadResponse.builder()
                .path(path)
                .url(susunUrl(path))
                .namaAsli(file.getOriginalFilename())
                .ukuran(file.getSize())
                .build();
    }

    /**
     * Buka berkas milik tenant pemanggil untuk ditampilkan/diunduh.
     * Path <b>wajib</b> ber-prefix {@code sekolah-<id>/} — selain itu dianggap
     * tidak ada (404 via {@code NotFoundEntity} di controller), sesuai aturan
     * emas data sekolah lain (PRD §11.4).
     *
     * <p>Objek yang tidak ada di storage juga dijawab 404 lewat
     * {@link NotFoundEntity} (issue #575) — bukan 400/503 — karena bagi klien
     * hasilnya sama: berkasnya memang tidak ada. Gangguan storage yang nyata
     * (MinIO mati, kredensial salah, timeout) dijawab 503
     * {@link StorageUnavailableException}.
     */
    public InputStream buka(Long sekolahId, String path) {
        String bersih = pathWajibMilikTenant(sekolahId, path);
        try {
            return storage.viewFile(bersih);
        } catch (NotFoundEntity e) {
            // Objek memang tidak ada → 404. Jangan dicatat ERROR: ini kondisi
            // normal (mis. foto sudah diganti/dihapus), bukan gangguan server.
            throw e;
        } catch (IllegalArgumentException e) {
            throw new InvalidOperationException(e.getMessage());
        } catch (Exception e) {
            log.warn("Gagal membaca berkas dari object storage (sekolah={}, path={}): {}",
                    sekolahId, bersih, e.getMessage());
            throw new StorageUnavailableException(
                    "Gagal membaca berkas dari penyimpanan. Silakan ulangi beberapa saat lagi.");
        }
    }

    /**
     * Hapus satu berkas milik tenant pemanggil (issue #546).
     *
     * <p>Penghapusan bersifat permanen. Path di luar prefix tenant ditolak
     * sebagai 404 (bukan 403) agar keberadaan berkas sekolah lain tidak bocor.
     *
     * @param sekolahId tenant dari JWT
     * @param path      path objek ({@code sekolah-<id>/<folder>/<berkas>})
     * @throws NotFoundEntity          bila path bukan milik tenant
     * @throws InvalidOperationException bila path tidak valid atau storage gagal
     */
    public void hapus(Long sekolahId, String path) {
        String bersih = pathWajibMilikTenant(sekolahId, path);
        try {
            storage.deleteFile(bersih);
        } catch (IllegalArgumentException e) {
            throw new InvalidOperationException(e.getMessage());
        } catch (Exception e) {
            log.error("Gagal menghapus berkas dari object storage (sekolah={}, path={})",
                    sekolahId, bersih, e);
            throw new InvalidOperationException(
                    "Gagal menghapus berkas dari penyimpanan. Periksa konfigurasi MinIO atau coba lagi.");
        }
    }

    /**
     * Hapus objek lama berdasarkan nilai {@code fotoUrl} yang tersimpan
     * (issue #546). Dipanggil setelah update menu/siswa berhasil.
     *
     * <p>Nilai yang menunjuk URL eksternal, path tenant lain, atau folder di
     * luar {@code menu}/{@code siswa} dilewati tanpa error — khususnya folder
     * {@code nota} (dokumen keuangan) tidak boleh terhapus lewat penggantian
     * foto. Bila ada transaksi aktif, penghapusan dijadwalkan {@code afterCommit}
     * agar commit yang gagal tidak menghilangkan objek yang masih dirujuk DB.
     * Kegagalan menghapus hanya dicatat sebagai WARNING agar pembaruan data
     * tetap berhasil ketika storage bermasalah (best-effort).
     *
     * @param sekolahId tenant pemilik data
     * @param fotoUrl   nilai foto lama; {@code null}/kosong berarti tidak ada
     */
    public void hapusFotoLama(Long sekolahId, String fotoUrl) {
        if (fotoUrl == null || fotoUrl.isBlank()) {
            return;
        }
        String url = fotoUrl.trim();
        String urlRendah = url.toLowerCase(Locale.ROOT);
        String path;
        try {
            if (urlRendah.startsWith("sekolah-")) {
                path = url;
            } else if (urlRendah.startsWith("/api/storage/")) {
                path = PathFotoStorage.ambilPathDariUrlStorage(url);
            } else {
                path = PathFotoStorage.pathRelatifTerhadapBasis(url, urlFinal);
            }
        } catch (IllegalArgumentException e) {
            log.warn("Foto lama tidak dapat ditafsirkan sebagai path storage (sekolah={}): {}",
                    sekolahId, e.getMessage());
            return;
        }
        if (path == null || path.isBlank() || path.contains("..") || path.contains("\\")) {
            return;
        }
        String prefix = "sekolah-" + sekolahId + "/";
        if (!path.startsWith(prefix)) {
            return; // URL eksternal atau path tenant lain — bukan objek untuk dihapus
        }
        String sisa = path.substring(prefix.length());
        boolean folderFoto = sisa.startsWith(StorageFolder.MENU + "/")
                || sisa.startsWith(StorageFolder.SISWA + "/");
        if (!folderFoto) {
            return; // nota/berkas lain bukan objek retensi foto
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    hapusFotoLamaAman(sekolahId, path);
                }
            });
        } else {
            hapusFotoLamaAman(sekolahId, path);
        }
    }

    /**
     * Jalankan penghapusan foto lama dan telan kegagalan storage sebagai
     * WARNING agar update data tetap berhasil (best-effort).
     *
     * @param sekolahId tenant pemilik objek
     * @param path      path objek yang sudah tervalidasi
     */
    private void hapusFotoLamaAman(Long sekolahId, String path) {
        try {
            hapus(sekolahId, path);
        } catch (RuntimeException e) {
            log.warn("Gagal menghapus foto lama (sekolah={}, path={}): {}",
                    sekolahId, path, e.getMessage());
        }
    }

    // ────────────────────────────────────────────────────────────────
    // HELPER
    // ────────────────────────────────────────────────────────────────

    private String normalisasiFolder(String folder) {
        if (folder == null || folder.isBlank()) {
            return FOLDER_DEFAULT;
        }
        String bersih = folder.trim().toLowerCase(Locale.ROOT);
        if (!FOLDER_DIIZINKAN.contains(bersih)) {
            throw new InvalidOperationException(
                    "Folder tidak dikenal: " + folder + " (pilihan: " + FOLDER_DIIZINKAN + ")");
        }
        return bersih;
    }

    /**
     * Tolak berkas yang melebihi batas folder sebelum menyentuh object storage
     * (M-01). Batas servlet hanya jaring pengaman global; validasi per folder
     * mencegah satu unggahan besar menghabiskan kuota/IO.
     *
     * @param folder folder logis yang sudah dinormalisasi
     * @param file   berkas multipart
     * @throws InvalidOperationException bila ukuran melebihi batas
     */
    private void validasiUkuran(String folder, MultipartFile file) {
        long batas = FOLDER_FOTO_RASTER.contains(folder) ? UKURAN_MAKS_MENU_BYTES : UKURAN_MAKS_DEFAULT_BYTES;
        if (file.getSize() > batas) {
            throw new InvalidOperationException(
                    "Ukuran berkas maksimal " + (batas / (1024 * 1024)) + " MB untuk folder " + folder);
        }
    }

    /**
     * Terapkan allowlist ekstensi khusus foto menu & siswa (M-02). Validasi diletakkan
     * di sini agar berlaku untuk S3Storage maupun LocalStorage.
     *
     * @param folder folder logis yang sudah dinormalisasi
     * @param file   berkas multipart
     * @throws InvalidOperationException bila ekstensi tidak termasuk gambar raster
     */
    private void validasiEkstensi(String folder, MultipartFile file) {
        if (!FOLDER_FOTO_RASTER.contains(folder)) {
            return;
        }
        String nama = file.getOriginalFilename();
        if (nama == null || !nama.contains(".")) {
            throw new InvalidOperationException(
                    "Berkas foto wajib memiliki ekstensi gambar");
        }
        String ekstensi = nama.substring(nama.lastIndexOf('.')).toLowerCase(Locale.ROOT);
        if (!EKSTENSI_MENU.contains(ekstensi)) {
            throw new InvalidOperationException("Ekstensi " + ekstensi
                    + " tidak diizinkan untuk foto " + folder + " (gunakan .jpg, .jpeg, .png, .webp)");
        }
    }

    /**
     * Pastikan {@code path} berada di dalam namespace tenant pemanggil.
     *
     * @return path apa adanya bila valid
     * @throws NotFoundEntity bila prefix tenant tidak cocok (sekolah lain ⇒ 404)
     */
    private String pathWajibMilikTenant(Long sekolahId, String path) {
        if (path == null || path.isBlank()) {
            throw new InvalidOperationException("Path berkas wajib diisi");
        }
        String prefix = "sekolah-" + sekolahId + "/";
        if (!path.startsWith(prefix)) {
            // Jangan bocorkan keberadaan objek sekolah lain — perlakukan sebagai tidak ditemukan.
            throw new NotFoundEntity("Berkas tidak ditemukan");
        }
        return path;
    }

    private String susunUrl(String path) {
        if (urlFinal == null || urlFinal.isBlank()) {
            return path;
        }
        return urlFinal.endsWith("/") ? urlFinal + path : urlFinal + "/" + path;
    }
}
