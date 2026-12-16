package com.asqi.scholia_kantin_be.helper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Uji aturan profil dev bersama (issue #547, review PR #555). */
@DisplayName("ProfilDev — satu aturan profil dev untuk semua penjaga")
class ProfilDevTest {

    @Test
    @DisplayName("CSV dipangkas, entri kosong dibuang")
    void daftarCsv() {
        assertThat(ProfilDev.daftar(" local , test ,, demo "))
                .containsExactly("local", "test", "demo");
        assertThat(ProfilDev.daftar(null)).isEmpty();
        assertThat(ProfilDev.daftar("   ")).isEmpty();
    }

    @Test
    @DisplayName("tanpa profil = dev; semua profil aktif harus termasuk daftar")
    void apakahDev() {
        List<String> dev = ProfilDev.daftar(ProfilDev.DEFAULT);
        assertThat(ProfilDev.apakah(new String[] {}, dev)).isTrue();
        assertThat(ProfilDev.apakah(null, dev)).isTrue();
        assertThat(ProfilDev.apakah(new String[] {"LOCAL"}, dev)).isTrue();
        assertThat(ProfilDev.apakah(new String[] {"local", "test"}, dev)).isTrue();
        assertThat(ProfilDev.apakah(new String[] {"local", "server"}, dev)).isFalse();
        assertThat(ProfilDev.apakah(new String[] {"staging"}, dev)).isFalse();
        assertThat(ProfilDev.apakah(new String[] {"local"}, List.of())).isFalse();
    }
}
