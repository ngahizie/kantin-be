package com.asqi.scholia_kantin_be.controller.storage;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.asqi.scholia_kantin_be.component.GlobalExceptionHandler;
import com.asqi.scholia_kantin_be.component.logging.ErrorLogger;
import com.asqi.scholia_kantin_be.config.ValidasiContractConfig;
import com.asqi.scholia_kantin_be.helper.LocalStorage;
import com.asqi.scholia_kantin_be.helper.S3Storage;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import com.asqi.scholia_kantin_be.service.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kontrak HTTP {@code GET /api/storage/file} (issue #575): objek yang tidak
 * ada → 404 tanpa log ERROR, gangguan storage → 503, path tenant lain → 404,
 * path kosong → 400.
 *
 * <p>Memakai {@link StorageController} + {@link StorageService} + handler asli
 * (bukan mock service) agar pemetaan exception sampai ke status HTTP ikut teruji.
 */
@DisplayName("GET /api/storage/file — kontrak 404 vs 503 (#575)")
class StorageFileKontrakTest {

    private final List<Logger> loggers = new ArrayList<>();
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        appender = new ListAppender<>();
        appender.start();
        for (Class<?> kelas : List.of(StorageService.class, GlobalExceptionHandler.class, ErrorLogger.class)) {
            Logger logger = (Logger) LoggerFactory.getLogger(kelas);
            logger.addAppender(appender);
            loggers.add(logger);
        }
        TenantContext.set(IdentitasKantin.builder().userId("42").sekolahId(7L).build());
    }

    @AfterEach
    void tearDown() {
        loggers.forEach(logger -> logger.detachAppender(appender));
        TenantContext.clear();
    }

    /** MockMvc dengan controller, service, dan GlobalExceptionHandler asli. */
    private MockMvc mockMvc(StorageService service) {
        return MockMvcBuilders.standaloneSetup(new StorageController(service))
                .setControllerAdvice(new GlobalExceptionHandler(new ValidasiContractConfig(true)))
                .build();
    }

    /** StorageService nyata di atas LocalStorage (tanpa MinIO) pada direktori sementara. */
    private StorageService layananLokal(Path tempDir) throws Exception {
        LocalStorage localStorage = new LocalStorage();
        ReflectionTestUtils.setField(localStorage, "uploadDir", tempDir.toString());
        ReflectionTestUtils.invokeMethod(localStorage, "init");
        S3Storage s3 = new S3Storage("http://127.0.0.1:9000", "", "", localStorage);
        StorageService service = new StorageService(s3);
        ReflectionTestUtils.setField(service, "urlFinal", "");
        return service;
    }

    @Test
    @DisplayName("path milik tenant tapi objek tidak ada → 404 'Berkas tidak ditemukan', tanpa log ERROR")
    void objekTidakAda404TanpaLogError(@TempDir Path tempDir) throws Exception {
        mockMvc(layananLokal(tempDir))
                .perform(get("/api/storage/file").param("path", "sekolah-7/menu/tidak-ada.png"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("Berkas tidak ditemukan"));

        assertThat(appender.list)
                .as("tidak boleh ada log ERROR untuk berkas yang memang tidak ada")
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    }

    @Test
    @DisplayName("gangguan storage nyata (MinIO mati) → 503 + Retry-After, bukan 400")
    void gangguanStorage503Bukan400() throws Exception {
        S3Storage s3 = mock(S3Storage.class);
        when(s3.viewFile("sekolah-7/menu/a.png"))
                .thenThrow(new Exception("Connection refused ke MinIO"));
        StorageService service = new StorageService(s3);
        ReflectionTestUtils.setField(service, "urlFinal", "");

        mockMvc(service)
                .perform(get("/api/storage/file").param("path", "sekolah-7/menu/a.png"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value(containsString("penyimpanan")));

        assertThat(appender.list)
                .as("gangguan storage dicatat WARN, bukan ERROR")
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    }

    @Test
    @DisplayName("path milik sekolah lain tetap 404 (tidak berubah)")
    void pathTenantLainTetap404(@TempDir Path tempDir) throws Exception {
        mockMvc(layananLokal(tempDir))
                .perform(get("/api/storage/file").param("path", "sekolah-10/menu/abc.png"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("Berkas tidak ditemukan"));
    }

    @Test
    @DisplayName("path kosong tetap 400 'Path berkas wajib diisi'")
    void pathKosongTetap400(@TempDir Path tempDir) throws Exception {
        mockMvc(layananLokal(tempDir))
                .perform(get("/api/storage/file").param("path", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Path berkas wajib diisi"));
    }
}
