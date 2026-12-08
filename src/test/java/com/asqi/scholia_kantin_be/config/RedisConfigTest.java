package com.asqi.scholia_kantin_be.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Penjaga konfigurasi template cache Redis (issue #507, OWASP A08:2025).
 *
 * <p>Yang dikunci:
 * <ol>
 *   <li>Serializer nilai <b>JSON</b>, bukan JDK serialization — supaya bean ini
 *       tetap menahan auto-config Spring Boot yang memakai JDK serialization.</li>
 *   <li>Tidak ada penanda tipe ({@code @class}) di nilai tersimpan — artinya
 *       {@code enableDefaultTyping(...)} tidak dipakai dan deserialisasi tidak
 *       bisa menginstansiasi kelas arbitrer.</li>
 * </ol>
 *
 * <p>Bila kelak seseorang memanggil {@code enableDefaultTyping(...)} atau
 * mengganti serializer menjadi JDK, uji ini gagal.
 */
@DisplayName("#507 — template cache Redis: JSON tanpa type-info")
class RedisConfigTest {

    private RedisTemplate<String, Object> template() {
        return new RedisConfig().redisTemplate(mock(RedisConnectionFactory.class));
    }

    @SuppressWarnings("unchecked")
    private RedisSerializer<Object> valueSerializer() {
        return (RedisSerializer<Object>) template().getValueSerializer();
    }

    @Test
    @DisplayName("serializer nilai adalah JSON (bukan JDK serialization)")
    void memakaiJson() {
        assertThat(valueSerializer())
                .as("bean redisTemplate harus JSON, bukan JDK serialization")
                .isInstanceOf(GenericJacksonJsonRedisSerializer.class);
    }

    @Test
    @DisplayName("hasil serialisasi tanpa penanda tipe (@class) dan tetap bisa dibaca balik")
    void tanpaTypeInfo() {
        RedisSerializer<Object> serializer = valueSerializer();
        Map<String, Object> nilai = new LinkedHashMap<>();
        nilai.put("sekolahId", 10);
        nilai.put("nama", "Kantin");

        byte[] bytes = serializer.serialize(nilai);

        assertThat(bytes).as("serialize tidak boleh null").isNotNull();
        String json = new String(bytes, StandardCharsets.UTF_8);
        assertThat(json)
                .as("nilai cache tidak boleh membawa metadata tipe")
                .startsWith("{")
                .doesNotContain("@class")
                .doesNotContain("@type");
        assertThat(json).contains("sekolahId");

        Object kembali = serializer.deserialize(json.getBytes(StandardCharsets.UTF_8));
        assertThat(kembali).as("deserialisasi menghasilkan map biasa").isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) kembali).get("sekolahId")).isEqualTo(10);
    }

    @Test
    @DisplayName("key & hash key memakai StringRedisSerializer")
    void keyMemakaiString() {
        RedisTemplate<String, Object> template = template();
        assertThat(template.getKeySerializer()).isInstanceOf(StringRedisSerializer.class);
        assertThat(template.getHashKeySerializer()).isInstanceOf(StringRedisSerializer.class);
        assertThat(template.getHashValueSerializer())
                .isInstanceOf(GenericJacksonJsonRedisSerializer.class);
    }
}
