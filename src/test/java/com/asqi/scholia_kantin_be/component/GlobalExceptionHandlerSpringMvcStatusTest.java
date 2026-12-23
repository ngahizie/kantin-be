package com.asqi.scholia_kantin_be.component;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.asqi.scholia_kantin_be.component.logging.ErrorLogger;
import com.asqi.scholia_kantin_be.config.ValidasiContractConfig;
import com.asqi.scholia_kantin_be.controller.storage.StorageController;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import com.asqi.scholia_kantin_be.service.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pemetaan exception standar Spring MVC lewat MockMvc (issue #578).
 *
 * <p>Memakai endpoint storage nyata karena yang diuji adalah alur dispatcher:
 * {@code ExceptionHandlerExceptionResolver} (advice ini) berjalan lebih dulu
 * dari resolver bawaan Spring, sehingga tanpa handler eksplisit 405/415 jatuh
 * ke fallback {@code Exception} → 500.
 */
@DisplayName("GlobalExceptionHandler — 405/415 Spring MVC, bukan 500 (#578)")
class GlobalExceptionHandlerSpringMvcStatusTest {

    private StorageService storage;
    private GlobalExceptionHandler handler;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        storage = mock(StorageService.class);
        handler = new GlobalExceptionHandler(new ValidasiContractConfig(true));
        mockMvc = MockMvcBuilders.standaloneSetup(new StorageController(storage))
                .setControllerAdvice(handler)
                .build();
        TenantContext.set(IdentitasKantin.builder().userId("42").sekolahId(7L).build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("GET ke endpoint POST → 405 + Allow, bukan 500")
    void metodeTidakDidukungDijawab405() throws Exception {
        mockMvc.perform(get("/api/storage/upload"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("POST")))
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value(containsString("Metode HTTP tidak didukung")))
                .andExpect(jsonPath("$.message").value(not(containsString("kesalahan pada server"))));
    }

    @Test
    @DisplayName("POST JSON ke endpoint multipart → 415 + Accept, bukan 500")
    void mediaTypeTidakDidukungDijawab415() throws Exception {
        mockMvc.perform(post("/api/storage/upload")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folder\":\"menu\"}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(header().string("Accept", containsString("multipart/form-data")))
                .andExpect(jsonPath("$.code").value(415))
                .andExpect(jsonPath("$.message").value(containsString("Content-Type tidak didukung")))
                .andExpect(jsonPath("$.message").value(not(containsString("kesalahan pada server"))));
    }

    @Test
    @DisplayName("exception 405 tanpa daftar metode → tetap 405, tanpa NPE, tanpa Allow")
    void metodeTidakDidukungTanpaDaftarMetode() {
        ResponseEntity<?> hasil = handler.handleMethodNotSupported(
                new HttpRequestMethodNotSupportedException("GET"));

        assertThat(hasil.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(hasil.getHeaders().getAllow()).isNullOrEmpty();
        assertThat(hasil.getBody()).isInstanceOf(Response.class);
        assertThat(((Response<?>) hasil.getBody()).getCode()).isEqualTo(405);
    }

    @Test
    @DisplayName("Accept tak bisa dipenuhi → 406 tanpa body, tanpa log ERROR (#581)")
    void acceptTidakBisaDipenuhiDijawab406() throws Exception {
        Logger logHandler = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        Logger logError = (Logger) LoggerFactory.getLogger(ErrorLogger.class);
        ListAppender<ILoggingEvent> appenderHandler = new ListAppender<>();
        ListAppender<ILoggingEvent> appenderError = new ListAppender<>();
        appenderHandler.start();
        appenderError.start();
        logHandler.addAppender(appenderHandler);
        logError.addAppender(appenderError);
        try {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new EndpointJsonUji())
                    .setControllerAdvice(handler)
                    .build();

            mvc.perform(get("/api/uji/json").accept(MediaType.APPLICATION_XML))
                    .andExpect(status().isNotAcceptable())
                    .andExpect(content().string(""));
        } finally {
            logHandler.detachAppender(appenderHandler);
            logError.detachAppender(appenderError);
        }

        assertThat(appenderError.list)
                .as("406 adalah kesalahan klien — tidak boleh tercatat ERROR lewat ErrorLogger")
                .isEmpty();
        assertThat(appenderHandler.list)
                .anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage())
                            .contains("Accept klien tidak bisa dipenuhi");
                })
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    }

    @Test
    @DisplayName("exception tak terduga tetap 500 dengan pesan generik, detail tidak bocor")
    void exceptionTakTerdugaTetap500() throws Exception {
        when(storage.unggah(any(), any(), any()))
                .thenThrow(new IllegalStateException("detail internal jangan bocor"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "foto.png", "image/png", "isi".getBytes());

        mockMvc.perform(multipart("/api/storage/upload").file(file))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Terjadi kesalahan pada server"))
                .andExpect(jsonPath("$.message").value(not(containsString("detail internal"))));
    }

    /** Endpoint JSON polos untuk memicu 406 saat {@code Accept} klien tak bisa dipenuhi. */
    @RestController
    static class EndpointJsonUji {

        @GetMapping("/api/uji/json")
        ResponseEntity<?> json() {
            return CommonResponse.data("halo");
        }
    }
}
