package com.asqi.scholia_kantin_be.service.storage;

import com.asqi.scholia_kantin_be.component.exception.InvalidOperationException;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.component.exception.StorageUnavailableException;
import com.asqi.scholia_kantin_be.dto.storage.UploadResponse;
import com.asqi.scholia_kantin_be.helper.LocalStorage;
import com.asqi.scholia_kantin_be.helper.S3Storage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Uji {@link StorageService} — pemaksaan prefix tenant (B19, PRD §11.4),
 * validasi folder, dan penyusunan URL.
 *
 * <p>{@link S3Storage} di-mock: tak menyentuh MinIO/jaringan.
 */
@DisplayName("StorageService — isolasi tenant & validasi unggah")
class StorageServiceTest {

    private S3Storage storage;
    private StorageService service;

    @BeforeEach
    void setUp() {
        storage = mock(S3Storage.class);
        service = new StorageService(storage);
        ReflectionTestUtils.setField(service, "urlFinal", "");
    }

    private MockMultipartFile file(String nama) {
        return new MockMultipartFile("file", nama, "image/png", "isi".getBytes());
    }

    @Test
    @DisplayName("unggah memaksa prefix sekolah-<id>/<folder> (B19)")
    void unggahMemaksaPrefixTenant() throws Exception {
        when(storage.uploadFile(eq("sekolah-7/menu"), any()))
                .thenReturn("sekolah-7/menu/abc123.png");

        UploadResponse hasil = service.unggah(7L, "menu", file("foto.png"));

        assertThat(hasil.getPath()).isEqualTo("sekolah-7/menu/abc123.png");
        assertThat(hasil.getNamaAsli()).isEqualTo("foto.png");
        assertThat(hasil.getUkuran()).isEqualTo(3);
    }

    @Test
    @DisplayName("folder kosong → folder default 'lain'")
    void folderKosongPakaiDefault() throws Exception {
        when(storage.uploadFile(eq("sekolah-3/lain"), any()))
                .thenReturn("sekolah-3/lain/x.png");

        UploadResponse hasil = service.unggah(3L, null, file("x.png"));

        assertThat(hasil.getPath()).isEqualTo("sekolah-3/lain/x.png");
    }

    @Test
    @DisplayName("folder di luar allowlist ditolak")
    void folderTidakDikenalDitolak() {
        assertThatThrownBy(() -> service.unggah(7L, "../rahasia", file("x.png")))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("Folder tidak dikenal");
    }

    @Test
    @DisplayName("berkas kosong ditolak")
    void berkasKosongDitolak() {
        MockMultipartFile kosong = new MockMultipartFile("file", "x.png", "image/png", new byte[0]);
        assertThatThrownBy(() -> service.unggah(7L, "menu", kosong))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("tidak boleh kosong");
    }

    @Test
    @DisplayName("error validasi S3Storage (mis. ekstensi) → 400, bukan 500")
    void errorValidasiStorageJadiBadRequest() throws Exception {
        when(storage.uploadFile(any(), any()))
                .thenThrow(new IllegalArgumentException("Tipe file tidak diizinkan: .exe"));

        // Folder non-menu: allowlist global tetap ditegakkan S3Storage.
        assertThatThrownBy(() -> service.unggah(7L, "lain", file("virus.exe")))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("Tipe file tidak diizinkan");
    }

    @Test
    @DisplayName("foto menu > 5 MB ditolak sebelum menyentuh storage (M-01)")
    void fotoMenuLebihDariLimaMbDitolak() {
        byte[] besar = new byte[(int) (5 * 1024 * 1024) + 1];
        MockMultipartFile file = new MockMultipartFile("file", "besar.png", "image/png", besar);

        assertThatThrownBy(() -> service.unggah(7L, "menu", file))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("maksimal 5 MB");
    }

    @Test
    @DisplayName("folder nota boleh melebihi 5 MB selama <= 10 MB")
    void notaBolehSampaiSepuluhMb() throws Exception {
        byte[] besar = new byte[6 * 1024 * 1024];
        MockMultipartFile file = new MockMultipartFile("file", "nota.pdf", "application/pdf", besar);
        when(storage.uploadFile(eq("sekolah-7/nota"), any()))
                .thenReturn("sekolah-7/nota/nota.pdf");

        UploadResponse hasil = service.unggah(7L, "nota", file);

        assertThat(hasil.getPath()).isEqualTo("sekolah-7/nota/nota.pdf");
    }

    @Test
    @DisplayName("ekstensi non-gambar ditolak untuk folder menu (M-02)")
    void ekstensiNonGambarMenuDitolak() {
        for (String nama : new String[]{"foto.svg", "arsip.zip", "video.mp4", "dokumen.doc"}) {
            assertThatThrownBy(() -> service.unggah(7L, "menu", file(nama)))
                    .as("ekstensi %s", nama)
                    .isInstanceOf(InvalidOperationException.class)
                    .hasMessageContaining("tidak diizinkan untuk foto menu");
        }
    }

