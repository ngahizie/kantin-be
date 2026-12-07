package com.asqi.scholia_kantin_be.dto.integrasi;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Permintaan <b>callback top-up online</b> dari penyedia pembayaran (PG) lewat
 * {@code POST /api/internal/topup-online} — issue #496.
 *
 * <p><b>Kontrak Q4 (usulan, menunggu konfirmasi tim callback-be):</b>
 * <ul>
 *   <li>{@code refId} = identitas transaksi PG, <b>wajib</b> dan unik per
 *       sekolah — dipakai sebagai kunci idempotency {@code TOPUP-ONLINE-<refId>}.
 *       Callback yang datang dua kali tidak menambah saldo dua kali
 *       (PRD §11.3).</li>
 *   <li>{@code sekolahId} = tenant pemilik siswa. Diambil dari pemanggil mesin
 *       (bukan dari token pengguna); nilainya tetap divalidasi ke data saldo
 *       siswa sehingga refId sama di sekolah berbeda menjadi mutasi berbeda
 *       (PRD §11.4).</li>
 *   <li>{@code nominal} dalam rupiah, harus &gt; 0 dan tunduk pada batas
 *       min/maks top-up sekolah (PRD §8.2).</li>
 *   <li>{@code penyetor}/{@code kanal} hanya keterangan tambahan.</li>
 * </ul>
 *
 * <p><b>Batas {@code refId} 51 karakter</b> = kolom {@code idempotency_key}
 * (64) dikurangi awalan {@code "TOPUP-ONLINE-"} (13) — pola yang sama dengan
 * {@code TopUpRequest} (#382).
 */
@Data
public class TopUpOnlineRequest {

    @NotNull(message = "ID sekolah wajib diisi")
    private Long sekolahId;

    @NotNull(message = "ID siswa wajib diisi")
    private Long siswaId;

    @Min(value = 1, message = "Nominal top-up harus > 0")
    private long nominal;

    @NotBlank(message = "Referensi transaksi PG (refId) wajib diisi")
    @Size(max = 51, message = "Referensi PG maksimal 51 karakter")
    private String refId;

    @Size(max = 120, message = "Nama penyetor maksimal 120 karakter")
    private String penyetor;

    @Size(max = 40, message = "Kanal maksimal 40 karakter")
    private String kanal;
}
