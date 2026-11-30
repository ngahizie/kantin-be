package com.asqi.scholia_kantin_be.component.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Metrik auto-logout idle (tindak lanjut review PR #463).
 *
 * <p>Dua kejadian yang sebelumnya hanya terlihat di log:
 * <ul>
 *   <li><b>ditolak</b> — request dihentikan 401 karena idle melewati batas. Lonjakan
 *       mendadak berarti sesi kasir banyak mati (batas terlalu pendek atau jam
 *       server bergeser).</li>
 *   <li><b>fail_open</b> — Redis tidak bisa dihubungi sehingga pengecekan idle
 *       dilewati. Selama kondisi ini berlangsung, auto-logout <b>tidak</b>
 *       ditegakkan; alert di sini adalah satu-satunya cara mengetahuinya.</li>
 * </ul>
 *
 * <p>Tanpa label bebas: nama metrik tetap dan kardinalitasnya konstan.
 */
@Component
public class MetrikSesiIdle {

    /** Prometheus: {@code kantin_auth_idle_ditolak_total}. */
    public static final String NAMA_DITOLAK = "kantin.auth.idle.ditolak";

    /** Prometheus: {@code kantin_auth_idle_fail_open_total}. */
    public static final String NAMA_FAIL_OPEN = "kantin.auth.idle.fail.open";

    private final Counter ditolak;
    private final Counter failOpen;

    public MetrikSesiIdle(MeterRegistry registry) {
        this.ditolak = Counter.builder(NAMA_DITOLAK)
                .description("Request ditolak 401 karena sesi idle melewati batas")
                .register(registry);
        this.failOpen = Counter.builder(NAMA_FAIL_OPEN)
                .description("Pengecekan sesi idle dilewati karena Redis gagal (fail-open)")
                .register(registry);
    }

    /** Satu request dihentikan karena idle. */
    public void ditolak() {
        ditolak.increment();
    }

    /** Satu pengecekan idle dilewati karena Redis gagal. */
    public void failOpen() {
        failOpen.increment();
    }
}