    @Test
    @DisplayName("gambar raster yang diizinkan tetap diterima untuk menu")
    void gambarRasterMenuDiterima() throws Exception {
        for (String nama : new String[]{"foto.jpg", "foto.jpeg", "foto.png", "foto.webp"}) {
            when(storage.uploadFile(eq("sekolah-7/menu"), any()))
                    .thenReturn("sekolah-7/menu/" + nama);
            UploadResponse hasil = service.unggah(7L, "menu", file(nama));
            assertThat(hasil.getPath()).isEqualTo("sekolah-7/menu/" + nama);
        }
    }

    @Test
    @DisplayName("url memakai minio.url-final bila dikonfigurasi")
    void urlMemakaiUrlFinal() throws Exception {
        ReflectionTestUtils.setField(service, "urlFinal", "https://cdn.test/kantin");
        when(storage.uploadFile(eq("sekolah-7/menu"), any()))
                .thenReturn("sekolah-7/menu/a.png");

        UploadResponse hasil = service.unggah(7L, "menu", file("a.png"));

        assertThat(hasil.getUrl()).isEqualTo("https://cdn.test/kantin/sekolah-7/menu/a.png");
    }

    @Test
    @DisplayName("buka menolak path di luar namespace tenant → 404")
    void bukaPathSekolahLainDitolak() {
        assertThatThrownBy(() -> service.buka(7L, "sekolah-9/menu/a.png"))
                .isInstanceOf(NotFoundEntity.class);
    }

    @Test
    @DisplayName("buka path tanpa prefix tenant → 404")
    void bukaPathTanpaPrefixDitolak() {
        assertThatThrownBy(() -> service.buka(7L, "menu/a.png"))
                .isInstanceOf(NotFoundEntity.class);
    }

    @Test
    @DisplayName("buka path milik tenant diteruskan ke storage")
    void bukaPathMilikTenantDiteruskan() throws Exception {
        InputStream is = new ByteArrayInputStream("x".getBytes());
        when(storage.viewFile("sekolah-7/menu/a.png")).thenReturn(is);

        assertThat(service.buka(7L, "sekolah-7/menu/a.png")).isSameAs(is);
    }

