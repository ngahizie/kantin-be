package com.asqi.scholia_kantin_be.helper;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Uji pemetaan error MinIO saat membaca berkas (issue #575).
 *
 * <p>Objek yang tidak ada ({@code NoSuchKey}/{@code NoSuchObject}) harus
 * menjadi {@link NotFoundEntity} (404), sedangkan gangguan storage lain
 * (mis. {@code AccessDenied}, {@code InternalError}, koneksi putus) tetap
 * exception generik yang oleh {@code StorageService} dijawab 503 — bukan 400.
 *
 * <p>Tidak menyentuh MinIO sungguhan — klien di-mock.
 */
@DisplayName("S3Storage.viewFile — pemetaan objek tidak ada vs gangguan storage (#575)")
class S3StorageViewFileTest {

    private MinioClient klien;
    private S3Storage storage;

    @BeforeEach
    void siapkan() {
        klien = mock(MinioClient.class);
        storage = new S3Storage(
                "http://localhost:9000", "minioadmin", "minioadmin", new LocalStorage());
        ReflectionTestUtils.setField(storage, "bucketName", "kantin");
        ReflectionTestUtils.setField(storage, "client", klien);
    }

    private ErrorResponseException galat(String kode) {
        ErrorResponse errorResponse = new ErrorResponse(
                kode, "pesan galat", "kantin", "sekolah-7/menu/a.png",
                "/kantin/sekolah-7/menu/a.png", "req-1", "host-1");
        return new ErrorResponseException(errorResponse, null, null);
    }

    @Test
    @DisplayName("NoSuchKey → NotFoundEntity 'Berkas tidak ditemukan'")
    void noSuchKeyJadiNotFound() throws Exception {
        when(klien.getObject(any(GetObjectArgs.class))).thenThrow(galat("NoSuchKey"));

        assertThatThrownBy(() -> storage.viewFile("sekolah-7/menu/hilang.png"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessage("Berkas tidak ditemukan");
    }

    @Test
    @DisplayName("NoSuchObject (S3-compatible lain) → NotFoundEntity")
    void noSuchObjectJadiNotFound() throws Exception {
        when(klien.getObject(any(GetObjectArgs.class))).thenThrow(galat("NoSuchObject"));

        assertThatThrownBy(() -> storage.viewFile("sekolah-7/menu/hilang.png"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessage("Berkas tidak ditemukan");
    }

    @Test
    @DisplayName("AccessDenied / InternalError → exception generik, bukan 404")
    void galatLainBukanNotFound() throws Exception {
        when(klien.getObject(any(GetObjectArgs.class))).thenThrow(galat("AccessDenied"));

        assertThatThrownBy(() -> storage.viewFile("sekolah-7/menu/a.png"))
                .isNotInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Gagal mengambil file dari MinIO");
    }

    @Test
    @DisplayName("NoSuchBucket → gangguan storage, bukan 404")
    void noSuchBucketBukanNotFound() throws Exception {
        when(klien.getObject(any(GetObjectArgs.class))).thenThrow(galat("NoSuchBucket"));

        assertThatThrownBy(() -> storage.viewFile("sekolah-7/menu/a.png"))
                .isNotInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Gagal mengambil file dari MinIO");
    }

    @Test
    @DisplayName("koneksi putus (IOException) → exception generik, bukan 404")
    void koneksiPutusBukanNotFound() throws Exception {
        when(klien.getObject(any(GetObjectArgs.class)))
                .thenThrow(new java.io.IOException("Connection refused"));

        assertThatThrownBy(() -> storage.viewFile("sekolah-7/menu/a.png"))
                .isNotInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Gagal mengambil file dari MinIO");
    }
}
