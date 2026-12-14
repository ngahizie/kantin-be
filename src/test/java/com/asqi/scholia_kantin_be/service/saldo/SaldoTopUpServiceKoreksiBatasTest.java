package com.asqi.scholia_kantin_be.service.saldo;

import com.asqi.scholia_kantin_be.component.exception.ConflictException;
import com.asqi.scholia_kantin_be.component.logging.AuditLogger;
import com.asqi.scholia_kantin_be.dto.konfigurasi.PengaturanKantinResponse;
import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.repository.siswa.SiswaRepository;
import com.asqi.scholia_kantin_be.service.integrasi.BukuKasPostingService;
import com.asqi.scholia_kantin_be.service.integrasi.NotifikasiService;
import com.asqi.scholia_kantin_be.service.kasir.HasilMutasiSaldo;
import com.asqi.scholia_kantin_be.service.kasir.LedgerSaldoService;
import com.asqi.scholia_kantin_be.service.kasir.PerintahMutasiSaldo;
import com.asqi.scholia_kantin_be.service.konfigurasi.PengaturanKantinService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test penegakan batas saldo maksimum pada <b>koreksi bendahara</b>
 * (issue #533, PRD §9.2).
 *
 * <p>Melengkapi {@code BatasSaldoTopUpIT} (butuh Docker/Testcontainers) dengan
 * pemeriksaan cepat tanpa database: perintah yang dikirim ke ledger harus
 * membawa {@code batasSaldoMaksimum} untuk arah KREDIT, dan tetap {@code null}
 * untuk arah DEBIT agar koreksi pembalik tidak pernah ikut diblokir.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("SaldoTopUpService.koreksi — batas saldo maksimum (issue #533)")
class SaldoTopUpServiceKoreksiBatasTest {

    private static final Long SEKOLAH = 1L;
    private static final Long SISWA = 7L;
    private static final Long AKTOR = 99L;
    private static final Long PLAFON = 1_000_000L;

    @Mock
    private LedgerSaldoService ledgerSaldo;
    @Mock
    private SiswaRepository siswaRepo;
    @Mock
    private AuditLogger auditLogger;
    @Mock
    private BukuKasPostingService bukuKasPosting;
    @Mock
    private NotifikasiService notifikasi;
    @Mock
    private PengaturanKantinService pengaturan;

    @InjectMocks
    private SaldoTopUpService service;

    private void plafonSekolah(Long plafon) {
        when(pengaturan.ambil(SEKOLAH)).thenReturn(PengaturanKantinResponse.builder()
                .sekolahId(SEKOLAH)
                .batasSaldoSiswa(plafon)
                .build());
    }

    @Test
    @DisplayName("koreksi KREDIT meneruskan batasSaldoMaksimum sekolah ke ledger")
    void koreksiKreditMeneruskanPlafon() {
        plafonSekolah(PLAFON);
        when(ledgerSaldo.kredit(any())).thenReturn(HasilMutasiSaldo.baru(null, 60_000L));

        service.koreksi(SEKOLAH, SISWA, ArahMutasi.KREDIT, 10_000L,
                "tambah saldo hasil verifikasi", "BA-533-A", AKTOR);

        ArgumentCaptor<PerintahMutasiSaldo> perintah =
                ArgumentCaptor.forClass(PerintahMutasiSaldo.class);
        verify(ledgerSaldo).kredit(perintah.capture());
        assertThat(perintah.getValue().getBatasSaldoMaksimum()).isEqualTo(PLAFON);
    }

    @Test
    @DisplayName("koreksi DEBIT tidak membawa plafon — pembalik selalu bisa menurunkan saldo")
    void koreksiDebitTanpaPlafon() {
        when(ledgerSaldo.debit(any())).thenReturn(HasilMutasiSaldo.baru(null, 40_000L));

        service.koreksi(SEKOLAH, SISWA, ArahMutasi.DEBIT, 10_000L,
                "batalkan koreksi salah input", "BA-533-B", AKTOR);

        ArgumentCaptor<PerintahMutasiSaldo> perintah =
                ArgumentCaptor.forClass(PerintahMutasiSaldo.class);
        verify(ledgerSaldo).debit(perintah.capture());
        assertThat(perintah.getValue().getBatasSaldoMaksimum()).isNull();
        // DEBIT tidak perlu membaca pengaturan sama sekali.
        verifyNoInteractions(pengaturan);
    }

    @Test
    @DisplayName("koreksi KREDIT saat sekolah belum mengatur plafon → tanpa batas")
    void koreksiKreditTanpaPlafonSekolah() {
        plafonSekolah(null);
        when(ledgerSaldo.kredit(any())).thenReturn(HasilMutasiSaldo.baru(null, 5_000_000L));

        service.koreksi(SEKOLAH, SISWA, ArahMutasi.KREDIT, 5_000_000L,
                "sekolah tanpa plafon", "BA-533-C", AKTOR);

        ArgumentCaptor<PerintahMutasiSaldo> perintah =
                ArgumentCaptor.forClass(PerintahMutasiSaldo.class);
        verify(ledgerSaldo).kredit(perintah.capture());
        assertThat(perintah.getValue().getBatasSaldoMaksimum()).isNull();
    }

    @Test
    @DisplayName("409 dari ledger diteruskan & tidak ada audit/posting buku kas")
    void koreksiKreditDitolakPlafonTidakMencatat() {
        plafonSekolah(PLAFON);
        when(ledgerSaldo.kredit(any())).thenThrow(new ConflictException(
                "Mutasi ditolak: saldo akan melebihi batas maksimum Rp" + PLAFON
                        + " (saldo sekarang Rp1000000)"));

        assertThatThrownBy(() -> service.koreksi(SEKOLAH, SISWA, ArahMutasi.KREDIT,
                1_001_000L, "nominal keliru", "BA-533-D", AKTOR))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("batas maksimum");

        // Gagal di ledger → tidak boleh ada jejak audit maupun posting buku kas.
        verifyNoInteractions(auditLogger, bukuKasPosting, notifikasi);
    }
}
