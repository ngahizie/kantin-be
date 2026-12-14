package com.asqi.scholia_kantin_be.service.kasir;

import com.asqi.scholia_kantin_be.dto.kasir.TapRequest;
import com.asqi.scholia_kantin_be.dto.kasir.TapResponse;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.enums.MetodeBayar;
import com.asqi.scholia_kantin_be.enums.SubjekTipe;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.service.integrasi.InfoKartu;
import com.asqi.scholia_kantin_be.service.integrasi.InfoMenu;
import com.asqi.scholia_kantin_be.service.integrasi.KartuLookupPort;
import com.asqi.scholia_kantin_be.service.integrasi.MenuLookupPort;
import com.asqi.scholia_kantin_be.dto.konfigurasi.PengaturanKantinRequest;
import com.asqi.scholia_kantin_be.service.konfigurasi.PengaturanKantinService;
import com.asqi.scholia_kantin_be.service.stok.LedgerStokService;
import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import com.asqi.scholia_kantin_be.support.FixtureInduk;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji integrasi alur tap end-to-end (PRD §6.1–6.2) dengan PostgreSQL nyata.
 *
 * <p>Memakai <b>fake</b> {@link KartuLookupPort} &amp; {@link MenuLookupPort}
 * (menyembunyikan ketergantungan Q7 &amp; Fase 5), tetapi ledger, stok, sesi,
 * transaksi, idempotency, dan locking berjalan nyata.
 */
// v2: KartuLookupLokal/CariSiswaLokal @Primary aktif saat kantin.siswa.sumber=lokal
// (default) sehingga bertabrakan dengan fake @Primary milik kelas ini.
@SpringBootTest(properties = "kantin.siswa.sumber=integrasi")
@TestPropertySource(properties = "kantin.demo.enabled=false")
@Import({TestcontainersConfig.class, TapServiceIT.FakePortConfig.class})
@EnabledIfDockerAvailable
class TapServiceIT {

    private static final long SEKOLAH = 1L;
    private static final long SISWA = 7L;
    private static final long MENU_NASI = 10L;
    private static final long MENU_ES = 20L;
    private static final long TITIK = 1L;
    private static final String UID = "A1B2C3D4";

    @Autowired
    private TapService tapService;

    @Autowired
    private SesiKasirService sesiKasirService;

    @Autowired
    private LedgerSaldoService ledgerSaldo;

    @Autowired
    private LedgerStokService ledgerStok;

    @Autowired
    private PengaturanKantinService pengaturan;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    private final IdentitasKantin petugas = IdentitasKantin.builder()
            .userId("555").nama("Petugas A").sekolahId(SEKOLAH).build();

    @BeforeEach
    void bersihkan() {
        jdbc.execute("TRUNCATE TABLE transaksi_tertunda, transaksi_item, transaksi, "
                + "sesi_kasir, titik_kasir, mutasi_saldo, saldo, riwayat_stok, stok, "
                + "pengaturan_kantin CASCADE");

        FixtureInduk.sekolah(jdbc, SEKOLAH, 10L);

        FixtureInduk.penggunaUmum(jdbc, SEKOLAH);

        FixtureInduk.kategoriUmum(jdbc, SEKOLAH);

        FixtureInduk.kartu(jdbc, SEKOLAH, SISWA, UID);
        FixtureInduk.siswa(jdbc, SEKOLAH, SISWA);
        FixtureInduk.menu(jdbc, SEKOLAH, MENU_NASI, MENU_ES);
        jdbc.update("INSERT INTO titik_kasir (id, sekolah_id, nama, is_active, created_at, updated_at) "
                + "VALUES (?, ?, 'Kasir 1', true, now(), now())", TITIK, SEKOLAH);

        // Modal awal: saldo siswa 50.000 & stok menu.
        tx.executeWithoutResult(s -> ledgerSaldo.kredit(PerintahMutasiSaldo.builder()
                .sekolahId(SEKOLAH).subjekTipe(SubjekTipe.SISWA).siswaId(SISWA)
                .jenis(JenisMutasiSaldo.TOPUP_TUNAI).nominal(50_000).idempotencyKey("seed-saldo").build()));
        tx.executeWithoutResult(s -> ledgerStok.masukBarang(SEKOLAH, MENU_NASI, 20, 4_000, "BARANG_MASUK", "BM-1", 1L));
        tx.executeWithoutResult(s -> ledgerStok.masukBarang(SEKOLAH, MENU_ES, 20, 2_000, "BARANG_MASUK", "BM-2", 1L));
    }

