package com.asqi.scholia_kantin_be.dev;

import com.asqi.scholia_kantin_be.support.EnabledIfDockerAvailable;
import com.asqi.scholia_kantin_be.support.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Skrip Lua lockout login dev terhadap <b>Redis nyata</b> (tindak lanjut review #468).
 *
 * <p>Unit test hanya memalsukan {@code redis.execute(...)}; aturan "kunci dipasang
 * pada kegagalan kelima", TTL 30 detik, dan penghapusan hitungan hanya bisa
 * dibuktikan dengan Redis sungguhan.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@EnabledIfDockerAvailable
@DisplayName("Shim login dev — lockout Redis nyata")
class DevLoginLockoutIT {
    private static final String IP = "10.9.8.7";

    @Autowired
    private StringRedisTemplate redis;

    private DevLoginLockout lockout;

    @BeforeEach
    void siapkan() {
        lockout = new DevLoginLockout(redis);
        hapusKunciUji();
    }

    @AfterEach
    void bersihkanKunciUji() {
        hapusKunciUji();
    }

    private void hapusKunciUji() {
        Set<String> kunci = redis.keys("devlogin:*");
        if (kunci != null && !kunci.isEmpty()) {
            redis.delete(kunci);
        }
    }

    @Test
    @DisplayName("empat kegagalan belum mengunci")
    void empatGagalBelumTerkunci() {
        for (int i = 0; i < 4; i++) {
            lockout.catatGagal(IP, "uji468");
        }

        assertThat(lockout.terkunci(IP, "uji468")).isFalse();
    }

    @Test
    @DisplayName("kegagalan kelima memasang kunci 30 detik dan menghapus hitungan")
    void limaGagalMengunci() {
        for (int i = 0; i < 5; i++) {
            lockout.catatGagal(IP, "uji468");
        }

        assertThat(lockout.terkunci(IP, "uji468")).isTrue();
        assertThat(redis.getExpire("devlogin:kunci:" + IP + ":" + hashUji()))
                .isBetween(1L, (long) DevLoginLockout.KUNCI_DETIK);
        assertThat(redis.keys("devlogin:gagal:*")).isEmpty();
    }

    @Test
    @DisplayName("variasi huruf dan spasi username memakai kunci yang sama")
    void usernameDinormalisasi() {
        lockout.catatGagal(IP, "Uji468");
        lockout.catatGagal(IP, " uji468 ");
        lockout.catatGagal(IP, "UJI468");
        lockout.catatGagal(IP, "uji468");
        lockout.catatGagal(IP, "uji468 ");

        assertThat(lockout.terkunci(IP, "uji468")).isTrue();
    }

    @Test
    @DisplayName("sisa detik mengikuti TTL kunci, bukan konstanta")
    void sisaDetikMengikutiTtl() {
        for (int i = 0; i < 5; i++) {
            lockout.catatGagal(IP, "uji468");
        }

        assertThat(lockout.sisaDetik(IP, "uji468"))
                .isBetween(1L, (long) DevLoginLockout.KUNCI_DETIK);
    }

    @Test
    @DisplayName("login berhasil membersihkan kunci dan hitungan")
    void bersihkanMenghapusSemua() {
        for (int i = 0; i < 5; i++) {
            lockout.catatGagal(IP, "uji468");
        }

        lockout.bersihkan(IP, "uji468");

        assertThat(lockout.terkunci(IP, "uji468")).isFalse();
        assertThat(redis.keys("devlogin:*")).isEmpty();
    }

    @Test
    @DisplayName("kunci Redis dicerminkan ke memori sehingga bertahan saat kunci Redis hilang")
    void kunciDicerminkanKeMemori() {
        for (int i = 0; i < DevLoginLockout.BATAS_GAGAL; i++) {
            lockout.catatGagal(IP, "uji479");
        }
        assertThat(lockout.terkunci(IP, "uji479")).isTrue();

        // Simulasi Redis kehilangan kunci (restart tanpa persist / eviction).
        hapusKunciUji();

        assertThat(lockout.terkunci(IP, "uji479"))
                .as("kunci cadangan memori harus tetap berlaku sampai masa kuncinya habis")
                .isTrue();
    }

    /** Hash SHA-256 dari username uji yang sudah dinormalisasi. */
    private static String hashUji() {
        try {
            byte[] dia = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("uji468".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(dia);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
