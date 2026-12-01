package com.asqi.scholia_kantin_be.dto.auth;

import com.asqi.scholia_kantin_be.enums.AktorKantin;
import com.asqi.scholia_kantin_be.enums.JenisLaporan;
import com.asqi.scholia_kantin_be.enums.SumberToken;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Konteks pemanggil — untuk FE mengetahui siapa yang login & haknya.
 *
 * <p>Berguna saat pengembangan: FE kasir memakai ini untuk memutuskan layar
 * mana yang boleh dibuka (lapisan kenyamanan). <b>Keamanan tetap di backend</b>
 * (PRD §11.5) — jangan andalkan ini sebagai pengaman.
 */
@Data
@Builder
public class KonteksResponse {

    private String userId;
    private String nama;
    private Long sekolahId;
    private AktorKantin peran;
    private SumberToken sumber;
    private Long siswaId;

    /** Apakah token sudah membawa konteks sekolah (false = modul tenant tertutup). */
    private boolean punyaSekolah;
    /** Batas idle auto-logout dalam detik, dibaca FE untuk timer peringatan. */
    private long idleTimeoutSeconds;

    /**
     * Jenis laporan yang boleh dibaca peran ini — dihitung backend dari
     * {@code AksesLaporan}, sumber yang sama dengan endpoint data &amp; ekspor
     * (issue #466).
     *
     * <p>FE <b>wajib</b> memakai daftar ini untuk menyembunyikan menu dan
     * menjaga route laporan; jangan menebak dari {@link #peran}. Kosong
     * (bukan {@code null}) bila peran tidak berhak atas laporan apa pun,
     * mis. {@code PETUGAS_KANTIN}. Ini lapisan kenyamanan — penegakan tetap
     * di backend (PRD §11.5).
     */
    private List<JenisLaporan> laporanDiizinkan;
}
