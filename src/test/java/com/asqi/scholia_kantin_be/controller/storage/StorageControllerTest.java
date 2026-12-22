package com.asqi.scholia_kantin_be.controller.storage;

import com.asqi.scholia_kantin_be.component.GlobalExceptionHandler;
import com.asqi.scholia_kantin_be.config.ValidasiContractConfig;
import com.asqi.scholia_kantin_be.dto.storage.UploadResponse;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import com.asqi.scholia_kantin_be.service.storage.StorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayInputStream;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Uji wiring {@link StorageController}: tenant dari konteks, upload, dan header berkas. */
@DisplayName("StorageController — wiring upload & header berkas")
class StorageControllerTest {

    private StorageService storage;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        storage = mock(StorageService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new StorageController(storage))
                .setControllerAdvice(new GlobalExceptionHandler(new ValidasiContractConfig(true)))
                .build();
        TenantContext.set(IdentitasKantin.builder().userId("42").sekolahId(7L).build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("upload memakai tenant dari konteks & mengembalikan url/path")
    void uploadMemakaiTenantDariKonteks() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "foto.png", "image/png", "isi".getBytes());
        when(storage.unggah(eq(7L), eq("menu"), any()))
                .thenReturn(UploadResponse.builder()
                        .path("sekolah-7/menu/a.png")
                        .url("https://cdn.test/kantin/sekolah-7/menu/a.png")
                        .namaAsli("foto.png")
                        .ukuran(3)
                        .build());

        mockMvc.perform(multipart("/api/storage/upload").file(file).param("folder", "menu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.path").value("sekolah-7/menu/a.png"))
                .andExpect(jsonPath("$.data.url").value("https://cdn.test/kantin/sekolah-7/menu/a.png"));

        verify(storage).unggah(eq(7L), eq("menu"), any());
    }

    @Test
    @DisplayName("upload tanpa part file dijawab 400 menyebut bagian file, bukan 500 (#574)")
    void uploadTanpaPartFileDijawab400() throws Exception {
        mockMvc.perform(multipart("/api/storage/upload").param("folder", "menu"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("file")));
    }

    @Test
    @DisplayName("file mengirim nosniff, CSP, no-store, dan nama berkas dari path")
    void fileMengirimHeaderKeamananDanNamaBerkas() throws Exception {
        when(storage.buka(7L, "sekolah-7/menu/foto.png"))
                .thenReturn(new ByteArrayInputStream("isi".getBytes()));

        mockMvc.perform(get("/api/storage/file").param("path", "sekolah-7/menu/foto.png"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; sandbox"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        "inline;filename=\"foto.png\""))
                .andExpect(header().string("Content-Disposition", not(containsString("null"))))
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andExpect(content().string("isi"));
    }

    @Test
    @DisplayName("nama berkas dengan kutip disaring dan tidak pernah berisi null")
    void namaBerkasKutipDisaring() throws Exception {
        String path = "sekolah-7/menu/a\"b.png";
        when(storage.buka(7L, path))
                .thenReturn(new ByteArrayInputStream("isi".getBytes()));

        mockMvc.perform(get("/api/storage/file").param("path", path))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "inline;filename=\"a_b.png\""))
                .andExpect(header().string("Content-Disposition", not(containsString("null"))));
    }

    @Test
    @DisplayName("path tanpa segmen berkas memakai fallback, bukan filename=null")
    void pathTanpaNamaBerkasMemakaiFallback() throws Exception {
        when(storage.buka(7L, "sekolah-7/menu/"))
                .thenReturn(new ByteArrayInputStream("isi".getBytes()));

        mockMvc.perform(get("/api/storage/file").param("path", "sekolah-7/menu/"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "inline;filename=\"berkas\""))
                .andExpect(header().string("Content-Disposition", not(containsString("null"))))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }
}
