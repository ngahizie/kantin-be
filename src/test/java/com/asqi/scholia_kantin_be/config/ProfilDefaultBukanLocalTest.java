package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Penjaga regression issue #560: {@code spring.profiles.active} tidak boleh
 * ber-default ke {@code local}. Deployment yang lupa menyetel
 * {@code SPRING_PROFILES_ACTIVE} akan berjalan sebagai profil dev (shim login
 * dev + kredensial lokal ikut hidup) — persis celah yang ditutup issue itu.
 */
@DisplayName("application.properties — profil aktif tanpa default local (#560)")
class ProfilDefaultBukanLocalTest {

    @Test
    @DisplayName("spring.profiles.active memakai default kosong, bukan :local")
    void profilAktifTanpaDefaultLocal() throws IOException {
        String isi = Files.readString(Path.of("src/main/resources/application.properties"));

        assertThat(isi).contains("spring.profiles.active=${SPRING_PROFILES_ACTIVE:}");
        assertThat(isi).doesNotContain("SPRING_PROFILES_ACTIVE:local");
    }
}
