package com.asqi.scholia_kantin_be.config.integrasi;

import com.asqi.scholia_kantin_be.config.integrasi.IntegrasiRestProperties.Endpoint;
import com.asqi.scholia_kantin_be.helper.ProfilDev;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Penjaga kesiapan integrasi produksi (issue <b>#164</b>).
 *
 * <p>Menegakkan acceptance criteria #164 — <i>"tidak ada {@code *Fallback} yang
 * aktif di profil staging/produksi"</i> — tanpa menunggu kredensial tim SKOOLIA.
 * Saat {@code kantin.integrasi.wajib-aktif=true}, aplikasi <b>menolak start</b>
 * bila salah satu dari berikut belum siap:
 * <ol>
 *   <li>salah satu dari <b>7 adapter REST</b> belum aktif
 *       ({@code kantin.integrasi.<nama>.enabled=false}) — artinya {@code *Fallback}
 *       masih dipakai; atau</li>
 *   <li>adapter aktif tetapi {@code base-url} kosong (panggilan akan gagal); atau</li>
 *   <li>adapter aktif dengan {@code base-url} {@code http://} ke host non-loopback
 *       — token Bearer/HMAC dan data siswa akan lewat plaintext (wajib
 *       {@code https://}, issue #561); atau</li>
 *   <li>public key <b>RS256</b> admin-be / mobile-be belum terpasang
 *       ({@code jwt.admin-public-key} / {@code jwt.mobile-public-key}) — token
 *       produksi tidak dapat diverifikasi (PRD §11.10); atau</li>
 *   <li>shim login dev aktif ({@code kantin.dev-login.enabled=true}) — shim itu
 *       menerbitkan token RS256 sendiri dan melewati integrasi identitas
 *       admin-be total (issue #560).</li>
 * </ol>
 *
 * <p><b>Default {@code wajib-aktif=false}</b> agar dev/demo/test (yang memang
 * memakai {@code *Fallback} karena kontrak belum final) tetap berjalan. Bila
 * {@code false}, penjaga ini hanya mencatat INFO dan tidak menghalangi start.
 *
 * <p>Pola mengikuti {@code PemeriksaTopologiDatabase} (ADR-0010/Q11): kegagalan
 * bersifat <b>fail-closed</b> — lebih baik gagal start daripada diam-diam
 * memakai fallback di produksi.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PemeriksaIntegrasiProduksi {

    private final IntegrasiRestProperties properties;
    private final Environment environment;

    @EventListener(ApplicationReadyEvent.class)
    public void periksa() {
        // #562: penjaga ini hanya berlaku di luar profil dev. Di local/test/demo/
        // loadtest *Fallback memang disengaja (tanpa kredensial tim SKOOLIA), jadi
        // pemeriksaan dilewati apa pun nilai wajib-aktif — kalau tidak, setiap
        // mesin dev dan setiap IT (profil default `local`) gagal start.
        boolean dev = ProfilDev.apakah(environment.getActiveProfiles(),
                ProfilDev.daftar(environment.getProperty(ProfilDev.PROPERTI, ProfilDev.DEFAULT)));
        if (dev) {
            log.info("Penjaga integrasi produksi dilewati di profil dev {} (wajib-aktif={}). "
                            + "Aktifkan di staging/produksi agar tidak ada *Fallback yang dipakai (issue #164, #562).",
                    java.util.Arrays.toString(environment.getActiveProfiles()), properties.isWajibAktif());
            return;
        }
        if (!properties.isWajibAktif()) {
            // Default kini true. Mematikannya di luar profil dev berarti produksi
            // berjalan diam-diam dengan *Fallback (Buku Kas dilewati, Aktivasi
            // fail-open) tanpa error — persis yang ingin dicegah #562.
            throw new IllegalStateException(
                    "kantin.integrasi.wajib-aktif=false hanya boleh di profil dev ("
                            + ProfilDev.DEFAULT + "); profil aktif: "
                            + java.util.Arrays.toString(environment.getActiveProfiles())
                            + ". Di staging/produksi biarkan true agar start gagal bila masih ada "
                            + "*Fallback (issue #164, #562).");
        }

        List<String> masalah = new ArrayList<>();

        for (Adapter adapter : adapter()) {
            if (!adapter.endpoint().isEnabled()) {
                masalah.add("adapter '" + adapter.nama() + "' belum aktif "
                        + "(kantin.integrasi." + adapter.kunci() + ".enabled=false)");
            } else if (kosong(adapter.endpoint().getBaseUrl())) {
                masalah.add("adapter '" + adapter.nama() + "' aktif tetapi base-url kosong "
                        + "(kantin.integrasi." + adapter.kunci() + ".base-url)");
            } else if (httpNonLoopback(adapter.endpoint().getBaseUrl())) {
                // #561: token Bearer/HMAC dan data siswa tidak boleh lewat plaintext.
                // Loopback tetap diizinkan untuk dev/uji; host lain wajib https.
                masalah.add("adapter '" + adapter.nama() + "' memakai base-url http:// non-loopback "
                        + "(wajib https): " + adapter.endpoint().getBaseUrl());
            }
        }

        // Nama properti WAJIB kebab (jwt.admin-public-key): itulah nama yang mengikat ke
        // JwtProperties.adminPublicKey. Bentuk dotted (jwt.admin.public-key) dianggap
        // nested dan TIDAK pernah terisi -> penjaga ini akan salah lapor (bug #204).
        if (kosong(environment.getProperty("jwt.admin-public-key"))) {
            masalah.add("public key RS256 admin-be kosong (jwt.admin-public-key / JWT_ADMIN_PUBLIC_KEY)");
        }
        if (kosong(environment.getProperty("jwt.mobile-public-key"))) {
            masalah.add("public key RS256 mobile-be kosong (jwt.mobile-public-key / JWT_MOBILE_PUBLIC_KEY)");
        }

        // Shim login dev (#560): hanya hidup di profil local, tetapi bila operator
        // mengaktifkannya bersama wajib-aktif (mis. profil campuran), token lokal
        // akan melewati admin-be sebagai satu-satunya penerbit JWT (ADR-0002).
        if (Boolean.TRUE.equals(environment.getProperty("kantin.dev-login.enabled", Boolean.class))) {
            masalah.add("shim login dev aktif (kantin.dev-login.enabled=true) — "
                    + "shim tidak boleh aktif saat kantin.integrasi.wajib-aktif=true");
        }

        if (!masalah.isEmpty()) {
            throw new IllegalStateException(
                    "Integrasi produksi BELUM lengkap (kantin.integrasi.wajib-aktif=true). "
                            + "kantin-be masih akan memakai *Fallback untuk: " + String.join("; ", masalah)
                            + ". Lengkapi kredensial/kontrak dari tim SKOOLIA (issue #164), "
                            + "atau matikan kantin.integrasi.wajib-aktif di profil non-produksi.");
        }

        log.info("Penjaga integrasi produksi: {} adapter REST aktif + public key RS256 (admin & mobile) "
                + "terpasang — tidak ada *Fallback yang dipakai (issue #164).", adapter().size());
    }

    private List<Adapter> adapter() {
        return List.of(
                new Adapter("Buku Kas", "bukukas", properties.getBukukas()),
                new Adapter("Notifikasi", "notifikasi", properties.getNotifikasi()),
                new Adapter("Lookup kartu", "kartu-lookup", properties.getKartuLookup()),
                new Adapter("Pencarian siswa", "cari-siswa", properties.getCariSiswa()),
                new Adapter("Status siswa", "status-siswa", properties.getStatusSiswa()),
                new Adapter("UID siswa", "uid-siswa", properties.getUidSiswa()),
                new Adapter("Aktivasi modul", "aktivasi", properties.getAktivasi()));
    }

    private static boolean kosong(String nilai) {
        return nilai == null || nilai.isBlank();
    }

    /**
     * {@code true} bila {@code baseUrl} memakai skema {@code http://} ke host
     * yang bukan loopback (issue #561).
     *
     * <p>Token Bearer/HMAC dan data siswa tidak boleh lewat plaintext di
     * jaringan bersama. Loopback ({@code localhost}, {@code 127.0.0.1},
     * {@code [::1]}) tetap diizinkan untuk dev/uji; {@code https://} selalu lolos.
     *
     * <p><b>Userinfo dibuang lebih dulu</b> (ambil bagian setelah {@code @}
     * terakhir pada authority): tanpa itu {@code http://localhost:8081@evil.com}
     * terbaca ber-host {@code localhost} padahal host sebenarnya {@code evil.com}
     * (review #568).
     */
    static boolean httpNonLoopback(String baseUrl) {
        if (kosong(baseUrl)) {
            return false;
        }
        String u = baseUrl.trim().toLowerCase(java.util.Locale.ROOT);
        if (!u.startsWith("http://")) {
            return false;
        }
        String sisa = u.substring("http://".length());
        int akhir = sisa.length();
        for (char pemisah : new char[] {'/', '?', '#'}) {
            int idx = sisa.indexOf(pemisah);
            if (idx >= 0 && idx < akhir) {
                akhir = idx;
            }
        }
        String authority = sisa.substring(0, akhir);
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        String host = authority;
        if (host.startsWith("[")) {
            int tutup = host.indexOf(']');
            host = tutup >= 0 ? host.substring(0, tutup + 1) : host;
        } else {
            int titikDua = host.indexOf(':');
            if (titikDua >= 0) {
                host = host.substring(0, titikDua);
            }
        }
        return !(host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]"));
    }

    /** Satu adapter integrasi: nama tampil, kunci properti, dan konfigurasi endpoint-nya. */
    private record Adapter(String nama, String kunci, Endpoint endpoint) {
    }
}
