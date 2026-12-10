package com.asqi.scholia_kantin_be.service.stok;

import com.asqi.scholia_kantin_be.component.exception.NotFoundEntity;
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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uji integrasi penjaga kepemilikan menu pada mutasi stok (issue #524).
 *
 * <p><b>Masalah yang ditutup:</b> {@code LedgerStokService.kunciStok} memanggil
 * {@code pastikanBarisAda} sebelum memeriksa tenant. {@code pastikanBarisAda}
 * memakai {@code INSERT ... ON CONFLICT (menu_id) DO NOTHING}, dan
 * {@code fk_stok_menu} hanya memeriksa keberadaan {@code menu(id)} — tidak
 * memeriksa kesamaan sekolah. Akibatnya:
 *
 * <ul>
 *   <li>menu sekolah lain yang baris stoknya <b>belum ada</b> ⇒ INSERT berhasil
 *       dengan {@code sekolah_id} pemanggil: baris stok &amp; riwayat stok
 *       <b>lintas tenant</b> tercipta (dibuktikan probe sebelum perbaikan);</li>
 *   <li>{@code menuId} yang tidak ada ⇒ {@code PSQLException} FK, bukan 404.</li>
 * </ul>
 *
 * <p>Penjaga dipasang di {@link LedgerStokService} (pintu tunggal semua mutasi
 * stok: barang masuk, opname, penjualan, void, pembalik), sehingga pemanggil
 * baru otomatis ikut terlindungi.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
class TenantMutasiStokIT {

    private static final long SEKOLAH = 1L;
    private static final long SEKOLAH_LAIN = 2L;
    private static final long MENU = 10L;
    /** Menu milik sekolah lain — id menu bersifat global di skema v2. */
    private static final long MENU_LAIN = 20L;
    private static final long AKTOR = 99L;

    @Autowired
    private LedgerStokService ledgerStok;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void siapkanData() {
        jdbc.execute("TRUNCATE TABLE riwayat_stok, stok, menu, pengguna CASCADE");

        FixtureInduk.sekolah(jdbc, SEKOLAH, SEKOLAH_LAIN);
        FixtureInduk.pengguna(jdbc, SEKOLAH, AKTOR);
        FixtureInduk.menu(jdbc, SEKOLAH, MENU);
        FixtureInduk.menu(jdbc, SEKOLAH_LAIN, MENU_LAIN);
    }

    // ────────────────────────────────────────────────────────────
    // Penolakan lintas tenant
    // ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("#524: opname ke menu sekolah lain ditolak 404 (baris stok ada)")
    void opnameLintasTenantDitolak() {
        assertThatThrownBy(() -> opname(SEKOLAH, MENU_LAIN, 5, "OP-XT-1"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Menu tidak ditemukan");

        pastikanTidakAdaJejak();
    }

    @Test
    @DisplayName("#524: opname lintas tenant ditolak walau baris stok menu itu DIHAPUS")
    void opnameLintasTenantTanpaBarisStokDitolak() {
        // Kondisi yang dulu berbahaya: `pastikanBarisAda` akan membuat baris baru
        // dengan sekolah_id pemanggil karena ON CONFLICT tidak pernah kena.
        jdbc.update("DELETE FROM stok WHERE menu_id = ?", MENU_LAIN);

        assertThatThrownBy(() -> opname(SEKOLAH, MENU_LAIN, 5, "OP-XT-2"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Menu tidak ditemukan");

        pastikanTidakAdaJejak();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM stok WHERE menu_id = ?", Integer.class, MENU_LAIN))
                .as("baris stok tidak boleh 'dihidupkan' dengan tenant pemanggil")
                .isZero();
    }

    @Test
    @DisplayName("#524: menuId yang tidak ada → 404, bukan PSQLException FK")
    void menuTidakAdaDitolak404() {
        assertThatThrownBy(() -> opname(SEKOLAH, 999_999L, 5, "OP-XT-3"))
                .isInstanceOf(NotFoundEntity.class)
                .hasMessageContaining("Menu tidak ditemukan");
    }

    // ────────────────────────────────────────────────────────────
    // Jalur sah tidak boleh ikut rusak
    // ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("#524: jalur sah (menu sekolah sendiri) tetap berjalan")
    void jalurSahTetapJalan() {
        assertThatCode(() -> opname(SEKOLAH, MENU, 7, "OP-SAH-1"))
                .doesNotThrowAnyException();

        assertThat(jdbc.queryForObject(
                "SELECT stok FROM stok WHERE menu_id = ?", Integer.class, MENU)).isEqualTo(7);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM riwayat_stok WHERE sekolah_id = ? AND menu_id = ?",
                Integer.class, SEKOLAH, MENU)).isEqualTo(1);
    }

    /**
     * Penjaga memakai {@code existsByIdAndSekolahId} (tanpa filter
     * {@code deleted_at}) dengan sengaja: void/refund transaksi yang menunya
     * sudah dihapus lunak tetap harus bisa membalik stok, kalau tidak saldo stok
     * jadi tidak konsisten. Penolakan menu terhapus untuk mutasi <b>baru</b>
     * ditegakkan di lapisan API ({@code StokOperasiService.pastikanMenuMilikSekolah}).
     */
    @Test
    @DisplayName("#524: menu sendiri yang sudah dihapus lunak tetap bisa dimutasi di lapisan ledger")
    void menuTerhapusLunakMilikSendiriTetapBisaDibalik() {
        jdbc.update("UPDATE menu SET deleted_at = now() WHERE id = ?", MENU);

        assertThatCode(() -> opname(SEKOLAH, MENU, 3, "OP-VOID-1"))
                .as("pembalik/void transaksi lama tidak boleh diblokir penjaga tenant")
                .doesNotThrowAnyException();
    }

    // ────────────────────────────────────────────────────────────
    // Bantu
    // ────────────────────────────────────────────────────────────

    private void opname(long sekolahId, long menuId, int qtyFisik, String referensiId) {
        tx.executeWithoutResult(status -> ledgerStok.sesuaikanOpname(
                sekolahId, menuId, qtyFisik, "uji kepemilikan menu", referensiId, AKTOR));
    }

    /** Tidak boleh ada baris stok maupun riwayat stok milik sekolah pemanggil untuk menu sekolah lain. */
    private void pastikanTidakAdaJejak() {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM stok WHERE sekolah_id = ? AND menu_id = ?",
                Integer.class, SEKOLAH, MENU_LAIN)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM riwayat_stok WHERE sekolah_id = ? AND menu_id = ?",
                Integer.class, SEKOLAH, MENU_LAIN)).isZero();
    }
}
