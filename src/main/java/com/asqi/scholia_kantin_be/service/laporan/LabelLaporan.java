package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.ArahStok;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.enums.StatusTransaksi;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Penerjemah nilai sistem menjadi label bahasa manusia untuk <b>berkas ekspor</b>
 * (issue #486).
 *
 * <p><b>Masalah yang ditutup:</b> {@code ExcelWriter.isiSel()} menulis
 * {@code nilai.toString()}, sehingga enum Java tampil sebagai
 * {@code SCREAMING_SNAKE_CASE} — pengguna komite sekolah membaca
 * {@code BARANG_MASUK}, {@code SUKSES}, {@code YA} di berkas Excel.
 *
 * <p><b>Kenapa map eksplisit, bukan {@code toString()} pada enum:</b> {@code toString()}
 * juga dipakai serialisasi JSON dan log. Mengubahnya akan mengubah kontrak API
 * sekaligus membuat log sulit dicari. Terjemahan dikerjakan di lapis ekspor saja.
 *
 * <p><b>Nilai tak terdaftar</b> (konstanta enum baru) tidak pernah tampil mentah:
 * jatuh ke {@link #manusiawi(String)} yang mengubah {@code BARANG_RUSAK} menjadi
 * {@code Barang Rusak}. {@code LabelLaporanTest} memastikan setiap konstanta
 * punya label eksplisit, jadi konstanta baru memaksa penulisnya memilih kata.
 */
public final class LabelLaporan {

    private static final Map<JenisMutasiStok, String> MUTASI_STOK = new EnumMap<>(JenisMutasiStok.class);
    private static final Map<ArahStok, String> ARAH_STOK = new EnumMap<>(ArahStok.class);
    private static final Map<JenisMutasiSaldo, String> MUTASI_SALDO = new EnumMap<>(JenisMutasiSaldo.class);
    private static final Map<ArahMutasi, String> ARAH_MUTASI = new EnumMap<>(ArahMutasi.class);
    private static final Map<SubjekTipe, String> SUBJEK = new EnumMap<>(SubjekTipe.class);
    private static final Map<StatusTransaksi, String> STATUS = new EnumMap<>(StatusTransaksi.class);

    static {
        MUTASI_STOK.put(JenisMutasiStok.BARANG_MASUK, "Barang Masuk");
        MUTASI_STOK.put(JenisMutasiStok.PENJUALAN, "Penjualan");
        MUTASI_STOK.put(JenisMutasiStok.VOID_PENJUALAN, "Void Penjualan");
        MUTASI_STOK.put(JenisMutasiStok.OPNAME_MASUK, "Opname Masuk");
        MUTASI_STOK.put(JenisMutasiStok.OPNAME_KELUAR, "Opname Keluar");
        MUTASI_STOK.put(JenisMutasiStok.BARANG_RUSAK, "Barang Rusak");
        MUTASI_STOK.put(JenisMutasiStok.BARANG_MASUK_PEMBALIK, "Pembalik Barang Masuk");
        MUTASI_STOK.put(JenisMutasiStok.PENJUALAN_MINUS, "Penjualan Minus");

        ARAH_STOK.put(ArahStok.MASUK, "Masuk");
        ARAH_STOK.put(ArahStok.KELUAR, "Keluar");

        MUTASI_SALDO.put(JenisMutasiSaldo.TOPUP_TUNAI, "Top-up Tunai");
        MUTASI_SALDO.put(JenisMutasiSaldo.TOPUP_ONLINE, "Top-up Online");
        MUTASI_SALDO.put(JenisMutasiSaldo.PENJUALAN, "Penjualan");
        MUTASI_SALDO.put(JenisMutasiSaldo.VOID_PENJUALAN, "Void Penjualan");
        MUTASI_SALDO.put(JenisMutasiSaldo.KOREKSI, "Koreksi");
        MUTASI_SALDO.put(JenisMutasiSaldo.REFUND, "Refund");
        MUTASI_SALDO.put(JenisMutasiSaldo.TRANSFER, "Transfer");
        MUTASI_SALDO.put(JenisMutasiSaldo.PENYESUAIAN, "Penyesuaian");

        ARAH_MUTASI.put(ArahMutasi.KREDIT, "Kredit (Masuk)");
        ARAH_MUTASI.put(ArahMutasi.DEBIT, "Debit (Keluar)");

        SUBJEK.put(SubjekTipe.SISWA, "Siswa");

        STATUS.put(StatusTransaksi.SUKSES, "Sukses");
        STATUS.put(StatusTransaksi.VOID, "Batal (Void)");
    }

    private LabelLaporan() {
    }

    public static String dari(JenisMutasiStok nilai) {
        return label(MUTASI_STOK, nilai);
    }

    public static String dari(ArahStok nilai) {
        return label(ARAH_STOK, nilai);
    }

    public static String dari(JenisMutasiSaldo nilai) {
        return label(MUTASI_SALDO, nilai);
    }

    public static String dari(ArahMutasi nilai) {
        return label(ARAH_MUTASI, nilai);
    }

    public static String dari(SubjekTipe nilai) {
        return label(SUBJEK, nilai);
    }

    public static String dari(StatusTransaksi nilai) {
        return label(STATUS, nilai);
    }

    /**
     * Label untuk kode mentah dari proyeksi JPQL (kolom yang sudah berupa
     * {@code String}, bukan enum). Kode tak dikenal diterjemahkan apa adanya
     * menjadi bentuk manusiawi, tidak pernah dikembalikan mentah.
     */
    public static String mutasiStok(String kode) {
        return dariKode(kode, JenisMutasiStok.class, MUTASI_STOK);
    }

    public static String arahStok(String kode) {
        return dariKode(kode, ArahStok.class, ARAH_STOK);
    }

    public static String mutasiSaldo(String kode) {
        return dariKode(kode, JenisMutasiSaldo.class, MUTASI_SALDO);
    }

    public static String arahMutasi(String kode) {
        return dariKode(kode, ArahMutasi.class, ARAH_MUTASI);
    }

    public static String subjek(String kode) {
        return dariKode(kode, SubjekTipe.class, SUBJEK);
    }

    public static String statusTransaksi(String kode) {
        return dariKode(kode, StatusTransaksi.class, STATUS);
    }

    /** Status kecocokan saldo: {@code Cocok} / {@code Tidak Cocok} (selaras FE). */
    public static String cocok(boolean seimbang) {
        return seimbang ? "Cocok" : "Tidak Cocok";
    }

    /** Penanda biner sederhana: {@code Ya} / {@code Tidak}. */
    public static String yaTidak(boolean nilai) {
        return nilai ? "Ya" : "Tidak";
    }

    /** Apakah nilai ini punya label eksplisit (dipakai uji kelengkapan). */
    static boolean eksplisit(Enum<?> nilai) {
        return switch (nilai) {
            case JenisMutasiStok v -> MUTASI_STOK.containsKey(v);
            case ArahStok v -> ARAH_STOK.containsKey(v);
            case JenisMutasiSaldo v -> MUTASI_SALDO.containsKey(v);
            case ArahMutasi v -> ARAH_MUTASI.containsKey(v);
            case SubjekTipe v -> SUBJEK.containsKey(v);
            case StatusTransaksi v -> STATUS.containsKey(v);
            default -> false;
        };
    }

    private static <E extends Enum<E>> String dariKode(String kode, Class<E> tipe, Map<E, String> peta) {
        if (kode == null || kode.isBlank()) {
            return "";
        }
        try {
            return label(peta, Enum.valueOf(tipe, kode.trim()));
        } catch (IllegalArgumentException e) {
            // Kode lama/asing (mis. KARTU_TAMU yang sudah dihapus dari skema):
            // tetap ditampilkan manusiawi, bukan mentah.
            return manusiawi(kode.trim());
        }
    }

    private static <E extends Enum<E>> String label(Map<E, String> peta, E nilai) {
        if (nilai == null) {
            return "";
        }
        return peta.getOrDefault(nilai, manusiawi(nilai.name()));
    }

    /** {@code BARANG_MASUK_PEMBALIK} → {@code Pembalik Barang Masuk}. */
    static String manusiawi(String kode) {
        if (kode == null || kode.isBlank()) {
            return "";
        }
        String[] kata = kode.trim().toLowerCase(java.util.Locale.ROOT).split("_");
        StringBuilder hasil = new StringBuilder(kode.length());
        for (String k : kata) {
            if (k.isEmpty()) {
                continue;
            }
            if (!hasil.isEmpty()) {
                hasil.append(' ');
            }
            hasil.append(Character.toUpperCase(k.charAt(0))).append(k.substring(1));
        }
        return hasil.toString();
    }

    /** Peta tak bermutasi untuk uji kelengkapan. */
    static Map<JenisMutasiStok, String> petaMutasiStok() {
        return Collections.unmodifiableMap(MUTASI_STOK);
    }
}
