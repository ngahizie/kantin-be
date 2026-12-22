package com.asqi.scholia_kantin_be.component.exception;

/**
 * 503 — penyimpanan berkas (MinIO/S3 atau disk lokal) tidak dapat diakses.
 *
 * <p>Berbeda dari {@link NotFoundEntity} (404): di sini objeknya <b>mungkin ada</b>,
 * tetapi infrastrukturnya sedang bermasalah (MinIO mati, kredensial salah,
 * timeout, bucket belum dibuat). Dulu kondisi ini dijawab 400
 * {@link InvalidOperationException} dengan pesan "Gagal membaca berkas dari
 * penyimpanan" — sama dengan permintaan cacat — sehingga klien tidak bisa
 * membedakan data yang memang tidak ada dari gangguan server (issue #575).
 *
 * <p>Aman diulang setelah jeda singkat; respons membawa {@code Retry-After}.
 */
public class StorageUnavailableException extends RuntimeException {
    public StorageUnavailableException(String message) {
        super(message);
    }
}
