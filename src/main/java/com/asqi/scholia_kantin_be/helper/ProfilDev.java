package com.asqi.scholia_kantin_be.helper;

import java.util.Arrays;
import java.util.List;

/**
 * Satu sumber aturan "profil mana yang dianggap dev" (issue #547, review PR #555).
 *
 * <p><b>Kenapa perlu:</b> daftar profil dev dipakai dua penjaga yang berbeda —
 * {@code PemeriksaKredensialStorage} (fail-closed bila kredensial storage masih
 * placeholder) dan {@code LocalStorage} (WARNING bila fallback dipakai di luar
 * dev). Bila keduanya meng-hardcode daftar sendiri, operator yang mengubah
 * {@code kantin.storage.dikecualikan-profil} bisa membuat satu penjaga
 * membebaskan sebuah profil sementara yang lain tidak.
 *
 * <p>Aturannya mengikuti {@code PemeriksaTlsDatabase.profilDev()}: tanpa profil
 * aktif sama sekali dianggap dev (unit/IT tanpa profil), selain itu
 * <b>semua</b> profil aktif harus ada di daftar pengecualian — profil campuran
 * seperti {@code local,server} tetap diperlakukan non-dev (fail-closed).
 */
public final class ProfilDev {

    /** Properti yang mengatur daftar profil dev (koma). */
    public static final String PROPERTI = "kantin.storage.dikecualikan-profil";

    /** Default daftar profil dev bila properti tidak diset. */
    public static final String DEFAULT = "local,test,demo,loadtest";

    private ProfilDev() {
    }

    /** Pecah nilai CSV properti menjadi daftar profil (rapi spasi, tanpa entri kosong). */
    public static List<String> daftar(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /**
     * {@code true} bila konfigurasi boleh berperilaku longgar (dev): tanpa profil
     * aktif sama sekali, atau seluruh profil aktif termasuk daftar pengecualian.
     */
    public static boolean apakah(String[] profilAktif, List<String> dikecualikan) {
        if (profilAktif == null || profilAktif.length == 0) {
            return true;
        }
        if (dikecualikan == null || dikecualikan.isEmpty()) {
            return false;
        }
        return Arrays.stream(profilAktif)
                .allMatch(p -> p != null && dikecualikan.stream()
                        .anyMatch(d -> d.equalsIgnoreCase(p.trim())));
    }
}
