package com.asqi.scholia_kantin_be.controller.internal;

import com.asqi.scholia_kantin_be.component.GlobalExceptionHandler;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.model.MutasiSaldo;
import com.asqi.scholia_kantin_be.model.Siswa;
import com.asqi.scholia_kantin_be.repository.siswa.SiswaRepository;
import com.asqi.scholia_kantin_be.service.kasir.HasilMutasiSaldo;
import com.asqi.scholia_kantin_be.service.saldo.SaldoTopUpService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.OffsetDateTime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Endpoint internal top-up online (issue #496) — level controller.
 *
 * <p>Yang diuji di sini: kontrak permintaan/respons dan pemetaan hasil service
 * (mutasi baru vs replay). Autentikasi HMAC, validasi bean ({@code 400}), dan
 * perilaku HTTP sungguhan diuji di {@code TopUpOnlineInternalIT} — di sana
 * validator Spring aktif seperti produksi, sedangkan {@code standaloneSetup}
 * tidak menjalankan {@code @Valid} sehingga asersi 400 di sini akan menyesatkan.
 */
@DisplayName("#496 — endpoint internal top-up online")
class TopUpOnlineInternalControllerTest {

    private SaldoTopUpService saldoTopUp;
    private SiswaRepository siswaRepo;
    private MockMvc mockMvc;

    private static final String BADAN = """
            {"sekolahId":1,"siswaId":7,"nominal":50000,"refId":"PG-1","penyetor":"Ibu",
             "kanal":"QRIS"}""";

    @BeforeEach
    void setUp() {
        saldoTopUp = mock(SaldoTopUpService.class);
        siswaRepo = mock(SiswaRepository.class);
        when(siswaRepo.findByIdAndSekolahId(7L, 1L))
                .thenReturn(java.util.Optional.of(Siswa.builder().build()));
        // Validator eksplisit: tanpa ini standalone MockMvc tidak menjalankan
        // anotasi @Valid, sehingga kasus 400 tidak benar-benar teruji.
        org.springframework.validation.beanvalidation.LocalValidatorFactoryBean validator =
                new org.springframework.validation.beanvalidation.LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders
                .standaloneSetup(new TopUpOnlineInternalController(saldoTopUp, siswaRepo))
                .setControllerAdvice(new GlobalExceptionHandler(
                        mock(com.asqi.scholia_kantin_be.config.ValidasiContractConfig.class)))
                .setValidator(validator)
                .build();
    }

    private static HasilMutasiSaldo hasil(long saldoSetelah, boolean replay) {
        MutasiSaldo mutasi = mock(MutasiSaldo.class);
        when(mutasi.getId()).thenReturn(99L);
        when(mutasi.getArah()).thenReturn(com.asqi.scholia_kantin_be.enums.ArahMutasi.KREDIT);
        when(mutasi.getNominal()).thenReturn(50_000L);
        when(mutasi.getSaldoSetelah()).thenReturn(saldoSetelah);
        when(mutasi.getWaktu()).thenReturn(OffsetDateTime.parse("2026-12-07T09:00:00+07:00"));
        return HasilMutasiSaldo.builder()
                .mutasi(mutasi)
                .saldoSetelah(saldoSetelah)
                .idempotentReplay(replay)
                .build();
    }

    @Test
    @DisplayName("callback sah → 200, saldo dilaporkan, aktor null (aksi sistem)")
    void callbackSah() throws Exception {
        HasilMutasiSaldo baru = hasil(50_000L, false);
        when(saldoTopUp.topUpOnline(1L, 7L, 50_000L, "PG-1", "Ibu", "QRIS", null))
                .thenReturn(baru);

        mockMvc.perform(post("/api/internal/topup-online")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BADAN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refId").value("PG-1"))
                .andExpect(jsonPath("$.data.mutasiId").value(99))
                .andExpect(jsonPath("$.data.saldoSetelah").value(50_000))
                .andExpect(jsonPath("$.data.idempotentReplay").value(false));

        verify(saldoTopUp).topUpOnline(1L, 7L, 50_000L, "PG-1", "Ibu", "QRIS", null);
    }

    @Test
    @DisplayName("refId duplikat → tetap 200 dengan idempotentReplay=true (bukan 409)")
    void callbackDuplikat() throws Exception {
        HasilMutasiSaldo ulang = hasil(50_000L, true);
        when(saldoTopUp.topUpOnline(1L, 7L, 50_000L, "PG-1", "Ibu", "QRIS", null))
                .thenReturn(ulang);

        mockMvc.perform(post("/api/internal/topup-online")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BADAN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.idempotentReplay").value(true));
    }

    @Test
    @DisplayName("siswa milik sekolah lain → 404 dari validasi tenant, service tidak dipanggil")
    void siswaTenantLain() throws Exception {
        when(siswaRepo.findByIdAndSekolahId(7L, 1L)).thenReturn(java.util.Optional.empty());

        mockMvc.perform(post("/api/internal/topup-online")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BADAN))
                .andExpect(status().isNotFound());

        verifyNoInteractions(saldoTopUp);
    }
}
