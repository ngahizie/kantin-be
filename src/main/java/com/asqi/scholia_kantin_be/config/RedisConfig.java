package com.asqi.scholia_kantin_be.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Template cache internal Redis.
 *
 * <p><b>Kenapa bean ini dipertahankan meski tidak ada pemakai langsung</b>
 * (issue #507):
 * <ol>
 *   <li><b>Menahan auto-config Spring Boot.</b> Bila bean {@code redisTemplate}
 *       tidak dideklarasikan, Spring Boot membuat
 *       {@code RedisTemplate<Object,Object>} dengan <i>JDK serialization</i>.
 *       Jalur deserialisasi Java itulah yang menjadi sasaran <i>gadget chain</i>
 *       (OWASP A08:2025) bila kelak ada kode yang menaruh nilai dari luar ke
 *       cache. Bean ini menggantinya dengan JSON yang tidak dapat
 *       menginstansiasi kelas arbitrer.</li>
 *   <li><b>Serializer JSON tanpa type-info.</b> Pada Spring Data Redis 4,
 *       {@link GenericJacksonJsonRedisSerializer#builder()} default
 *       {@code defaultTyping = false}, sehingga nilai tersimpan <b>tanpa</b>
 *       properti {@code @class}. ⛔ Jangan memanggil
 *       {@code enableDefaultTyping(...)} — itu mengembalikan permukaan
 *       deserialisasi polimorfik yang justru ingin dihindari.</li>
 * </ol>
 *
 * <p><b>Aturan pakai:</b> HANYA untuk cache internal berisi nilai yang dibentuk
 * aplikasi. JANGAN menaruh nilai yang berasal dari input pengguna. Untuk
 * penanda sederhana (token, cap waktu, hitungan) pakai
 * {@code StringRedisTemplate} — itulah yang dipakai {@code RateLimiterRedis},
 * {@code TokenBlacklistRedis}, {@code IdleSesiRedis}, dan {@code DevLoginLockout}.
 *
 * <p>⚠️ DILARANG memakai Redis untuk meng-cache <b>status blokir kartu</b>
 * (PRD §11.11, AGENTS.md §10). Blokir wajib diperiksa di server setiap tap.
 *
 * <p>Dijaga {@code RedisConfigTest}: serializer wajib JSON dan hasil
 * serialisasinya tidak boleh memuat penanda tipe.
 */
@Configuration
public class RedisConfig {

    @Bean
    public RedisTemplate<String, Object> redisTemplate(
            RedisConnectionFactory connectionFactory) {

        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        // Tanpa enableDefaultTyping(...) — lihat javadoc kelas (issue #507).
        RedisSerializer<Object> serializer = GenericJacksonJsonRedisSerializer.builder().build();

        template.setKeySerializer(new StringRedisSerializer());
        template.setValueSerializer(serializer);
        template.setHashKeySerializer(new StringRedisSerializer());
        template.setHashValueSerializer(serializer);

        template.afterPropertiesSet();

        return template;
    }
}
