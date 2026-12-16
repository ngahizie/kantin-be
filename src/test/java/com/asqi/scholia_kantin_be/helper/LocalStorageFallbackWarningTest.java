package com.asqi.scholia_kantin_be.helper;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uji peringatan fallback LocalStorage di profil non-dev (issue #547, audit
 * object storage INFO-O02).
 *
 * <p><b>Masalah yang dicegah:</b> bila MinIO tidak dikonfigurasi, unggahan
 * ditulis ke {@code ./tmp/kantin-uploads} di dalam container — hilang setiap
 * container dibuat ulang. Sebelumnya itu hanya tercatat sebagai INFO biasa
 * ("LocalStorage root directory: ..."), jadi tidak ada yang tahu berkasnya
 * tidak persisten.
 *
 * <p>Peringatan hanya untuk profil non-dev DAN saat MinIO benar-benar tidak
 * siap; di lokal/demo/test tetap INFO agar tidak berisik.
 */
@DisplayName("LocalStorage — peringatan fallback tidak persisten (#547)")
class LocalStorageFallbackWarningTest {

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void pasangAppender() {
        logger = (Logger) LoggerFactory.getLogger(LocalStorage.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void lepasAppender() {
        logger.detachAppender(appender);
    }

    private LocalStorage siapkan(Path dir, MockEnvironment env) throws Exception {
        LocalStorage storage = new LocalStorage();
        var f = LocalStorage.class.getDeclaredField("uploadDir");
        f.setAccessible(true);
        f.set(storage, dir.toString());
        storage.setEnvironment(env);
        storage.init();
        return storage;
    }

    private static MockEnvironment env(String... profil) {
        MockEnvironment e = new MockEnvironment();
        if (profil.length > 0) {
            e.setActiveProfiles(profil);
        }
        return e; // tanpa minio.access-key/secret-key = MinIO tidak dikonfigurasi
    }

    private List<ILoggingEvent> peringatan() {
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).toList();
    }

    @Test
    @DisplayName("profil staging + MinIO tidak dikonfigurasi → WARNING menyebut tidak persisten + path absolut")
    void stagingTanpaMinioMemperingatkan(@TempDir Path dir) throws Exception {
        siapkan(dir, env("staging"));

        assertThat(peringatan())
                .as("fallback di non-dev wajib terdengar sebagai WARNING, bukan INFO")
                .hasSize(1);
        String pesan = peringatan().get(0).getFormattedMessage();
        assertThat(pesan)
                .contains("TIDAK PERSISTEN")
                .contains("staging")
                .contains(dir.toAbsolutePath().normalize().toString());
    }

    @Test
    @DisplayName("profil local → tetap INFO, tanpa WARNING")
    void localTanpaPeringatan(@TempDir Path dir) throws Exception {
        siapkan(dir, env("local"));

        assertThat(peringatan()).isEmpty();
        assertThat(appender.list)
                .anyMatch(e -> e.getLevel() == Level.INFO
                        && e.getFormattedMessage().contains("LocalStorage root directory"));
    }

    @Test
    @DisplayName("profil staging + MinIO siap → tidak ada WARNING (fallback tidak dipakai)")
    void stagingDenganMinioTanpaPeringatan(@TempDir Path dir) throws Exception {
        MockEnvironment e = env("staging");
        e.setProperty("minio.access-key", "a1b2c3d4e5f60718293a4b5c6d7e8f90");
        e.setProperty("minio.secret-key", "0f1e2d3c4b5a69788796a5b4c3d2e1f0");

        siapkan(dir, e);

        assertThat(peringatan()).isEmpty();
    }

    @Test
    @DisplayName("tanpa profil aktif → dianggap dev, tanpa WARNING")
    void tanpaProfilTanpaPeringatan(@TempDir Path dir) throws Exception {
        siapkan(dir, env());

        assertThat(peringatan()).isEmpty();
    }

    @Test
    @DisplayName("daftar profil dev mengikuti kantin.storage.dikecualikan-profil, bukan daftar hardcode")
    void daftarProfilDevMengikutiProperti(@TempDir Path dir) throws Exception {
        // Review PR #555: LocalStorage dan PemeriksaKredensialStorage harus membaca
        // sumber yang sama; kalau operator menambah profil ke daftar, keduanya ikut.
        MockEnvironment e = env("staging");
        e.setProperty("kantin.storage.dikecualikan-profil", "staging,local");

        siapkan(dir, e);

        assertThat(peringatan())
                .as("staging dibebaskan lewat properti → tidak ada WARNING")
                .isEmpty();
    }

    @Test
    @DisplayName("profil campuran local,staging → tetap diperingatkan (semua harus dev)")
    void profilCampuranMemperingatkan(@TempDir Path dir) throws Exception {
        siapkan(dir, env("local", "staging"));

        assertThat(peringatan()).hasSize(1);
    }
}