    @Test
    @DisplayName("buka objek yang tidak ada di storage → 404, bukan 400 (#575)")
    void bukaObjekTidakAdaJadi404() throws Exception {
        when(storage.viewFile("sekolah-7/menu/hilang.png"))
                .thenThrow(new NotFoundEntity("Berkas tidak ditemukan"));

        assertThatThrownBy(() -> service.buka(7L, "sekolah-7/menu/hilang.png"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessage("Berkas tidak ditemukan");
    }

    @Test
    @DisplayName("gangguan storage nyata → 503, bukan 400 (#575)")
    void bukaGangguanStorageJadi503() throws Exception {
        when(storage.viewFile("sekolah-7/menu/a.png"))
                .thenThrow(new Exception("MinIO mati / timeout"));

        assertThatThrownBy(() -> service.buka(7L, "sekolah-7/menu/a.png"))
                .isInstanceOf(StorageUnavailableException.class)
                .hasMessageContaining("penyimpanan")
                .hasMessageNotContaining("MinIO");
    }

    @Test
    @DisplayName("buka path kosong tetap 400 (#575)")
    void bukaPathKosongTetap400() {
        assertThatThrownBy(() -> service.buka(7L, "  "))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("wajib diisi");
    }

    @Test
    @DisplayName("folder siswa menerima gambar raster dan menolak svg")
    void folderSiswaValidasiRaster() throws Exception {
        when(storage.uploadFile(eq("sekolah-7/siswa"), any()))
                .thenReturn("sekolah-7/siswa/budi.png");

        UploadResponse hasil = service.unggah(7L, "siswa", file("budi.png"));
        assertThat(hasil.getPath()).isEqualTo("sekolah-7/siswa/budi.png");

        assertThatThrownBy(() -> service.unggah(7L, "siswa", file("budi.svg")))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("tidak diizinkan untuk foto siswa");
    }

    @Test
    @DisplayName("hapus path milik tenant lain ditolak sebagai 404 (#546)")
    void hapusPathSekolahLainDitolak() throws Exception {
        assertThatThrownBy(() -> service.hapus(7L, "sekolah-9/menu/a.png"))
                .isInstanceOf(NotFoundEntity.class);
        assertThatThrownBy(() -> service.hapus(7L, "menu/a.png"))
                .isInstanceOf(NotFoundEntity.class);
        verify(storage, never()).deleteFile(any());
    }

    @Test
    @DisplayName("hapus path milik tenant diteruskan ke storage (#546)")
    void hapusPathMilikTenantDiteruskan() throws Exception {
        service.hapus(7L, "sekolah-7/menu/a.png");

        verify(storage).deleteFile("sekolah-7/menu/a.png");
    }

    @Test
    @DisplayName("error storage saat hapus → 400, bukan bocorkan internal (#546)")
    void hapusErrorStorageJadiBadRequest() throws Exception {
        doThrow(new Exception("MinIO mati")).when(storage).deleteFile("sekolah-7/menu/a.png");

        assertThatThrownBy(() -> service.hapus(7L, "sekolah-7/menu/a.png"))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessageContaining("Gagal menghapus berkas");
    }

    @Test
    @DisplayName("hapusFotoLama mengenali path relatif, URL internal, dan URL absolut (#546)")
    void hapusFotoLamaMengenaliBentukUrl() throws Exception {
        ReflectionTestUtils.setField(service, "urlFinal", "https://cdn.test/kantin");

        service.hapusFotoLama(7L, "sekolah-7/menu/a.png");
        service.hapusFotoLama(7L, "/api/storage/file?path=sekolah-7%2Fmenu%2Fb.png");
        service.hapusFotoLama(7L, "https://cdn.test/kantin/sekolah-7/menu/c.png");
        service.hapusFotoLama(7L, "https://images.unsplash.com/foto.jpg");
        service.hapusFotoLama(7L, "sekolah-9/menu/lain.png");
        service.hapusFotoLama(7L, "/api/storage/file?xpath=sekolah-7%2Fmenu%2Fd.png");
        service.hapusFotoLama(7L, "sekolah-7/nota/nota-keuangan.pdf");
        service.hapusFotoLama(7L, null);
        service.hapusFotoLama(7L, "  ");

        verify(storage).deleteFile("sekolah-7/menu/a.png");
        verify(storage).deleteFile("sekolah-7/menu/b.png");
        verify(storage).deleteFile("sekolah-7/menu/c.png");
        verify(storage, times(3)).deleteFile(any());
        verify(storage, never()).deleteFile("sekolah-7/nota/nota-keuangan.pdf");
    }

    @Test
    @DisplayName("hapus foto lama baru berjalan setelah commit transaksi (#546)")
    void hapusFotoLamaDijadwalkanSetelahCommit() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.hapusFotoLama(7L, "sekolah-7/siswa/a.png");

            verify(storage, never()).deleteFile(any());
            List<TransactionSynchronization> tertunda =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(tertunda).hasSize(1);

            tertunda.forEach(TransactionSynchronization::afterCommit);
            verify(storage).deleteFile("sekolah-7/siswa/a.png");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("transaksi rollback tidak menghapus foto lama (#546)")
    void hapusFotoLamaTidakJalanSaatRollback() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.hapusFotoLama(7L, "sekolah-7/menu/a.png");
            // Simulasi rollback: afterCommit tidak dipanggil sebelum transaksi selesai.
            verify(storage, never()).deleteFile(any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("kegagalan hapus foto lama tidak membuat update gagal (#546)")
    void hapusFotoLamaMenelanKegagalanStorage() throws Exception {
        doThrow(new Exception("MinIO mati")).when(storage).deleteFile("sekolah-7/menu/a.png");

        assertThatCode(() -> service.hapusFotoLama(7L, "sekolah-7/menu/a.png"))
                .doesNotThrowAnyException();
        verify(storage).deleteFile("sekolah-7/menu/a.png");
    }

    @Test
    @DisplayName("2x unggah lalu hapus foto lama → jumlah objek tetap 1 (#546)")
    void gantiFotoMenuJumlahObjekTidakBertambah(@TempDir Path tempDir) throws Exception {
        LocalStorage localStorage = new LocalStorage();
        ReflectionTestUtils.setField(localStorage, "uploadDir", tempDir.toString());
        ReflectionTestUtils.invokeMethod(localStorage, "init");
        S3Storage s3 = new S3Storage("http://127.0.0.1:9000", "", "", localStorage);
        StorageService nyata = new StorageService(s3);
        ReflectionTestUtils.setField(nyata, "urlFinal", "");

        UploadResponse pertama = nyata.unggah(7L, "menu", file("satu.png"));
        UploadResponse kedua = nyata.unggah(7L, "menu", file("dua.png"));
        assertThat(berkasDi(tempDir)).isEqualTo(2);

        nyata.hapusFotoLama(7L, pertama.getUrl());

        assertThat(berkasDi(tempDir)).isEqualTo(1);
        assertThat(tempDir.resolve(kedua.getPath())).exists();
        assertThat(tempDir.resolve(pertama.getPath())).doesNotExist();
    }

    /** Hitung jumlah berkas objek di bawah akar storage lokal uji. */
    private static long berkasDi(Path akar) throws Exception {
        try (Stream<Path> jalur = Files.walk(akar)) {
            return jalur.filter(Files::isRegularFile).count();
        }
    }
}
