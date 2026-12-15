package com.asqi.scholia_kantin_be.helper;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Uji pembuatan bucket otomatis pada {@link S3Storage}.
 *
 * <p>Pembuatan bucket kini opt-in ({@code minio.buat-bucket-otomatis}, default
 * {@code false}, issue #540): kredensial aplikasi least-privilege tidak punya
 * hak {@code s3:CreateBucket}/{@code s3:ListBucket}. Bila bucket belum ada,
 * unggah harus gagal dengan pesan yang menyebut bucket + jalur provisioning.
 *
 * <p>Tidak menyentuh MinIO sungguhan — klien di-mock.
 */
class S3StorageBucketTest {

    private MinioClient klien;

    @BeforeEach
    void siapkan() {
        klien = mock(MinioClient.class);
    }

    /** Storage dengan flag auto-create disetel eksplisit (default properti = false). */
    private S3Storage storageDenganBucket(String namaBucket, boolean buatBucketOtomatis) {
        S3Storage storage = new S3Storage(
                "http://localhost:9000", "minioadmin", "minioadmin", new LocalStorage());
        ReflectionTestUtils.setField(storage, "bucketName", namaBucket);
        ReflectionTestUtils.setField(storage, "buatBucketOtomatis", buatBucketOtomatis);
        return storage;
    }

    private S3Storage storageUntukUnggah(String namaBucket) {
        S3Storage storage = storageDenganBucket(namaBucket, false);
        ReflectionTestUtils.setField(storage, "client", klien);
        return storage;
    }

    @Test
    @DisplayName("bucket belum ada + auto-create aktif → dibuat otomatis sekali")
    void membuatBucketBilaBelumAda() throws Exception {
        when(klien.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);

        storageDenganBucket("kantin", true).pastikanBucket(klien);

        verify(klien, times(1)).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    @DisplayName("bucket sudah ada → tidak dibuat ulang")
    void tidakMembuatBucketBilaSudahAda() throws Exception {
        when(klien.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        storageDenganBucket("kantin", true).pastikanBucket(klien);

        verify(klien, never()).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    @DisplayName("pemeriksaan hanya sekali walau dipanggil berkali-kali")
    void memeriksaSekaliPerInstance() throws Exception {
        when(klien.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);
        S3Storage storage = storageDenganBucket("kantin", true);

        storage.pastikanBucket(klien);
        storage.pastikanBucket(klien);
        storage.pastikanBucket(klien);

        verify(klien, times(1)).bucketExists(any(BucketExistsArgs.class));
        verify(klien, times(1)).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    @DisplayName("auto-create nonaktif (default) → bucketExists/makeBucket tidak dipanggil (#540)")
    void tidakMemeriksaBucketSaatAutoBuatNonaktif() throws Exception {
        // Field tidak disetel: harus mengikuti default properti (false).
        S3Storage storage = new S3Storage(
                "http://localhost:9000", "minioadmin", "minioadmin", new LocalStorage());
        ReflectionTestUtils.setField(storage, "bucketName", "kantin");

        storage.pastikanBucket(klien);

        verifyNoInteractions(klien);
    }

    @Test
    @DisplayName("auto-create nonaktif → unggah hanya memanggil putObject (least-privilege)")
    void unggahTanpaAutoBuatTidakMenyentuhBucket() throws Exception {
        S3Storage storage = storageUntukUnggah("kantin");
        MockMultipartFile file = new MockMultipartFile(
                "file", "foto.jpg", "image/jpeg", new byte[] {1});

        storage.uploadFile("sekolah-1/menu", file);

        verify(klien, times(1)).putObject(any(PutObjectArgs.class));
        verify(klien, never()).bucketExists(any(BucketExistsArgs.class));
        verify(klien, never()).makeBucket(any(MakeBucketArgs.class));
    }

    @Test
    @DisplayName("bucket belum ada → unggah gagal dengan pesan jelas (bucket + provisioning) (#540)")
    void unggahGagalDenganPesanJelasBilaBucketBelumAda() throws Exception {
        S3Storage storage = storageUntukUnggah("kantin");
        ErrorResponseException noSuchBucket = new ErrorResponseException(
                new ErrorResponse("NoSuchBucket", "The specified bucket does not exist",
                        "kantin", "foto.jpg", "/kantin/foto.jpg", null, null),
                null, null);
        when(klien.putObject(any(PutObjectArgs.class))).thenThrow(noSuchBucket);
        MockMultipartFile file = new MockMultipartFile(
                "file", "foto.jpg", "image/jpeg", new byte[] {1});

        assertThatThrownBy(() -> storage.uploadFile("sekolah-1/menu", file))
                .hasMessageContaining("Bucket 'kantin' belum ada")
                .hasMessageContaining("provisioning")
                .hasMessageContaining("minio.buat-bucket-otomatis");
        verify(klien, never()).makeBucket(any(MakeBucketArgs.class));
    }
}
