package com.asqi.scholia_kantin_be.controller.internal;

import com.asqi.scholia_kantin_be.dto.integrasi.TopUpOnlineRequest;
import com.asqi.scholia_kantin_be.dto.integrasi.TopUpOnlineResponse;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.service.kasir.HasilMutasiSaldo;
import com.asqi.scholia_kantin_be.repository.siswa.SiswaRepository;
import com.asqi.scholia_kantin_be.service.saldo.SaldoTopUpService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Callback <b>top-up online</b> dari penyedia pembayaran — endpoint pengganti
 * jalur webhook yang dihapus di skema v2 (issue #496, lanjutan #489).
 *
 * <p><b>Mengapa di bawah {@code /api/internal/**}:</b> jalur itu sudah dijaga
 * {@code InternalSignatureFilter} — HMAC-SHA256 ({@code KANTIN_INTERNAL_SECRET})
 * + anti-replay timestamp + allowlist IP, dan <b>fail-closed</b> (rahasia kosong
 * ⇒ 503). Menaruh endpoint di sini berarti tidak perlu filter baru maupun
 * rahasia baru, dan {@code KANTIN_WEBHOOK_*} tetap tidak dihidupkan kembali.
 *
 * <p><b>Otorisasi:</b> tidak ada token pengguna dan tidak ada {@code @PerluPeran}
 * — pemanggil adalah mesin (PG/callback-be), bukan staf. Karena itu
 * {@code sekolahId} <b>wajib</b> dikirim dan divalidasi lebih dulu ke tabel
 * {@code siswa}: siswa yang bukan milik sekolah itu → <b>404</b> sebelum satu
 * baris pun ditulis (PRD §11.4). Tanpa pemeriksaan ini, penulisan lintas tenant
 * baru tertolak di lapisan DB dan muncul sebagai <b>409</b> yang menyesatkan.
 *
 * <p><b>Idempotensi:</b> kunci {@code TOPUP-ONLINE-<refId>} (tenant-scoped)
 * disusun di {@code SaldoTopUpService}; callback duplikat dibalas <b>200</b>
 * dengan {@code idempotentReplay=true} dan saldo tidak bertambah lagi — bukan
 * 409, supaya PG berhenti retry tanpa menganggap transaksinya gagal.
 *
 * <p><b>Audit</b> aksi {@code TOPUP_ONLINE} dilakukan di service dan hanya untuk
 * mutasi baru (bukan replay). Log di controller sengaja hanya memuat sekolah,
 * refId, dan nominal — tanpa nama siswa.
 */
@RestController
@RequestMapping("api/internal")
@RequiredArgsConstructor
@Slf4j
public class TopUpOnlineInternalController {

    private final SaldoTopUpService saldoTopUp;
    private final SiswaRepository siswaRepo;

    @PostMapping("topup-online")
    public ResponseEntity<Response<TopUpOnlineResponse>> topUpOnline(
            @Valid @RequestBody TopUpOnlineRequest permintaan) {

        // Tenant dulu, baru tulis: siswa sekolah lain tidak boleh membuat baris
        // saldo/mutasi di sekolah pemanggil (PRD §11.4).
        if (siswaRepo.findByIdAndSekolahId(permintaan.getSiswaId(), permintaan.getSekolahId())
                .isEmpty()) {
            throw new NotFoundEntity("Siswa tidak ditemukan pada sekolah tersebut");
        }

        HasilMutasiSaldo hasil = saldoTopUp.topUpOnline(
                permintaan.getSekolahId(),
                permintaan.getSiswaId(),
                permintaan.getNominal(),
                permintaan.getRefId(),
                permintaan.getPenyetor(),
                permintaan.getKanal(),
                // Aksi sistem/integrasi: tidak ada aktor pengguna.
                null);

        log.info("Top-up online {}: sekolah={} refId={} nominal={}",
                hasil.isIdempotentReplay() ? "replay (diabaikan)" : "baru",
                permintaan.getSekolahId(), permintaan.getRefId(), permintaan.getNominal());

        return CommonResponse.data(TopUpOnlineResponse.dari(permintaan.getRefId(), hasil));
    }
}
