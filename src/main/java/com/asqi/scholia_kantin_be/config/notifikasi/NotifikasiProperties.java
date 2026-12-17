package com.asqi.scholia_kantin_be.config.notifikasi;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Konfigurasi pengiriman notifikasi ke orang tua (PRD §8.4, INTEGRATIONS §6).
 *
 * <p><b>Kenapa bisa dikonfigurasi?</b> Kontrak push notification mobile-be
 * belum final (OPEN-QUESTIONS Q5). Base URL &amp; timeout panggilan HTTP ke
 * mobile-be diatur di adapter REST ({@code kantin.integrasi.notifikasi.*}),
 * bukan di sini — field lama {@code base-url}/{@code timeout-ms} di kelas ini
 * tidak pernah dibaca dan sudah dihapus (audit INFO-I01).
 *
 * <p>Nilai default aman &amp; fail-safe: bila dinonaktifkan, pengiriman cukup
 * <b>dilewati</b> (dicatat {@code DILEWATI}) — bukan diproses keliru.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "kantin.notifikasi")
public class NotifikasiProperties {

    /**
     * Aktifkan pengiriman notifikasi. Bila {@code false}, semua pengiriman
     * dilewati ({@code DILEWATI}) tanpa memanggil port — berguna untuk
     * dev/test.
     */
    private boolean enabled = true;
}
