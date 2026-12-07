package com.asqi.scholia_kantin_be.repository.stok;

import com.asqi.scholia_kantin_be.enums.JenisMutasiStok;
import com.asqi.scholia_kantin_be.model.RiwayatStok;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Pembangun predikat filter ledger stok ({@code riwayat_stok}) yang dipakai
 * bersama oleh endpoint riwayat dan ekspor mutasi stok.
 *
 * <p><b>Kenapa Specification, bukan JPQL {@code :x IS NULL OR ...}:</b> pola
 * JPQL tersebut membuat Hibernate mengirim parameter {@code null} tanpa tipe
 * eksplisit sehingga PostgreSQL menolak
 * {@code could not determine data type of parameter} — penyebab bug #198
 * ({@code GET /api/stok/riwayat} selalu 500). Predikat hanya ditambahkan bila
 * filternya benar-benar terisi.
 *
 * <p>Diekstrak dari {@code StokOperasiService} saat ekspor {@code MUTASI_STOK}
 * (#498) membutuhkan filter yang sama; satu definisi mencegah aturan tenant /
 * rentang menyimpang antar pemanggil.
 */
public final class RiwayatStokSpesifikasi {

    private RiwayatStokSpesifikasi() {
    }

    /**
     * Filter ledger stok tenant-scoped dengan seluruh parameter opsional.
     *
     * @param sekolahId tenant pemanggil (wajib; selalu menjadi syarat pertama)
     * @param menuId    batasi ke satu menu bila tidak {@code null}
     * @param jenis     batasi ke satu jenis mutasi bila tidak {@code null}
     * @param dari      batas bawah {@code waktu} (inklusif) bila tidak {@code null}
     * @param sampai    batas atas {@code waktu} (eksklusif) bila tidak {@code null}
     * @return specification siap dipakai {@code findAll(spec, pageable)}
     */
    public static Specification<RiwayatStok> filter(Long sekolahId, Long menuId,
                                                    JenisMutasiStok jenis,
                                                    OffsetDateTime dari,
                                                    OffsetDateTime sampai) {
        return (root, query, cb) -> {
            List<Predicate> syarat = new ArrayList<>();
            syarat.add(cb.equal(root.get("sekolahId"), sekolahId));   // tenant-scoped
            if (menuId != null) {
                syarat.add(cb.equal(root.get("menuId"), menuId));
            }
            if (jenis != null) {
                syarat.add(cb.equal(root.get("jenis"), jenis));
            }
            if (dari != null) {
                syarat.add(cb.greaterThanOrEqualTo(root.get("waktu"), dari));
            }
            if (sampai != null) {
                syarat.add(cb.lessThan(root.get("waktu"), sampai));
            }
            return cb.and(syarat.toArray(new Predicate[0]));
        };
    }
}
