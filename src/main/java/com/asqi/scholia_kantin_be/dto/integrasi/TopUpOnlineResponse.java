package com.asqi.scholia_kantin_be.dto.integrasi;

import com.asqi.scholia_kantin_be.dto.saldo.MutasiKoreksiItem;
import com.asqi.scholia_kantin_be.service.kasir.HasilMutasiSaldo;
import lombok.Builder;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * Respons callback top-up online — issue #496.
 *
 * <p>Memuat {@code refId} yang dikirim pemanggil supaya PG bisa mencocokkan
 * balasan dengan transaksinya, plus {@code idempotentReplay} sebagai penanda
 * bahwa permintaan ini adalah pengulangan: <b>sukses tanpa mutasi baru</b>
 * (bukan error), sehingga PG berhenti melakukan retry.
 *
 * <p>Tidak memuat nama/identitas siswa — hanya id dan angka saldo, sesuai
 * prinsip tidak membocorkan PII di respons integrasi.
 */
@Data
@Builder
public class TopUpOnlineResponse {

    /** Referensi transaksi PG yang dikirim pemanggil (dikembalikan apa adanya). */
    private String refId;

    /** ID baris ledger yang terbentuk (null bila hasil tidak membawa mutasi). */
    private Long mutasiId;

    private long saldoSebelum;

    private long saldoSetelah;

    /** {@code true} = pengulangan refId yang sama; saldo tidak bertambah lagi. */
    private boolean idempotentReplay;

    private OffsetDateTime waktu;

    /**
     * Proyeksi hasil mutasi ke respons integrasi.
     *
     * @param refId referensi PG dari permintaan
     * @param hasil hasil {@code SaldoTopUpService.topUpOnline(...)}
     */
    public static TopUpOnlineResponse dari(String refId, HasilMutasiSaldo hasil) {
        if (hasil == null) {
            return TopUpOnlineResponse.builder().refId(refId).build();
        }
        MutasiKoreksiItem mutasi = hasil.getMutasi() == null
                ? null : MutasiKoreksiItem.dari(hasil.getMutasi());
        return TopUpOnlineResponse.builder()
                .refId(refId)
                .mutasiId(mutasi == null ? null : mutasi.getId())
                .saldoSebelum(mutasi == null ? hasil.getSaldoSetelah() : mutasi.getSaldoSebelum())
                .saldoSetelah(hasil.getSaldoSetelah())
                .idempotentReplay(hasil.isIdempotentReplay())
                .waktu(mutasi == null ? null : mutasi.getWaktu())
                .build();
    }
}