    private TapRequest request(String key, int qtyNasi, int qtyEs) {
        TapRequest r = new TapRequest();
        r.setRfidUid(UID);
        r.setTitikKasirId(TITIK);
        r.setIdempotencyKey(key);
        var items = new java.util.ArrayList<TapRequest.ItemTap>();
        if (qtyNasi > 0) {
            var nasi = new TapRequest.ItemTap();
            nasi.setMenuId(MENU_NASI);
            nasi.setQty(qtyNasi);
            items.add(nasi);
        }
        if (qtyEs > 0) {
            var es = new TapRequest.ItemTap();
            es.setMenuId(MENU_ES);
            es.setQty(qtyEs);
            items.add(es);
        }
        r.setItems(items);
        return r;
    }

    @Test
    @DisplayName("tap sukses — potong saldo, kurangi stok, catat transaksi + snapshot HPP")
    void tapSukses() {
        TapResponse resp = tapService.tap(SEKOLAH, petugas, request("tap-1", 2, 1));

        // total = 2×8000 + 1×5000 = 21.000
        assertThat(resp.getTotal()).isEqualTo(21_000L);
        assertThat(resp.getSaldoSisa()).isEqualTo(29_000L);
        assertThat(resp.getNama()).isEqualTo("Budi");
        assertThat(resp.getKelas()).isEqualTo("5A");
        assertThat(resp.getNis()).isEqualTo("NIS-0007");

        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(29_000L);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(18);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_ES)).isEqualTo(19);

        // Snapshot HPP & total_hpp benar.
        Long totalHpp = jdbc.queryForObject(
                "SELECT total_hpp FROM transaksi WHERE id = ?", Long.class, resp.getTransaksiId());
        assertThat(totalHpp).isEqualTo(2 * 4_000L + 1 * 2_000L); // 10.000
    }

    @Test
    @DisplayName("tap konkuren — saldo cache dan ledger tetap konsisten")
    void tapKonkurenTidakMembuatSaldoMinus() throws Exception {
        jdbc.execute("TRUNCATE TABLE mutasi_saldo, saldo CASCADE");
        tx.executeWithoutResult(s -> ledgerSaldo.kredit(PerintahMutasiSaldo.builder()
                .sekolahId(SEKOLAH).subjekTipe(SubjekTipe.SISWA).siswaId(SISWA)
                .jenis(JenisMutasiSaldo.TOPUP_TUNAI).nominal(25_000)
                .idempotencyKey("seed-concurrent").build()));

        // Buka sesi sebelum fan-out agar test mengisolasi konkurensi saldo/stok,
        // bukan race pembuatan sesi kasir.
        tapService.tap(SEKOLAH, petugas, request("warmup-session", 1, 0));
        tx.executeWithoutResult(s -> ledgerSaldo.kredit(PerintahMutasiSaldo.builder()
                .sekolahId(SEKOLAH).subjekTipe(SubjekTipe.SISWA).siswaId(SISWA)
                .jenis(JenisMutasiSaldo.TOPUP_TUNAI).nominal(7_500)
                .idempotencyKey("restore-concurrent").build()));
        tx.executeWithoutResult(s -> ledgerStok.masukBarang(SEKOLAH, MENU_NASI, 1, 4_000, "BARANG_MASUK", "restore-concurrent", 1L));

        int paralel = 10;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(paralel);
        var mulai = new java.util.concurrent.CountDownLatch(1);
        var sukses = new java.util.concurrent.atomic.AtomicInteger();
        var ditolak = new java.util.concurrent.atomic.AtomicInteger();
        var futures = new java.util.ArrayList<java.util.concurrent.Future<Void>>();
        for (int i = 0; i < paralel; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                mulai.await();
                try {
                    tapService.tap(SEKOLAH, petugas, request("concurrent-" + index, 1, 0));
                    sukses.incrementAndGet();
                } catch (com.asqi.scholia_kantin_be.component.exception.ConflictException e) {
                    ditolak.incrementAndGet();
                }
                return null;
            }));
        }
        mulai.countDown();
        for (var future : futures) future.get();
        pool.shutdown();

        long saldo = ledgerSaldo.saldo(SEKOLAH, SISWA);
        assertThat(sukses.get()).isEqualTo(3);
        assertThat(ditolak.get()).isEqualTo(7);
        assertThat(saldo).isEqualTo(500L); // 25.000 - 8.000 (warmup) + 7.500 (restore) - 3×8.000
        assertThat(ledgerSaldo.hitungUlangDariLedger(SEKOLAH, SISWA)).isEqualTo(saldo);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(17);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isEqualTo(4); // termasuk tap pembuka sesi
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT saldo_setelah) FROM mutasi_saldo WHERE arah = 'DEBIT'", Integer.class)).isEqualTo(4); // termasuk tap pembuka sesi
    }

    @Test
    @DisplayName("idempotency — tap ganda dengan key sama hanya memotong sekali")
    void tapGandaIdempotent() {
        TapResponse pertama = tapService.tap(SEKOLAH, petugas, request("tap-dup", 1, 0));
        TapResponse kedua = tapService.tap(SEKOLAH, petugas, request("tap-dup", 1, 0));

        assertThat(kedua.getTransaksiId()).isEqualTo(pertama.getTransaksiId());
        // Jalur replay membangun ulang respons dari lookup kartu — NIS harus ikut.
        assertThat(kedua.getNis()).isEqualTo("NIS-0007");
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(42_000L); // hanya sekali 8.000
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(19);

        Integer jumlahTrx = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transaksi WHERE idempotency_key = 'tap-dup'", Integer.class);
        assertThat(jumlahTrx).isEqualTo(1);
    }

    @Test
    @DisplayName("#277 tap menolak titik kasir milik sekolah lain tanpa membuat sesi atau transaksi")
    void tapMenolakTitikKasirLintasTenant() {
        long titikSekolahLain = 1001L;
        jdbc.update("INSERT INTO titik_kasir (id, sekolah_id, nama, is_active, created_at, updated_at) "
                + "VALUES (?, ?, 'Kasir sekolah lain', true, now(), now())", titikSekolahLain, 10L);

        TapRequest req = request("tap-cross-tenant", 1, 0);
        req.setTitikKasirId(titikSekolahLain);

        assertThatThrownBy(() -> tapService.tap(SEKOLAH, petugas, req))
                .isInstanceOf(com.asqi.scholia_kantin_be.component.exception.NotFoundEntity.class)
                .hasMessageContaining("Titik kasir tidak ditemukan");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sesi_kasir", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isZero();
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(20);
    }

    @Test
    @DisplayName("#277 buka sesi eksplisit menolak titik kasir lintas tenant")
    void bukaSesiMenolakTitikKasirLintasTenant() {
        long titikSekolahLain = 1002L;
        jdbc.update("INSERT INTO titik_kasir (id, sekolah_id, nama, is_active, created_at, updated_at) "
                + "VALUES (?, ?, 'Kasir sekolah lain', true, now(), now())", titikSekolahLain, 10L);

        assertThatThrownBy(() -> sesiKasirService.bukaSesi(SEKOLAH, titikSekolahLain, null))
                .isInstanceOf(com.asqi.scholia_kantin_be.component.exception.NotFoundEntity.class)
                .hasMessageContaining("Titik kasir tidak ditemukan");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sesi_kasir", Integer.class)).isZero();
    }

    @Test
    @DisplayName("saldo kurang — transaksi TIDAK dibuat, saldo & stok tidak berubah")
    void saldoKurangTidakMengubahApaPun() {
        // total 10×8000 = 80.000 > saldo 50.000
        assertThatThrownBy(() -> tapService.tap(SEKOLAH, petugas, request("tap-kurang", 10, 0)))
                .hasMessageContaining("Saldo kurang");

        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(20);
        Integer trx = jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class);
        assertThat(trx).isZero();
    }

    @Test
    @DisplayName("stok tidak cukup — transaksi TIDAK dibuat")
    void stokKurangTidakMengubahApaPun() {
        assertThatThrownBy(() -> tapService.tap(SEKOLAH, petugas, request("tap-stok", 100, 0)))
                .hasMessageContaining("Stok");

        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        Integer trx = jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class);
        assertThat(trx).isZero();
    }

    // ────────────────────────────────────────────────────────────────
    // KONFIRMASI MANUAL (#111, PRD §6.1/§9.1)
    // ────────────────────────────────────────────────────────────────

    private void aktifkanKonfirmasiManual() {
        PengaturanKantinRequest req = new PengaturanKantinRequest();
        req.setKonfirmasiManual(true);
        pengaturan.ubah(SEKOLAH, req, 900L);
    }

    @Test
    @DisplayName("#111: konfirmasi manual aktif → tap TIDAK langsung memotong saldo/stok")
    void konfirmasiManualTidakLangsungPotong() {
        aktifkanKonfirmasiManual();

        TapResponse resp = tapService.tap(SEKOLAH, petugas, request("tap-konf", 2, 1));

        assertThat(resp.isMenungguKonfirmasi()).isTrue();
        assertThat(resp.getTransaksiId()).isNull();
        assertThat(resp.getPendingId()).isNotNull();
        assertThat(resp.getTotal()).isEqualTo(21_000L);

        // Belum ada perubahan apa pun di ledger.
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM transaksi_tertunda WHERE status = 'MENUNGGU'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("#111: konfirmasi tap pending → barulah saldo/stok terpotong")
    void konfirmasiMemotongSaldoStok() {
        aktifkanKonfirmasiManual();
        TapResponse pending = tapService.tap(SEKOLAH, petugas, request("tap-konf2", 1, 0));

        TapResponse resp = tapService.konfirmasi(SEKOLAH, pending.getPendingId(), petugas);

        assertThat(resp.isMenungguKonfirmasi()).isFalse();
        assertThat(resp.getTransaksiId()).isNotNull();
        assertThat(resp.getSaldoSisa()).isEqualTo(42_000L);
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(42_000L);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(19);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM transaksi_tertunda WHERE id = ?",
                String.class, pending.getPendingId())).isEqualTo("DIKONFIRMASI");
    }

    @Test
    @DisplayName("ADR-0013: pending membawa flag jual melebihi catatan → konfirmasi menghasilkan stok minus")
    void pendingMembawaFlagStokMinus() {
        aktifkanKonfirmasiManual();
        // Sisakan 1 unit, lalu minta 2 unit dengan flag.
        tx.executeWithoutResult(s -> ledgerStok.keluarPenjualan(SEKOLAH, MENU_NASI, 19, null));

        TapRequest r = request("tap-minus-pending", 2, 0);
        r.setIzinkanStokMinus(true);
        r.setAlasanStokMinus("barang ada di gudang");

        TapResponse pending = tapService.tap(SEKOLAH, petugas, r);
        assertThat(pending.isMenungguKonfirmasi()).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT izinkan_stok_minus FROM transaksi_tertunda WHERE id = ?",
                Boolean.class, pending.getPendingId())).isTrue();
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(1); // belum dipotong

        TapResponse resp = tapService.konfirmasi(SEKOLAH, pending.getPendingId(), petugas);

        assertThat(resp.getTransaksiId()).isNotNull();
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(-1);
        assertThat(jdbc.queryForObject(
                "SELECT jenis FROM riwayat_stok WHERE transaksi_id = ? ORDER BY waktu DESC LIMIT 1",
                String.class, resp.getTransaksiId())).isEqualTo("PENJUALAN_MINUS");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM catatan_audit WHERE aksi = 'PENJUALAN_STOK_MINUS'",
                Integer.class)).isEqualTo(1);
        // ADR-0013 poin 5: audit mencatat petugas, bukan "sistem".
        assertThat(jdbc.queryForObject(
                "SELECT aktor_id FROM catatan_audit WHERE aksi = 'PENJUALAN_STOK_MINUS'",
                Long.class)).isEqualTo(petugas.aktorIdWajib());
    }

    @Test
    @DisplayName("#111: konfirmasi ganda idempoten — hanya sekali potong")
    void konfirmasiGandaIdempoten() {
        aktifkanKonfirmasiManual();
        TapResponse pending = tapService.tap(SEKOLAH, petugas, request("tap-konf3", 1, 0));

        TapResponse a = tapService.konfirmasi(SEKOLAH, pending.getPendingId(), petugas);
        TapResponse b = tapService.konfirmasi(SEKOLAH, pending.getPendingId(), petugas);

        // Jalur "menunggu konfirmasi" dan konfirmasi sama-sama mengisi NIS.
        assertThat(pending.getNis()).isEqualTo("NIS-0007");
        assertThat(a.getNis()).isEqualTo("NIS-0007");
        assertThat(b.getNis()).isEqualTo("NIS-0007");
        assertThat(b.getTransaksiId()).isEqualTo(a.getTransaksiId());
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(42_000L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("#111: tap ulang dengan key sama saat pending → tidak buat pending kedua")
    void tapUlangSaatPendingIdempoten() {
        aktifkanKonfirmasiManual();
        TapResponse a = tapService.tap(SEKOLAH, petugas, request("tap-konf4", 1, 0));
        TapResponse b = tapService.tap(SEKOLAH, petugas, request("tap-konf4", 1, 0));

        assertThat(b.getPendingId()).isEqualTo(a.getPendingId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM transaksi_tertunda", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("#111: batalkan tap pending → tidak jadi transaksi, saldo utuh")
    void batalPendingTidakJadiTransaksi() {
        aktifkanKonfirmasiManual();
        TapResponse pending = tapService.tap(SEKOLAH, petugas, request("tap-konf5", 1, 0));

        tapService.batal(SEKOLAH, pending.getPendingId(), petugas);

        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM transaksi_tertunda WHERE id = ?",
                String.class, pending.getPendingId())).isEqualTo("DIBATALKAN");
    }

    @Test
    @DisplayName("#111: default nonaktif → tap langsung tercatat (perilaku lama)")
    void defaultNonaktifLangsungTercatat() {
        TapResponse resp = tapService.tap(SEKOLAH, petugas, request("tap-default", 1, 0));

        assertThat(resp.isMenungguKonfirmasi()).isFalse();
        assertThat(resp.getTransaksiId()).isNotNull();
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(42_000L);
    }

    // ────────────────────────────────────────────────────────────────
    // BAYAR TUNAI (C.2a — Kartu Tamu / pembeli tanpa kartu)
    // ────────────────────────────────────────────────────────────────

    /** Tap tunai: tanpa kartu, uang diterima kasir dicatat. */
    private TapRequest requestTunai(String key, long uangDiterima, int qtyNasi) {
        TapRequest r = request(key, qtyNasi, 0);
        r.setRfidUid(null);
        r.setMetodeBayar(MetodeBayar.TUNAI);
        r.setUangDiterima(uangDiterima);
        r.setNamaPembeli("Tamu");
        return r;
    }

    @Test
    @DisplayName("C.2a: tunai tanpa kartu — tercatat, saldo TIDAK dipotong, kembalian dihitung")
    void tapTunaiTanpaKartu() {
        TapResponse resp = tapService.tap(SEKOLAH, petugas, requestTunai("tunai-1", 20_000, 2));

        assertThat(resp.getTotal()).isEqualTo(16_000L);
        assertThat(resp.getMetodeBayar()).isEqualTo(MetodeBayar.TUNAI);
        assertThat(resp.getUangDiterima()).isEqualTo(20_000L);
        assertThat(resp.getKembalian()).isEqualTo(4_000L);
        assertThat(resp.getSaldoSisa()).isNull();
        assertThat(resp.getNama()).isNull();
        assertThat(resp.getNis()).isNull();

        // Saldo siswa tidak tersentuh (tidak ada mutasi DEBIT baru)...
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM mutasi_saldo WHERE jenis = 'PENJUALAN'", Integer.class)).isZero();
        // ...tetapi stok tetap berkurang karena barangnya memang keluar.
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(18);

        var baris = jdbc.queryForMap(
                "SELECT metode_bayar, siswa_id, uang_diterima, nama_pembeli FROM transaksi WHERE id = ?",
                resp.getTransaksiId());
        assertThat(baris.get("metode_bayar")).isEqualTo("TUNAI");
        assertThat(baris.get("siswa_id")).isNull();
        assertThat(((Number) baris.get("uang_diterima")).longValue()).isEqualTo(20_000L);
        // Nama yang diketik kasir tersimpan (V38) & dikembalikan untuk struk.
        assertThat(baris.get("nama_pembeli")).isEqualTo("Tamu");
        assertThat(resp.getNamaPembeli()).isEqualTo("Tamu");
    }

    @Test
    @DisplayName("C.2a: tunai dengan kartu terbaca — saldo tetap utuh, siswa tetap tercatat")
    void tapTunaiDenganKartuTidakPotongSaldo() {
        TapRequest r = request("tunai-kartu", 1, 0);
        r.setMetodeBayar(MetodeBayar.TUNAI);
        r.setUangDiterima(8_000L);

        TapResponse resp = tapService.tap(SEKOLAH, petugas, r);

        assertThat(resp.getKembalian()).isZero();
        assertThat(resp.getSaldoSisa()).isNull();
        assertThat(resp.getNama()).isEqualTo("Budi");
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
        assertThat(jdbc.queryForObject("SELECT siswa_id FROM transaksi WHERE id = ?",
                Long.class, resp.getTransaksiId())).isEqualTo(SISWA);
    }

    @Test
    @DisplayName("C.2a: uang tunai kurang dari total — ditolak tanpa mengubah apa pun")
    void tapTunaiUangKurangDitolak() {
        assertThatThrownBy(() -> tapService.tap(SEKOLAH, petugas, requestTunai("tunai-kurang", 5_000, 1)))
                .isInstanceOf(com.asqi.scholia_kantin_be.component.exception.ConflictException.class)
                .hasMessageContaining("Uang tunai kurang");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isZero();
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(20);
        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(50_000L);
    }

    @Test
    @DisplayName("C.2a: uang diterima belum diisi — pesannya 'wajib diisi', bukan 'kurang'")
    void tapTunaiUangBelumDiisiDitolak() {
        TapRequest r = requestTunai("tunai-kosong", 0, 1);
        r.setUangDiterima(null);

        assertThatThrownBy(() -> tapService.tap(SEKOLAH, petugas, r))
                .isInstanceOf(com.asqi.scholia_kantin_be.component.exception.ConflictException.class)
                .hasMessageContaining("Uang diterima wajib diisi");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isZero();
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(20);
    }

    @Test
    @DisplayName("C.2a: tunai idempoten — key sama tidak membuat transaksi kedua")
    void tapTunaiIdempoten() {
        TapResponse a = tapService.tap(SEKOLAH, petugas, requestTunai("tunai-dup", 20_000, 1));
        TapResponse b = tapService.tap(SEKOLAH, petugas, requestTunai("tunai-dup", 20_000, 1));

        assertThat(b.getTransaksiId()).isEqualTo(a.getTransaksiId());
        assertThat(b.getKembalian()).isEqualTo(12_000L);
        assertThat(b.getNamaPembeli()).isEqualTo("Tamu"); // replay tetap membawa nama tersimpan
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi", Integer.class)).isEqualTo(1);
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(19);
    }

    @Test
    @DisplayName("C.2a: konfirmasi manual aktif — tunai tetap langsung tercatat, bukan pending")
    void tunaiTidakLewatPending() {
        aktifkanKonfirmasiManual();

        TapResponse resp = tapService.tap(SEKOLAH, petugas, requestTunai("tunai-konf", 10_000, 1));

        assertThat(resp.isMenungguKonfirmasi()).isFalse();
        assertThat(resp.getTransaksiId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaksi_tertunda", Integer.class)).isZero();
        assertThat(ledgerStok.stok(SEKOLAH, MENU_NASI)).isEqualTo(19);
    }

    /** Fake port: kartu siswa "Budi" & katalog dua menu. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FakePortConfig {

        @Bean
        @Primary
        KartuLookupPort kartuLookupFake() {
            return (sekolahId, rfidUid) -> {
                if (UID.equals(rfidUid) && sekolahId == SEKOLAH) {
                    return InfoKartu.builder()
                            .dikenal(true).diblokir(false)
                            .subjekTipe(SubjekTipe.SISWA).siswaId(SISWA)
                            .nama("Budi").kelas("5A").nis("NIS-0007")
                            .limitHarian(1_000_000L)
                            .build();
                }
                return InfoKartu.tidakDikenal();
            };
        }

        @Bean
        @Primary
        MenuLookupPort menuLookupFake() {
            Map<Long, InfoMenu> peta = Map.of(
                    MENU_NASI, InfoMenu.builder().menuId(MENU_NASI).nama("Nasi Uduk")
                            .hargaJual(8_000L).kategoriId(100L).aktif(true).build(),
                    MENU_ES, InfoMenu.builder().menuId(MENU_ES).nama("Es Jeruk")
                            .hargaJual(5_000L).kategoriId(200L).aktif(true).build());
            return (sekolahId, menuId) -> peta.get(menuId);
        }
    }
}
