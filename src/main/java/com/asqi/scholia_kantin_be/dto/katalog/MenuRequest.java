package com.asqi.scholia_kantin_be.dto.katalog;

import com.asqi.scholia_kantin_be.enums.SatuanMenu;
import com.asqi.scholia_kantin_be.helper.StorageFolder;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** Request buat/ubah item menu (PRD §7.1). */
@Data
public class MenuRequest {

    @NotBlank(message = "Nama menu wajib diisi")
    @Size(max = 150, message = "Nama menu maksimal 150 karakter")
    private String nama;

    /** Kode barcode produk (opsional; kosongkan jika menu tidak ber-barcode). */
    @Size(max = 64, message = "Kode barcode maksimal 64 karakter")
    private String kodeBarcode;

    @NotNull(message = "Harga jual wajib diisi")
    @Min(value = 0, message = "Harga jual tidak boleh negatif")
    private Long hargaJual;

    /** Kategori item (opsional). */
    private Long kategoriId;

    /** Satuan (PCS/PORSI/BOTOL); default PCS bila kosong. */
    private SatuanMenu satuan;

    /**
     * URL/path foto menu (M-03). Skema berbahaya ({@code javascript:},
     * {@code data:}, {@code file:}, {@code vbscript:}) ditolak. Yang diizinkan:
     * URL absolut http(s), path endpoint storage internal, atau path objek
     * {@code sekolah-<id>/<folder>/<berkas>}. Kecocokan tenant untuk path
     * relatif diperiksa lagi di {@code KatalogService}.
     */
    @Size(max = 500, message = "URL foto maksimal 500 karakter")
    @Pattern(
            // Folder yang sah untuk foto MENU diambil dari StorageFolder (#547):
            // daftar yang sama dengan allowlist unggah, kecuali `siswa` — foto
            // siswa adalah identitas, bukan foto barang yang tampil di kasir.
            regexp = "(?i)^$|^https?://[^\\s]+$|^/api/storage/[^\\s]*$"
                    + "|^sekolah-\\d+/(?:" + StorageFolder.POLA_FOTO_MENU + ")/[A-Za-z0-9._-]+$",
            message = "Format URL foto tidak valid atau menggunakan protokol yang tidak diizinkan")
    private String fotoUrl;

    @Min(value = 0, message = "Stok minimum tidak boleh negatif")
    private Integer stokMinimum;

    /**
     * Status aktif item (opsional). Bila diisi, dipakai untuk mengaktifkan
     * kembali item yang sebelumnya dinonaktifkan (soft delete undo). Bila
     * {@code null}, status lama dipertahankan.
     */
    private Boolean aktif;
}
