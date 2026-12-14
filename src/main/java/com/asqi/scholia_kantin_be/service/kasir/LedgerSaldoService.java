package com.asqi.scholia_kantin_be.service.kasir;

import com.asqi.scholia_kantin_be.component.exception.ConflictException;
import com.asqi.scholia_kantin_be.component.exception.InvariantViolationException;
import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.ReferensiTipe;
import com.asqi.scholia_kantin_be.helper.IdGenerator;
import com.asqi.scholia_kantin_be.helper.JamKantin;
import com.asqi.scholia_kantin_be.helper.KunciIdempotensi;
import com.asqi.scholia_kantin_be.model.Saldo;
import com.asqi.scholia_kantin_be.model.MutasiSaldo;
import com.asqi.scholia_kantin_be.repository.saldo.SaldoRepository;
import com.asqi.scholia_kantin_be.repository.siswa.SiswaRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import com.asqi.scholia_kantin_be.repository.saldo.MutasiSaldoRepository;
import com.asqi.scholia_kantin_be.repository.projection.BelanjaSiswa;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Service inti ledger saldo — <b>satu-satunya pintu</b> perubahan saldo.
 *
 * <p><b>Aturan emas yang ditegakkan di sini (PRD §11.1, §11.2, §11.3):</b>
 * <ol>
 *   <li><b>Append-only.</b> Setiap perubahan = satu baris {@code saldo_ledger}
 *       baru. Tidak pernah UPDATE/DELETE (dijaga {@code @Immutable} + trigger DB).</li>
 *   <li><b>Atomik &amp; bebas race.</b> Saldo diambil dengan
 *       {@code SELECT ... FOR UPDATE} pada {@code saldo_cache} sehingga dua
 *       kasir tidak bisa memotong saldo yang sama bersamaan.</li>
 *   <li><b>Saldo tak boleh minus.</b> Diperiksa di sini (409) dan dijaga
 *       CHECK constraint DB sebagai jaring terakhir.</li>
 *   <li><b>Idempotency.</b> {@code idempotency_key} UNIQUE: key yang sama
 *       mengembalikan hasil lama, tidak memotong dua kali.</li>
 * </ol>
 *
 * <p>Service ini <b>tidak</b> menyentuh tenant context langsung — pemanggil
 * (mis. {@code TapService}) mengisi {@code sekolahId} pada perintah, lalu
 * {@link #terapkan} memverifikasi bahwa {@code siswaId} benar-benar milik
 * {@code sekolahId} itu (404 bila bukan, issue #519) sebelum menyentuh tabel
 * saldo.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LedgerSaldoService {

    private final MutasiSaldoRepository ledgerRepo;
    private final SaldoRepository cacheRepo;
    private final SiswaRepository siswaRepo;
    private final IdGenerator idGenerator;
    private final JamKantin jam;
    private final EntityManager entityManager;

    // ────────────────────────────────────────────────────────────────
    // MUTASI (WAJIB di dalam transaksi pemanggil)
    // ────────────────────────────────────────────────────────────────

    /**
     * Tambah saldo (top-up, refund, void penjualan, koreksi masuk).
     *
     * <p>{@code MANDATORY}: harus berjalan di dalam transaksi pemanggil agar
     * debit + kredit + transaksi kasir menjadi <b>satu</b> transaksi DB.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public HasilMutasiSaldo kredit(PerintahMutasiSaldo perintah) {
        return terapkan(ArahMutasi.KREDIT, perintah, false);
    }

    /**
     * Kurangi saldo (penjualan, koreksi keluar). Melempar
     * {@link ConflictException} bila saldo kurang (409) — <b>tanpa</b> menyentuh
     * ledger.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public HasilMutasiSaldo debit(PerintahMutasiSaldo perintah) {
        return terapkan(ArahMutasi.DEBIT, perintah, false);
    }

    /**
     * Kurangi saldo <b>sebanyak sisa</b> yang ada (PRD §9.3 — refund siswa
     * keluar). Nominal <b>ditentukan dari saldo berjalan</b>, bukan masukan,
     * sehingga saldo pasti menjadi 0 (tidak bisa salah ketik nominal).
     *
     * <p>Gagal ({@link ConflictException}) bila saldo sudah 0 — tidak ada yang
     * dapat direfund. Idempoten lewat {@code idempotencyKey}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public HasilMutasiSaldo debitSisaPenuh(PerintahMutasiSaldo perintah) {
        return terapkan(ArahMutasi.DEBIT, perintah, true);
    }

    /**
     * Pindahkan <b>seluruh</b> saldo sumber ke tujuan (saudara kandung, PRD
     * §9.3) dalam <b>satu</b> transaksi: satu kaki DEBIT (sumber → 0) + satu
     * kaki KREDIT (tujuan += nominal). Bila kaki kredit gagal, kaki debit ikut
     * di-rollback (atomik) — saldo tidak boleh "hilang" di tengah.
     *
     * <p>Idempoten lewat {@code referensiId} (nomor berita acara): replay
     * mengembalikan kaki debit lama tanpa mutasi baru.
     *
     * @return hasil kaki <b>keluar</b> (sumber) — {@code saldoSetelah} = 0
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public HasilMutasiSaldo pindahSaldo(Long sekolahId, Long sumberId,
                                        Long tujuanId, String referensiId, String keterangan,
                                        Long aktorId) {
        String keySumber = KunciIdempotensi.gabung("TRANSFER-", referensiId);

        // Idempotency: replay → kembalikan kaki keluar lama tanpa menyentuh saldo.
        Optional<MutasiSaldo> lama = ledgerRepo.findBySekolahIdAndIdempotencyKey(sekolahId, keySumber);
        if (lama.isPresent()) {
            return HasilMutasiSaldo.replay(lama.get());
        }

        HasilMutasiSaldo keluar = terapkan(ArahMutasi.DEBIT, PerintahMutasiSaldo.builder()
                .sekolahId(sekolahId).siswaId(sumberId)
                .jenis(JenisMutasiSaldo.TRANSFER).nominal(0L)
                .idempotencyKey(keySumber).referensiTipe(ReferensiTipe.TRANSFER).referensiId(referensiId)
                .keterangan(keterangan).aktorId(aktorId).build(), true);

        long nominal = keluar.getMutasi().getNominal() == null ? 0L : keluar.getMutasi().getNominal();

        // Kaki masuk — key turunan agar tidak bentrok dengan kaki keluar, tetapi
        // tetap idempoten (replay kredit tidak menambah saldo dua kali).
        terapkan(ArahMutasi.KREDIT, PerintahMutasiSaldo.builder()
                .sekolahId(sekolahId).siswaId(tujuanId)
                .jenis(JenisMutasiSaldo.TRANSFER).nominal(nominal)
                .idempotencyKey(KunciIdempotensi.gabung(keySumber, "-MASUK")).referensiTipe(ReferensiTipe.TRANSFER).referensiId(referensiId)
                .keterangan(keterangan).aktorId(aktorId).build(), false);

        return keluar;
    }

    private HasilMutasiSaldo terapkan(ArahMutasi arah, PerintahMutasiSaldo perintah, boolean seluruhSaldo) {
        validasi(perintah, seluruhSaldo);

        // 1) Idempotency: key sama (per sekolah) → kembalikan hasil lama (tanpa mutasi baru).
        if (perintah.getIdempotencyKey() != null) {
            Optional<MutasiSaldo> lama = ledgerRepo.findBySekolahIdAndIdempotencyKey(
                    perintah.getSekolahId(), perintah.getIdempotencyKey());
            if (lama.isPresent()) {
                MutasiSaldo mutasiLama = lama.get();
                pastikanKonteksReplaySama(mutasiLama, perintah, arah, seluruhSaldo);
                log.debug("Idempotency replay saldo key={} → saldoSetelah={}",
                        perintah.getIdempotencyKey(), mutasiLama.getSaldoSetelah());
                return HasilMutasiSaldo.replay(mutasiLama);
            }
        }

        // 2) Kepemilikan siswa (PRD §11.4, issue #519). Dicek di pintu tunggal ini
        //    agar berlaku untuk SEMUA jalur (top-up tunai, koreksi, refund, tap,
        //    void) — termasuk pemanggil yang ditambahkan nanti. Tanpa cek ini,
        //    INSERT baris cache di bawah ditolak FK `fk_saldo_siswa` dan berubah
        //    menjadi 409 "data ganda" yang menyesatkan, padahal penyebabnya siswa
        //    milik sekolah lain.
        if (!siswaRepo.existsByIdAndSekolahId(perintah.getSiswaId(), perintah.getSekolahId())) {
            throw new NotFoundEntity("Siswa tidak ditemukan pada sekolah tersebut");
        }

        // 2b) Pastikan baris cache ada, lalu KUNCI (FOR UPDATE) — serialisasi per subjek.
        cacheRepo.pastikanBarisAda(perintah.getSekolahId(), perintah.getSiswaId());
        Saldo cache = cacheRepo.kunciUntukUpdate(perintah.getSekolahId(), perintah.getSiswaId())
                .orElseThrow(() -> new NotFoundEntity("Baris saldo tidak ditemukan"));
        // SELECT FOR UPDATE tidak otomatis me-refresh entity yang sudah ada di persistence context.
        // TapService membaca cache saat validasi sebelum debit, jadi refresh setelah lock wajib.
        entityManager.refresh(cache, LockModeType.PESSIMISTIC_WRITE);

        // 3) Pertahanan berlapis pada baris yang sudah dikunci: lookup di atas
        //    sudah tenant-scoped, jadi kondisi ini normalnya tidak pernah gagal.
        //    Tetap dipertahankan agar invarian "baris saldo hanya untuk sekolah
        //    pemanggil" eksplisit bila kunci di masa depan berubah cakupannya.
        if (!cache.getSekolahId().equals(perintah.getSekolahId())) {
            throw new NotFoundEntity("Saldo tidak ditemukan");
        }

        long sebelum = cache.getSaldo() == null ? 0L : cache.getSaldo();

        // Nominal: dari perintah, atau SELURUH saldo berjalan (refund/pindah §9.3).
        long nominal = seluruhSaldo ? sebelum : perintah.getNominal();
        if (seluruhSaldo && sebelum <= 0) {
            throw new ConflictException("Saldo kosong — tidak ada yang dapat dipindahkan/direfund");
        }

        long setelah = (arah == ArahMutasi.KREDIT) ? sebelum + nominal
                : sebelum - nominal;

        // 4) Anti saldo minus (PRD §11.2) — gagal lebih awal dengan pesan jelas.
        if (setelah < 0) {
            throw new ConflictException("Saldo kurang Rp" + (-setelah));
        }

        // 4b) Batas saldo maksimum (PRD §8.2/§9.1/§9.4, issue #112) — ditegakkan
        //     DI DALAM seksi terkunci (FOR UPDATE) agar bebas race: dua top-up
        //     bersamaan tak bisa melampaui plafon. Hanya relevan untuk KREDIT.
        //     Sejak #533 jalur koreksi KREDIT juga mengisi batas ini, jadi pesan
        //     dibuat netral ("Mutasi") — bukan "Top-up" — agar bendahara tidak
        //     melihat istilah yang salah saat melakukan koreksi saldo.
        if (arah == ArahMutasi.KREDIT && perintah.getBatasSaldoMaksimum() != null
                && setelah > perintah.getBatasSaldoMaksimum()) {
            throw new ConflictException("Mutasi ditolak: saldo akan melebihi batas maksimum Rp"
                    + perintah.getBatasSaldoMaksimum()
                    + " (saldo sekarang Rp" + sebelum + ")");
        }

        // 5) Baris ledger baru (append-only).
        OffsetDateTime now = jam.sekarang();
        MutasiSaldo mutasi = MutasiSaldo.builder()
                .id(idGenerator.berikutnyaLong())
                .sekolahId(perintah.getSekolahId())
                .siswaId(perintah.getSiswaId())
                .arah(arah)
                .jenis(perintah.getJenis())
                .nominal(nominal)
                .saldoSetelah(setelah)
                .transaksiId(perintah.getTransaksiId())
                .idempotencyKey(perintah.getIdempotencyKey())
                .referensiTipe(perintah.getReferensiTipe() == null
                        ? null : perintah.getReferensiTipe().name())
                .referensiId(perintah.getReferensiId())
                .keterangan(perintah.getKeterangan())
                .aktorId(perintah.getAktorId())
                .waktu(now)
                .createdAt(now)
                .build();

        try {
            ledgerRepo.save(mutasi);
        } catch (DataIntegrityViolationException e) {
            // Balapan idempotency: dua request dengan key sama (per sekolah) nyaris bersamaan.
            // Yang kalah memakai hasil pemenang (idempotent, bukan error) — TAPI hanya
            // bila konteksnya sama. Jalur ini tidak boleh melewati cek yang dipakai
            // pra-cek, kalau tidak baris pemenang milik siswa/alur lain tetap bocor.
            if (perintah.getIdempotencyKey() != null) {
                MutasiSaldo pemenang = ledgerRepo.findBySekolahIdAndIdempotencyKey(
                                perintah.getSekolahId(), perintah.getIdempotencyKey())
                        .orElseThrow(() -> e);
                pastikanKonteksReplaySama(pemenang, perintah, arah, seluruhSaldo);
                return HasilMutasiSaldo.replay(pemenang);
            }
            throw e;
        }

        // 6) Perbarui cache (baris sudah terkunci).
        cache.setSaldo(setelah);
        cache.setUpdatedAt(now);
        cacheRepo.save(cache);

        return HasilMutasiSaldo.baru(mutasi, setelah);
    }

    /**
     * Pastikan mutasi hasil replay benar-benar operasi yang diminta.
     *
     * <p>Kunci idempotensi unik per tenant, bukan per subjek, dan dipakai bersama
     * beberapa alur (top-up, koreksi, refund, void, transfer). Replay yang salah
     * konteks membuat operasi kedua jadi no-op yang dilaporkan sukses sekaligus
     * membocorkan nominal/saldo subjek lain — karenanya ditolak 409.
     *
     * <p>Nominal dibandingkan hanya pada mode nominal tetap. Untuk refund/pindah
     * ({@code seluruhSaldo}) nominal diambil dari saldo berjalan, jadi membandingkan
     * dengan nilai perintah (0) akan menolak replay yang sah.
     */
    private void pastikanKonteksReplaySama(MutasiSaldo lama, PerintahMutasiSaldo perintah,
                                           ArahMutasi arah, boolean seluruhSaldo) {
        if (!Objects.equals(lama.getSiswaId(), perintah.getSiswaId())) {
            throw new ConflictException("Kunci idempotensi dipakai untuk siswa lain");
        }
        if (lama.getJenis() != perintah.getJenis()) {
            throw new ConflictException("Kunci idempotensi dipakai untuk jenis mutasi lain");
        }
        if (lama.getArah() != arah) {
            throw new ConflictException("Kunci idempotensi dipakai untuk arah mutasi lain");
        }
        if (!seluruhSaldo && !Objects.equals(lama.getNominal(), perintah.getNominal())) {
            throw new ConflictException("Kunci idempotensi dipakai untuk nominal lain");
        }
    }

    private void validasi(PerintahMutasiSaldo p, boolean seluruhSaldo) {
        if (p.getSekolahId() == null) {
            throw new InvariantViolationException("sekolahId wajib diisi");
        }
        if (p.getSiswaId() == null) {
            throw new InvariantViolationException("subjek wajib diisi");
        }
        if (p.getJenis() == null) {
            throw new InvariantViolationException("jenis mutasi wajib diisi");
        }
        // Nominal > 0 wajib, KECUALI mode "seluruh saldo" (nominal diambil dari
        // saldo berjalan, bukan masukan — PRD §9.3 refund/pindah).
        if (!seluruhSaldo && p.getNominal() <= 0) {
            throw new InvariantViolationException("nominal harus > 0");
        }
    }

    // ────────────────────────────────────────────────────────────────
    // BACA (read-only)
    // ────────────────────────────────────────────────────────────────

    /** Saldo berjalan satu subjek (0 bila belum pernah ada mutasi). */
    @Transactional(readOnly = true)
    public long saldo(Long sekolahId, Long siswaId) {
        return cacheRepo.findBySekolahIdAndSiswaId(sekolahId, siswaId)
                .map(c -> c.getSaldo() == null ? 0L : c.getSaldo())
                .orElse(0L);
    }

    /**
     * Hitung ulang saldo dari ledger (sumber kebenaran) — untuk audit &amp;
     * deteksi drift cache (PRD §11.1).
     */
    @Transactional(readOnly = true)
    public long hitungUlangDariLedger(Long sekolahId, Long siswaId) {
        Long hasil = ledgerRepo.hitungSaldoDariLedger(sekolahId, siswaId, ArahMutasi.KREDIT);
        return hasil == null ? 0L : hasil;
    }

    /**
     * Total belanja bersih hari ini untuk satu subjek — dasar pemeriksaan
     * <b>limit harian</b> (PRD §6.1 tahap 5). Transaksi yang sudah di-void
     * dikurangi (net) agar tidak lagi memakan jatah limit (PRD §6.3).
     */
    @Transactional(readOnly = true)
    public long belanjaHariIni(Long sekolahId, Long siswaId) {
        Long hasil = ledgerRepo.hitungBelanjaBersihSejak(
                sekolahId, siswaId, ArahMutasi.DEBIT,
                List.of(JenisMutasiSaldo.PENJUALAN, JenisMutasiSaldo.VOID_PENJUALAN),
                jam.awalHariIni());
        return hasil == null ? 0L : hasil;
    }

    /**
     * Total belanja bersih hari ini untuk <b>banyak</b> subjek sekaligus —
     * versi batch dari {@link #belanjaHariIni} (issue #413).
     *
     * <p>Satu query {@code GROUP BY siswa_id} untuk seluruh {@code siswaIds},
     * sehingga pemanggil daftar (mis. rincian saldo mengendap) tidak lagi
     * menjalankan query per siswa (N+1). Semantik nilai sama persis dengan
     * {@link #belanjaHariIni}: net (void dikurangkan), reset 00:00 waktu sekolah.
     *
     * @param sekolahId tenant pemanggil
     * @param siswaIds  subjek yang diminta (boleh kosong)
     * @return peta {@code siswaId → total}; siswa tanpa mutasi hari ini tidak ada
     *         di peta (pemanggil memakai 0)
     */
    @Transactional(readOnly = true)
    public Map<Long, Long> belanjaHariIniBanyak(Long sekolahId, Collection<Long> siswaIds) {
        if (sekolahId == null || siswaIds == null || siswaIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> hasil = new HashMap<>();
        for (BelanjaSiswa b : ledgerRepo.belanjaBersihPerSiswaSejak(
                sekolahId, siswaIds, ArahMutasi.DEBIT,
                List.of(JenisMutasiSaldo.PENJUALAN, JenisMutasiSaldo.VOID_PENJUALAN),
                jam.awalHariIni())) {
            if (b.getSiswaId() != null) {
                hasil.put(b.getSiswaId(), b.getTotal() == null ? 0L : b.getTotal());
            }
        }
        return hasil;
    }

    /** Riwayat mutasi terbaru satu subjek (PRD §8.4). */
    @Transactional(readOnly = true)
    public List<MutasiSaldo> riwayatTerbaru(Long sekolahId, Long siswaId, int batas) {
        return ledgerRepo.riwayatTerbaru(sekolahId, siswaId,
                org.springframework.data.domain.PageRequest.of(0, Math.max(1, batas)));
    }
}
