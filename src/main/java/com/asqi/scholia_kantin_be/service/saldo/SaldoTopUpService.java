package com.asqi.scholia_kantin_be.service.saldo;

import com.asqi.scholia_kantin_be.component.exception.InvalidOperationException;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.component.logging.AuditLogger;
import com.asqi.scholia_kantin_be.dto.konfigurasi.PengaturanKantinResponse;
import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.JenisNotifikasi;
import com.asqi.scholia_kantin_be.enums.ReferensiTipe;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.helper.KunciIdempotensi;
import com.asqi.scholia_kantin_be.repository.siswa.SiswaRepository;
import com.asqi.scholia_kantin_be.service.kasir.HasilMutasiSaldo;
import com.asqi.scholia_kantin_be.service.kasir.LedgerSaldoService;
import com.asqi.scholia_kantin_be.service.kasir.PerintahMutasiSaldo;
import com.asqi.scholia_kantin_be.service.konfigurasi.PengaturanKantinService;
import com.asqi.scholia_kantin_be.service.integrasi.BukuKasPostingService;
import com.asqi.scholia_kantin_be.service.integrasi.NotifikasiService;
import com.asqi.scholia_kantin_be.service.integrasi.PerintahNotifikasi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service saldo: top-up tunai (TU) &amp; koreksi bendahara (PRD §9.2).
 *
 * <p><b>Top-up tunai</b> adalah satu-satunya penerimaan uang tunai modul kantin,
 * dilakukan di TU (bukan kasir). Tercatat atas nama petugas; saldo bertambah
 * sebagai <b>dana titipan</b> (bukan pendapatan — PRD §5).
 *
 * <p><b>Koreksi</b> dilakukan sebagai <b>mutasi pembalik</b> dengan alasan
 * (data tidak pernah diedit/dihapus — PRD §11.1). Semua aksi diaudit (§11.7).
 *
 * <p>Top-up <b>online</b> (via payment gateway) memakai jalur
 * {@link #topUpOnline}: saldo bertambah <b>hanya setelah</b> callback PG sukses
 * (PRD §8.2, INTEGRATIONS §5). <b>Status (issue #489):</b> endpoint webhook
 * beserta handler-nya sudah dihapus di skema v2, jadi saat ini metode ini hanya
 * dipanggil tes (batas saldo &amp; notifikasi) — belum ada jalur HTTP. Metode
 * dipertahankan karena aturan saldo/idempotensinya final dan akan dipakai lagi
 * bila top-up online diaktifkan lewat endpoint pengganti. Pencatatan saldo di
 * sini idempoten berbasis {@code refId} PG (tenant-scoped, PRD §11.3/§11.4).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SaldoTopUpService {

    private final LedgerSaldoService ledgerSaldo;
    private final SiswaRepository siswaRepo;
    private final AuditLogger auditLogger;
    private final BukuKasPostingService bukuKasPosting;
    private final NotifikasiService notifikasi;
    private final PengaturanKantinService pengaturan;

    /**
     * Ambang batas saldo efektif per siswa (PRD §9.1).
     * {@code null} = tanpa batas (sekolah belum mengatur).
     */
    private Long batasSaldoMaksimum(Long sekolahId) {
        return pengaturan.ambil(sekolahId).getBatasSaldoSiswa();
    }

    /**
     * Tegakkan min/maks per top-up (PRD §8.2). Batas saldo maksimum ditegakkan
     * di dalam seksi terkunci ledger (lihat {@link #batasSaldoMaksimum}).
     */
    private void tegakkanRentangTopUp(Long sekolahId, long nominal) {
        PengaturanKantinResponse p = pengaturan.ambil(sekolahId);
        if (p.getMinTopup() != null && nominal < p.getMinTopup()) {
            throw new InvalidOperationException(
                    "Nominal top-up kurang dari minimum Rp" + p.getMinTopup());
        }
        if (p.getMaksTopup() != null && nominal > p.getMaksTopup()) {
            throw new InvalidOperationException(
                    "Nominal top-up melebihi maksimum Rp" + p.getMaksTopup());
        }
    }

    /**
     * Top-up tunai di TU/bendahara.
     *
     * @param referensiId nomor bukti/referensi unik (mis. {@code TU-2026-0001}).
     *                    Dipakai sebagai idempotency key sehingga menyimpan
     *                    ulang bukti yang sama tidak menambah saldo dua kali.
     * @param aktorId     petugas TU (audit)
     */
    @Transactional
    public HasilMutasiSaldo topUpTunai(Long sekolahId, Long siswaId,
                                       long nominal, String penyetor, String referensiId, Long aktorId) {
        if (nominal <= 0) {
            throw new InvalidOperationException("Nominal top-up harus > 0");
        }
        if (referensiId == null || referensiId.isBlank()) {
            throw new InvalidOperationException("Nomor referensi/bukti wajib diisi");
        }
        // PRD §8.2: tolak nominal di luar rentang min/maks per top-up.
        tegakkanRentangTopUp(sekolahId, nominal);

        String keterangan = "Top-up tunai"
                + (penyetor == null || penyetor.isBlank() ? "" : " oleh " + penyetor);

        HasilMutasiSaldo hasil = ledgerSaldo.kredit(PerintahMutasiSaldo.builder()
                .sekolahId(sekolahId)
                .siswaId(siswaId)
                .jenis(JenisMutasiSaldo.TOPUP_TUNAI)
                .nominal(nominal)
                .batasSaldoMaksimum(batasSaldoMaksimum(sekolahId))
                .idempotencyKey(KunciIdempotensi.gabung("TOPUP-TUNAI-", referensiId))
                .referensiTipe(ReferensiTipe.TOPUP)
                .referensiId(referensiId)
                .keterangan(keterangan)
                .aktorId(aktorId)
                .build());

        // Audit hanya untuk mutasi baru (bukan replay idempotent).
        if (!hasil.isIdempotentReplay()) {
            auditLogger.catat(aktorId, sekolahId, "TOPUP_TUNAI", "Saldo",
                    SubjekTipe.SISWA + ":" + siswaId, keterangan,
                    null, String.valueOf(nominal));

            // Notifikasi ke ortu (PRD §8.4) — best-effort/fail-open.
            notifikasi.kirim(PerintahNotifikasi.builder()
                    .sekolahId(sekolahId)
                    .jenis(JenisNotifikasi.TOPUP_TUNAI)
                    .subjekTipe(SubjekTipe.SISWA)
                    .siswaId(siswaId)
                    .nominal(nominal)
                    .saldoSetelah(hasil.getSaldoSetelah())
                    .referensiId(referensiId)
                    .ringkasan("Top-up tunai Rp" + nominal + " berhasil")
                    .aktorId(aktorId)
                    .build());
        }
        return hasil;
    }

    /**
     * Top-up <b>online</b> via payment gateway (PRD §8.2, INTEGRATIONS §5).
     *
     * <p><b>Belum ada pemanggil HTTP</b> sejak webhook masuk dihapus di skema v2
     * (issue #489); saat ini hanya tes yang memanggilnya. Metode tetap di sini
     * sebagai inti aturan saldo untuk endpoint pengganti di masa depan.
     *
     * <p>Saldo bertambah <b>hanya</b> di sini (bukan saat ortu membuka PG), dan
     * idempoten berbasis <b>refId PG</b>: callback duplikat ≠ saldo dua kali
     * (PRD §11.3). Idempotency key bersifat <b>tenant-scoped</b> — refId PG yang
     * sama di sekolah berbeda adalah mutasi berbeda (PRD §11.4, V10).
     *
     * <p>Bukan uang fisik: {@link JenisMutasiSaldo#TOPUP_ONLINE} dicatat sebagai
     * dana titipan (bukan pendapatan — PRD §5). Aksi diaudit (§11.7).
     *
     * @param refIdPg referensi transaksi PG (kunci idempotency; wajib)
     * @param kanal   kanal pembayaran (mis. {@code QRIS}, {@code VA}) untuk keterangan
     * @param aktorId pelaku (biasanya {@code null} — aksi sistem/integrasi)
     */
    @Transactional
    public HasilMutasiSaldo topUpOnline(Long sekolahId, Long siswaId,
                                        long nominal, String refIdPg, String penyetor,
                                        String kanal, Long aktorId) {
        if (nominal <= 0) {
            throw new InvalidOperationException("Nominal top-up harus > 0");
        }
        if (refIdPg == null || refIdPg.isBlank()) {
            throw new InvalidOperationException("Referensi transaksi PG (refId) wajib diisi");
        }
        // Tenant dulu, baru tulis (PRD §11.4): siswa sekolah lain tidak boleh
        // membuat baris saldo/mutasi di sekolah pemanggil. Tanpa ini penolakan
        // baru terjadi di lapisan DB dan muncul sebagai 409 yang menyesatkan.
        if (siswaId == null || siswaRepo.findByIdAndSekolahId(siswaId, sekolahId).isEmpty()) {
            throw new NotFoundEntity("Siswa tidak ditemukan pada sekolah tersebut");
        }
        String ref = refIdPg.trim();

        // PRD §8.2: batas min/maks top-up juga berlaku untuk jalur online.
        tegakkanRentangTopUp(sekolahId, nominal);

        String keterangan = "Top-up online"
                + (kanal == null || kanal.isBlank() ? "" : " via " + kanal)
                + (penyetor == null || penyetor.isBlank() ? "" : " oleh " + penyetor);

        HasilMutasiSaldo hasil = ledgerSaldo.kredit(PerintahMutasiSaldo.builder()
                .sekolahId(sekolahId)
                .siswaId(siswaId)
                .jenis(JenisMutasiSaldo.TOPUP_ONLINE)
                .nominal(nominal)
                .batasSaldoMaksimum(batasSaldoMaksimum(sekolahId))
                .idempotencyKey(KunciIdempotensi.gabung("TOPUP-ONLINE-", ref))
                .referensiTipe(ReferensiTipe.TOPUP_ONLINE)
                .referensiId(ref)
                .keterangan(keterangan)
                .aktorId(aktorId)
                .build());

        // Audit hanya untuk mutasi baru (bukan replay idempotent).
        if (!hasil.isIdempotentReplay()) {
            auditLogger.catat(aktorId, sekolahId, "TOPUP_ONLINE", "Saldo",
                    SubjekTipe.SISWA + ":" + siswaId, keterangan,
                    null, String.valueOf(nominal));

            // Notifikasi ke ortu (PRD §8.4) — best-effort/fail-open.
            notifikasi.kirim(PerintahNotifikasi.builder()
                    .sekolahId(sekolahId)
                    .jenis(JenisNotifikasi.TOPUP_ONLINE)
                    .subjekTipe(SubjekTipe.SISWA)
                    .siswaId(siswaId)
                    .nominal(nominal)
                    .saldoSetelah(hasil.getSaldoSetelah())
                    .referensiId(ref)
                    .ringkasan("Top-up online Rp" + nominal + " berhasil"
                            + (kanal == null || kanal.isBlank() ? "" : " via " + kanal))
                    .aktorId(aktorId)
                    .build());
        }
        return hasil;
    }

    /**
     * Koreksi saldo oleh bendahara — mutasi pembalik dengan alasan (PRD §9.2).
     *
     * <p><b>Batas saldo maksimum tetap berlaku</b> untuk arah
     * {@link ArahMutasi#KREDIT} (issue #533): koreksi yang menambah saldo
     * ditolak 409 bila membuat saldo melewati plafon sekolah, sama seperti
     * top-up. Arah {@link ArahMutasi#DEBIT} sengaja tidak dibatasi agar
     * pembalik selalu bisa menurunkan saldo.
     *
     * @param arah        {@link ArahMutasi#KREDIT} menambah, {@link ArahMutasi#DEBIT}
     *                    mengurangi (mis. membatalkan top-up salah input).
     * @param referensiId nomor berita acara/referensi koreksi yang <b>unik</b>.
     *                    <b>Wajib</b> — dipakai sebagai idempotency key agar retry
     *                    jaringan/double-submit tidak menerapkan koreksi dua kali
     *                    (Aturan Emas §3.3).
     */
    @Transactional
    public HasilMutasiSaldo koreksi(Long sekolahId, Long siswaId,
                                    ArahMutasi arah, long nominal, String alasan,
                                    String referensiId, Long aktorId) {
        if (nominal <= 0) {
            throw new InvalidOperationException("Nominal koreksi harus > 0");
        }
        if (alasan == null || alasan.isBlank()) {
            throw new InvalidOperationException("Alasan koreksi wajib diisi (PRD §9.2)");
        }
        if (referensiId == null || referensiId.isBlank()) {
            throw new InvalidOperationException(
                    "Nomor referensi/berita acara koreksi wajib diisi (idempotency)");
        }

        PerintahMutasiSaldo.PerintahMutasiSaldoBuilder perintah = PerintahMutasiSaldo.builder()
                .sekolahId(sekolahId)
                .siswaId(siswaId)
                .jenis(JenisMutasiSaldo.KOREKSI)
                .nominal(nominal)
                .idempotencyKey(KunciIdempotensi.gabung("KOREKSI-", referensiId))
                .referensiTipe(ReferensiTipe.KOREKSI)
                .referensiId(referensiId)
                .keterangan("Koreksi: " + alasan)
                .aktorId(aktorId);

        // PRD §9.2: batas saldo maksimum per siswa tetap berlaku pada koreksi
        // yang MENAMBAH saldo (issue #533). Sebelumnya hanya top-up tunai/online
        // yang mengisi batas ini, sehingga bendahara bisa melewati plafon lewat
        // koreksi KREDIT dan invariant "saldo <= batas maksimum" jebol.
        // Arah DEBIT sengaja TIDAK dibatasi: koreksi pembalik harus selalu bisa
        // menurunkan saldo (membatalkan koreksi kredit salah input / void
        // transaksi sesi tertutup), dan plafon tidak relevan untuk pengurangan.
        if (arah == ArahMutasi.KREDIT) {
            perintah.batasSaldoMaksimum(batasSaldoMaksimum(sekolahId));
        }

        HasilMutasiSaldo hasil = (arah == ArahMutasi.KREDIT)
                ? ledgerSaldo.kredit(perintah.build())
                : ledgerSaldo.debit(perintah.build());

        // Audit hanya untuk mutasi baru (bukan replay idempotent).
        if (!hasil.isIdempotentReplay()) {
            long saldoSebelum = (arah == ArahMutasi.KREDIT)
                    ? hasil.getSaldoSetelah() - nominal
                    : hasil.getSaldoSetelah() + nominal;
            auditLogger.catat(aktorId, sekolahId, "KOREKSI_SALDO", "Saldo",
                    SubjekTipe.SISWA + ":" + siswaId, alasan,
                    String.valueOf(saldoSebelum), String.valueOf(hasil.getSaldoSetelah()));

            // PRD §5.1/§9.2: koreksi bendahara diposting sebagai entri penyesuaian
            // pos "Penyesuaian Kantin" (bukan mengubah entri lama). Idempoten
            // (refId dari berita acara) & fail-open — kegagalan posting tidak
            // membatalkan koreksi saldo yang sudah tercatat.
            bukuKasPosting.postingKoreksiSaldo(sekolahId, arah == ArahMutasi.KREDIT, nominal,
                    referensiId, alasan,
                    hasil.getMutasi() == null ? null : hasil.getMutasi().getId(), aktorId);
        }

        return hasil;
    }
}
