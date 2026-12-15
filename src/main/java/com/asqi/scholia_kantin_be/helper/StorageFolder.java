package com.asqi.scholia_kantin_be.helper;

import java.util.List;

/**
 * Daftar folder penyimpanan yang dikenal (issue #547, audit object storage
 * INFO-O03).
 *
 * <p><b>Kenapa perlu satu tempat:</b> sebelumnya allowlist ada di dua tempat
 * dengan isi berbeda — {@code StorageService} mengizinkan lima folder
 * ({@code menu}, {@code siswa}, {@code nota}, {@code kartu-tamu}, {@code lain}),
 * sedangkan regex {@code MenuRequest.fotoUrl} hanya menerima empat (tanpa
 * {@code siswa}). Perbedaan itu <b>benar secara bisnis</b> — foto siswa bukan
 * foto menu — tetapi tanpa penjelasan ia terbaca seperti kelalaian, dan
 * penambah folder baru harus ingat memperbarui dua daftar.
 *
 * <p>Karena itu keduanya kini merujuk konstanta di sini, dan perbedaannya
 * dinyatakan eksplisit lewat {@link #DIIZINKAN} (semua folder unggahan) vs
 * {@link #POLA_FOTO_MENU} (folder yang sah menjadi {@code fotoUrl} menu).
 */
public final class StorageFolder {

    public static final String MENU = "menu";
    public static final String SISWA = "siswa";
    public static final String NOTA = "nota";
    public static final String KARTU_TAMU = "kartu-tamu";
    public static final String LAIN = "lain";

    /**
     * Semua folder yang boleh dipakai klien saat unggah ({@code StorageService}).
     * {@code siswa} termasuk karena foto siswa diunggah lewat endpoint yang sama.
     */
    public static final List<String> DIIZINKAN =
            List.of(MENU, SISWA, NOTA, KARTU_TAMU, LAIN);

    /** Folder default bila klien tidak menyebut folder ({@code StorageService}). */
    public static final String DEFAULT = LAIN;

    /**
     * Folder yang sah menjadi {@code fotoUrl} pada {@code MenuRequest}
     * ({@code sekolah-<id>/<folder>/<berkas>}).
     *
     * <p><b>{@code siswa} sengaja tidak ada</b>: {@code fotoUrl} menu menunjuk
     * foto barang yang ditampilkan di layar kasir, sedangkan foto siswa adalah
     * identitas (dipakai dialog konfirmasi &amp; struk) dan dikelola lewat
     * {@code SimpanSiswaAdminRequest} dengan validasi tenant sendiri di
     * {@code SiswaManajemenService}. Menaruh foto siswa di {@code fotoUrl} menu
     * akan lolos validasi bentuk tetapi salah makna.
     */
    public static final String POLA_FOTO_MENU = MENU + "|" + NOTA + "|" + KARTU_TAMU + "|" + LAIN;

    private StorageFolder() {
    }
}
