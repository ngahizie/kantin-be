package com.asqi.scholia_kantin_be.component.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Metrik kualitas payload lookup kartu (issue #537, lanjutan #534).
 *
 * <p><b>Masalah yang diukur:</b> kantin-be membaca {@code nis} dari respons
 * {@code GET /api/siswa/cek-kartu/{rfidUid}} milik admin-be, tetapi kontrak itu
 * belum memastikan field tersebut dikirim. Bila admin-be tidak mengirimnya,
 * struk kasir menampilkan {@code NIS: -} tanpa satu pun tanda bahwa ada yang
 * salah — mode lokal/demo tetap benar, jadi masalahnya hanya muncul di
 * deployment integrasi.
 *
 * <p>Counter ini membuat kondisi itu <b>terlihat</b>: nilainya naik setiap kali
 * respons lookup dikenali tetapi tidak memuat NIS. Tanpa label bebas, jadi
 * kardinalitasnya konstan dan tidak memuat PII (tidak ada UID/NIS di label).
 */
@Component
public class MetrikKartuLookup {

    /** Prometheus: {@code kantin_integrasi_kartu_lookup_tanpa_nis_total}. */
    public static final String NAMA_TANPA_NIS = "kantin.integrasi.kartu.lookup.tanpa.nis";

    private final Counter tanpaNis;

    public MetrikKartuLookup(MeterRegistry registry) {
        this.tanpaNis = Counter.builder(NAMA_TANPA_NIS)
                .description("Lookup kartu dikenali tetapi respons admin-be tidak memuat NIS (#537)")
                .register(registry);
    }

    /** Satu lookup dikenali tanpa field {@code nis} pada payload. */
    public void tanpaNis() {
        tanpaNis.increment();
    }
}
