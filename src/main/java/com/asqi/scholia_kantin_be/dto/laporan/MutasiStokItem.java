package com.asqi.scholia_kantin_be.dto.laporan;

import com.asqi.scholia_kantin_be.enums.ArahStok;
import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.model.RiwayatStok;

import java.time.OffsetDateTime;

/**
 * Satu baris laporan <b>Mutasi Stok lintas menu</b> ("Semua Menu") — pasangan
 * ekspor dari {@code GET /api/stok/riwayat} (issue #498).
 *
 * <p>Berbeda dari {@link KartuStokItem.BarisMutasi} yang selalu milik satu menu,
 * baris ini membawa {@code menuId}/{@code menuNama} agar berkas dapat memuat
 * mutasi beberapa menu sekaligus. Nilai {@code menuNama} boleh {@code null} bila
 * menu sudah tidak ada di katalog; pemanggil menampilkan fallback
 * {@code "Menu #<id>"}.
 *
 * @param waktu          waktu mutasi dicatat
 * @param menuId         id menu sumber mutasi
 * @param menuNama       nama menu saat ini (boleh {@code null})
 * @param jenis          jenis mutasi (barang masuk, penjualan, opname, ...)
 * @param arah           arah mutasi (masuk/keluar)
 * @param qty            jumlah unit (selalu positif; tanda ditentukan {@code arah})
 * @param stokSetelah    stok sistem setelah mutasi (audit)
 * @param hppSnapshot    HPP/unit saat mutasi (boleh {@code null})
 * @param hargaBeliSatuan harga beli/unit (khusus barang masuk; boleh {@code null})
 * @param referensiId    nomor bukti/referensi terkait (boleh {@code null})
 * @param alasan         alasan penyesuaian/opname (boleh {@code null})
 * @param aktorNama      snapshot nama aktor (boleh {@code null} untuk aksi sistem)
 */
public record MutasiStokItem(
        OffsetDateTime waktu,
        Long menuId,
        String menuNama,
        JenisMutasiStok jenis,
        ArahStok arah,
        int qty,
        int stokSetelah,
        Long hppSnapshot,
        Long hargaBeliSatuan,
        String referensiId,
        String alasan,
        String aktorNama) {

    /**
     * Proyeksi entitas ledger + nama menu hasil batch lookup → DTO.
     *
     * @param m        baris ledger stok
     * @param menuNama nama menu (boleh {@code null} bila tidak ditemukan)
     * @return DTO baris ekspor
     */
    public static MutasiStokItem dari(RiwayatStok m, String menuNama) {
        return new MutasiStokItem(
                m.getWaktu(), m.getMenuId(), menuNama, m.getJenis(), m.getArah(),
                m.getQty() == null ? 0 : m.getQty(),
                m.getStokSetelah() == null ? 0 : m.getStokSetelah(),
                m.getHppSnapshot(), m.getHargaBeliSatuan(),
                m.getReferensiId(), m.getAlasan(), m.getAktorNama());
    }
}
