package com.asqi.scholia_kantin_be.dev;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Memastikan Spring dapat membuat bean {@link DevLoginLockout}.
 *
 * <p>Kelas ini punya dua konstruktor: satu untuk produksi dan satu lagi untuk uji
 * yang menyuntik {@code Clock}. Tanpa penanda konstruktor mana yang dipakai,
 * konteks gagal dengan {@code No default constructor found} dan seluruh
 * integration test ikut merah. Uji ini menangkap kesalahan itu tanpa Docker.
 */
@DisplayName("Wiring DevLoginLockout")
class DevLoginLockoutWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withUserConfiguration(DevLoginLockout.class);

    @Test
    @DisplayName("konteks dapat membuat bean DevLoginLockout")
    void beanDapatDibuat() {
        runner.run(context -> assertThat(context).hasSingleBean(DevLoginLockout.class));
    }
}
