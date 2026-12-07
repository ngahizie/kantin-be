package com.asqi.scholia_kantin_be.enums;

/**
 * Jenis laporan yang dapat diekspor ke Excel (PRD §9.5).
 *
 * <p>Dipakai sebagai parameter endpoint ekspor {@code GET /api/laporan/ekspor}
 * agar satu endpoint melayani semua laporan.
 */
public enum JenisLaporan {
    /** Ringkasan penjualan &amp; laba kotor satu periode. */
    PENJUALAN,
    /** Penjualan per item (top-N). */
    PENJUALAN_ITEM,
    /** Penjualan per kategori. */
    PENJUALAN_KATEGORI,
    /** Saldo mengendap (dana titipan). */
    SALDO_MENGENDAP,
    /** Rekonsiliasi saldo + invariant. */
    REKONSILIASI,
    /** Stok sekarang + nilai persediaan. */
    STOK,
    /** Kerugian stok (opname keluar &amp; barang rusak). */
    KERUGIAN_STOK,
    /** Barang masuk per periode. */
    BARANG_MASUK,
    /** Pembatalan kasir — transaksi di-void per subjek (PRD §9.5). */
    PEMBATALAN,
    /** Penjualan per titik kasir (PRD §9.5). */
    PENJUALAN_TITIK,
    /** Penjualan per petugas (PRD §9.5). */
    PENJUALAN_PETUGAS,
    /** Penjualan per kasir — grouping per titik kasir + petugas (PRD §9.5, issue #227). */
    PENJUALAN_KASIR,
    /** Kartu stok per item — riwayat mutasi satu menu + saldo berjalan (PRD §9.5). */
    KARTU_STOK,
    /**
     * Riwayat mutasi stok <b>lintas menu</b> ("Semua Menu") — pasangan ekspor dari
     * endpoint data {@code GET /api/stok/riwayat} (issue #498).
     *
     * <p>Berbeda dari {@link #KARTU_STOK} yang wajib {@code menuId}: jenis ini boleh
     * diekspor tanpa filter menu (seluruh riwayat tenant) atau dengan {@code menuId}
     * opsional. Tanpa {@code tanggal}/{@code dari}/{@code sampai} berarti
     * <b>seluruh periode</b>, bukan "hari ini". Dipakai halaman FE Mutasi Stok agar
     * berkas {@code .xlsx} dihasilkan BE (keputusan #450), bukan di browser.
     */
    MUTASI_STOK,
    /** Setoran kas TU — rekap top-up tunai per petugas per hari + selisih (PRD §9.5). */
    SETORAN_TU,
    /** Per siswa — riwayat lengkap satu subjek (SISWA) (PRD §9.5). */
    PER_SISWA,

    /**
     * Riwayat transaksi/mutasi saldo <b>keseluruhan</b> siswa (semua subjek) —
     * pasangan ekspor dari endpoint data {@code GET /api/laporan/transaksi-keseluruhan}
     * (SEC-RIW-03, issue #398; ekspor ditambahkan di issue #465).
     *
     * <p>Dipakai halaman FE "Riwayat Transaksi" agar berkas `.xlsx` dihasilkan
     * BE, bukan lagi `exceljs` di browser (keputusan #450).
     */
    RIWAYAT_TRANSAKSI,

    /**
     * Penyesuaian / koreksi saldo oleh bendahara (PRD §9.2) — pasangan ekspor
     * endpoint data {@code GET /api/saldo/koreksi} (issue #494).
     *
     * <p>Dipakai halaman FE {@code /saldo/koreksi} agar tombol Ekspor Excel
     * memakai BE, bukan {@code exceljs} di browser (keputusan #450).
     */
    KOREKSI_SALDO
}
