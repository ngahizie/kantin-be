package com.asqi.scholia_kantin_be.helper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uji daftar folder bersama (issue #547, INFO-O03).
 *
 * <p>Sebelumnya allowlist ada di dua tempat dengan isi berbeda: {@code
 * StorageService} menerima lima folder, regex {@code MenuRequest} empat.
 * Perbedaannya benar (foto siswa bukan foto menu) tetapi tidak tertulis, jadi
 * penambah folder baru harus ingat memperbarui dua daftar. Uji ini mengunci
 * keduanya ke satu sumber: {@link StorageFolder}.
 */
@DisplayName("StorageFolder — satu sumber allowlist folder (#547)")
class StorageFolderTest {

    @Test
    @DisplayName("allowlist unggah memuat lima folder termasuk siswa")
    void allowlistUnggah() {
        assertThat(StorageFolder.DIIZINKAN)
                .containsExactly("menu", "siswa", "nota", "kartu-tamu", "lain");
    }

    @Test
    @DisplayName("pola foto menu = allowlist unggah TANPA siswa")
    void polaFotoMenuTanpaSiswa() {
        assertThat(StorageFolder.POLA_FOTO_MENU.split("\\|"))
                .containsExactlyInAnyOrder("menu", "nota", "kartu-tamu", "lain");
        assertThat(StorageFolder.POLA_FOTO_MENU).doesNotContain("siswa");
    }

    @Test
    @DisplayName("StorageService memakai daftar yang sama dengan StorageFolder")
    @SuppressWarnings("unchecked")
    void storageServiceMemakaiDaftarYangSama() throws Exception {
        Field f = com.asqi.scholia_kantin_be.service.storage.StorageService.class
                .getDeclaredField("FOLDER_DIIZINKAN");
        f.setAccessible(true);
        Set<String> diService = (Set<String>) f.get(null);

        assertThat(diService)
                .as("bila daftar diubah, ubah di StorageFolder — bukan di service")
                .containsExactlyInAnyOrderElementsOf(StorageFolder.DIIZINKAN);
    }
}
