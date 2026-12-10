package com.asqi.scholia_kantin_be.service.saldo;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
import com.asqi.scholia_kantin_be.enums.ArahMutasi;
import com.asqi.scholia_kantin_be.enums.JenisMutasiSaldo;
import com.asqi.scholia_kantin_be.service.kasir.LedgerSaldoService;
import com.asqi.scholia_kantin_be.service.kasir.PerintahMutasiSaldo;
import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.FixtureInduk;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji integrasi penjaga kepemilikan siswa pada mutasi saldo (issue #519).
 *
 * <p>Siswa milik sekolah lain harus ditolak <b>404</b> oleh aplikasi, bukan
 * lolos sampai {@code INSERT} baris saldo lalu ditolak FK {@code fk_saldo_siswa}
 * sebagai 409 "data ganda" yang menyesatkan.
 *
 * <p>Penjaga dipasang di {@link LedgerSaldoService} (pintu tunggal perubahan
 * saldo), jadi jalur top-up tunai, koreksi, refund, dan pemanggilan ledger
 * langsung diuji semuanya.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
class TenantMutasiSaldoIT {

    private static final long SEKOLAH = 1L;
    private static final long SEKOLAH_LAIN = 2L;
    private static final long SISWA = 7L;
    /** Siswa di sekolah lain — id siswa bersifat global di skema v2. */
    private static final long SISWA_LAIN = 8L;
    private static final long AKTOR = 99L;

    @Autowired
    private SaldoTopUpService saldoTopUp;

    @Autowired
    private RefundSaldoService refundSaldo;

    @Autowired
    private LedgerSaldoService ledgerSaldo;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void siapkanData() {
        jdbc.execute("TRUNCATE TABLE mutasi_saldo, saldo, catatan_audit CASCADE");

        FixtureInduk.sekolah(jdbc, SEKOLAH, SEKOLAH_LAIN);
        FixtureInduk.pengguna(jdbc, SEKOLAH, AKTOR);
        FixtureInduk.pengguna(jdbc, SEKOLAH_LAIN, AKTOR);
        FixtureInduk.siswa(jdbc, SEKOLAH, SISWA);
        FixtureInduk.siswa(jdbc, SEKOLAH_LAIN, SISWA_LAIN);
    }

    @Test
    @DisplayName("#519: top-up tunai ke siswa sekolah lain ditolak 404, bukan 409 FK")
    void topUpTunaiLintasTenantDitolak() {
        assertThatThrownBy(() -> saldoTopUp.topUpTunai(SEKOLAH, SISWA_LAIN,
                10_000L, "QA", "TU-XT-1", AKTOR))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Siswa tidak ditemukan");

        pastikanTidakAdaJejak();
    }

    @Test
    @DisplayName("#519: koreksi saldo ke siswa sekolah lain ditolak 404")
    void koreksiLintasTenantDitolak() {
        assertThatThrownBy(() -> saldoTopUp.koreksi(SEKOLAH, SISWA_LAIN, ArahMutasi.KREDIT,
                1_000L, "uji lintas tenant", "KOR-XT-1", AKTOR))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Siswa tidak ditemukan");

        pastikanTidakAdaJejak();
    }

    @Test
    @DisplayName("#519: refund siswa sekolah lain ditolak 404")
    void refundLintasTenantDitolak() {
        assertThatThrownBy(() -> refundSaldo.refund(SEKOLAH, SISWA_LAIN,
                "REF-XT-1", "uji lintas tenant", AKTOR))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Siswa tidak ditemukan");

        pastikanTidakAdaJejak();
    }

    @Test
    @DisplayName("#519: penjaga ada di ledger — pemanggilan langsung lintas tenant ditolak 404")
    void ledgerLangsungLintasTenantDitolak() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> ledgerSaldo.kredit(
                        PerintahMutasiSaldo.builder()
                                .sekolahId(SEKOLAH)
                                .siswaId(SISWA_LAIN)
                                .jenis(JenisMutasiSaldo.TOPUP_TUNAI)
                                .nominal(1_000L)
                                .idempotencyKey("LEDGER-XT-1")
                                .build())))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Siswa tidak ditemukan");

        pastikanTidakAdaJejak();
    }

    @Test
    @DisplayName("#519: jalur sah (siswa sekolah sendiri) tetap berjalan")
    void jalurSahTetapJalan() {
        saldoTopUp.topUpTunai(SEKOLAH, SISWA, 10_000L, "QA", "TU-XT-2", AKTOR);

        assertThat(ledgerSaldo.saldo(SEKOLAH, SISWA)).isEqualTo(10_000L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM saldo WHERE sekolah_id = ? AND siswa_id = ?",
                Integer.class, SEKOLAH, SISWA)).isEqualTo(1);
    }

    /** Tidak boleh ada baris saldo maupun mutasi yang tercipta dari percobaan lintas tenant. */
    private void pastikanTidakAdaJejak() {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM saldo WHERE sekolah_id = ? AND siswa_id = ?",
                Integer.class, SEKOLAH, SISWA_LAIN)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM mutasi_saldo WHERE sekolah_id = ? AND siswa_id = ?",
                Integer.class, SEKOLAH, SISWA_LAIN)).isZero();
    }
}
