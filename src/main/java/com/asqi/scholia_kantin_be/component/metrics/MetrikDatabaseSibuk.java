package com.asqi.scholia_kantin_be.component.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.dao.CannotSerializeTransactionException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Metrik Prometheus untuk kondisi database sibuk (issue <b>#452</b>, lanjutan #435).
 *
 * <p>Sejak batas waktu DB dipasang (#435), query timeout, lock timeout, deadlock,
 * serialization failure, dan kolam koneksi penuh benar-benar bisa terjadi saat
 * kontensi. Semuanya dijawab 503, tetapi alert perlu membedakan <b>"lambat"</b>
 * dari <b>"gagal"</b> dan dari <b>"infrastruktur"</b> — satu angka 503 saja tidak
 * cukup untuk menentukan harus menaikkan batas waktu, memperbaiki query, atau
 * menambah koneksi.
 *
 * <p><b>Kardinalitas terbatas:</b> label {@code jenis} hanya boleh berisi
 * konstanta di {@link #JENIS_DIKENAL}; nilai lain jatuh ke {@link #JENIS_LAINNYA}.
 * Jangan pernah memasukkan SQL, nama tabel, atau ID ke label.
 */
@Component
public class MetrikDatabaseSibuk {

    /** Nama meter (Prometheus: {@code db_busy_total}). */
    public static final String NAMA = "db.busy";

    /** Statement melewati {@code statement_timeout} (SQLState 57014). */
    public static final String JENIS_QUERY_TIMEOUT = "query_timeout";

    /** Menunggu kunci melewati {@code lock_timeout} (SQLState 55P03). */
    public static final String JENIS_KUNCI = "lock";

    /** Deadlock terdeteksi PostgreSQL (SQLState 40P01). */
    public static final String JENIS_DEADLOCK = "deadlock";

    /** Serialization failure / perlu diulang (SQLState 40001). */
    public static final String JENIS_SERIALISASI = "serialisasi";

    /** Tidak mendapat koneksi dari kolam, atau DB tidak bisa dihubungi. */
    public static final String JENIS_KONEKSI = "koneksi";

    /** Kondisi transien lain yang tidak terklasifikasi. */
    public static final String JENIS_LAINNYA = "lainnya";

    private static final Set<String> JENIS_DIKENAL = Set.of(
            JENIS_QUERY_TIMEOUT, JENIS_KUNCI, JENIS_DEADLOCK,
            JENIS_SERIALISASI, JENIS_KONEKSI, JENIS_LAINNYA);

    /**
     * SQLState PostgreSQL yang berarti <b>"coba lagi nanti"</b>, bukan kesalahan
     * data (issue #484).
     *
     * <p>Spring hanya menerjemahkan sebagian SQLState menjadi
     * {@link QueryTimeoutException}; query yang dibatalkan karena
     * {@code SET LOCAL statement_timeout} (57014) kadang sampai ke handler
     * sebagai {@code UncategorizedSQLException} mentah. Tanpa daftar ini, kasus
     * itu jatuh ke fallback 500 generik — persis keluhan #484 (ekspor Excel
     * "Terjadi kesalahan pada server" untuk periode besar).
     */
    private static final Set<String> SQLSTATE_SIBUK = Set.of(
            "57014", // query_canceled — statement_timeout / lock_timeout habis
            "55P03", // lock_not_available
            "40P01", // deadlock_detected
            "40001", // serialization_failure
            "53300", // too_many_connections
            "08000", "08001", "08003", "08006"); // connection_exception family

    private final MeterRegistry registry;

    public MetrikDatabaseSibuk(MeterRegistry registry) {
        this.registry = registry;
        // Pra-registrasi deret berbatas agar metrik muncul sejak start (nilai 0),
        // sehingga query rate/increase dan alert selalu punya deret awal.
        for (String jenis : JENIS_DIKENAL) {
            counter(jenis);
        }
    }

    /** Catat satu request yang dijawab 503 karena database sibuk. */
    public void catat(String jenis) {
        String aman = JENIS_DIKENAL.contains(jenis) ? jenis : JENIS_LAINNYA;
        counter(aman).increment();
    }

    /**
     * Petakan exception ke jenis yang stabil untuk label metrik.
     *
     * <p>Urutan pemeriksaan penting: tipe paling spesifik lebih dulu, karena
     * {@code CannotAcquireLockException} juga turunan {@link ConcurrencyFailureException}.
     */
    public static String jenisUntuk(Throwable ex) {
        if (ex instanceof QueryTimeoutException) {
            return JENIS_QUERY_TIMEOUT;
        }
        if (ex instanceof DeadlockLoserDataAccessException) {
            return JENIS_DEADLOCK;
        }
        if (ex instanceof CannotSerializeTransactionException) {
            return JENIS_SERIALISASI;
        }
        if (ex instanceof CannotAcquireLockException) {
            return JENIS_KUNCI;
        }
        if (ex instanceof CannotGetJdbcConnectionException) {
            return JENIS_KONEKSI;
        }
        // #484: exception mentah dari driver (mis. UncategorizedSQLException yang
        // membungkus PSQLException 57014) tidak punya tipe Spring yang khas —
        // klasifikasikan lewat SQLState di rantai cause.
        String dariSqlState = jenisUntukSqlState(sqlState(ex));
        if (dariSqlState != null) {
            return dariSqlState;
        }
        if (ex instanceof ConcurrencyFailureException) {
            return JENIS_LAINNYA;
        }
        return JENIS_LAINNYA;
    }

    /**
     * Petakan SQLState PostgreSQL ke jenis metrik; {@code null} bila bukan
     * kondisi "coba lagi nanti".
     *
     * @param sqlState lima karakter SQLState (boleh {@code null})
     * @return salah satu konstanta {@code JENIS_*} atau {@code null}
     */
    public static String jenisUntukSqlState(String sqlState) {
        if (sqlState == null || sqlState.isBlank()) {
            return null;
        }
        return switch (sqlState) {
            case "57014" -> JENIS_QUERY_TIMEOUT;
            case "55P03" -> JENIS_KUNCI;
            case "40P01" -> JENIS_DEADLOCK;
            case "40001" -> JENIS_SERIALISASI;
            case "53300", "08000", "08001", "08003", "08006" -> JENIS_KONEKSI;
            default -> null;
        };
    }

    /**
     * Ambil SQLState pertama yang ditemukan pada rantai {@code cause}.
     *
     * <p>Driver PostgreSQL melempar {@code PSQLException} (turunan
     * {@link SQLException}); Spring sering membungkusnya beberapa lapis
     * ({@code UncategorizedSQLException} → {@code PSQLException}), jadi rantai
     * cause harus ditelusuri.
     *
     * @param ex exception awal (boleh {@code null})
     * @return SQLState atau {@code null} bila tidak ada
     */
    public static String sqlState(Throwable ex) {
        Set<Throwable> sudahDilihat = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = ex; t != null && sudahDilihat.add(t); t = t.getCause()) {
            if (t instanceof SQLException sql
                    && sql.getSQLState() != null && !sql.getSQLState().isBlank()) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    /**
     * Apakah kegagalan ini kondisi sementara yang aman diulang (timeout, kunci,
     * deadlock, serialisasi, koneksi)? Dipakai handler &amp; pipeline ekspor
     * untuk memutuskan 503 vs 500 (issue #484).
     *
     * @param ex exception yang akan dipetakan ke respons HTTP
     * @return {@code true} bila sebaiknya dijawab 503 + {@code Retry-After}
     */
    public static boolean apakahSibuk(Throwable ex) {
        if (ex == null) {
            return false;
        }
        if (ex instanceof QueryTimeoutException
                || ex instanceof ConcurrencyFailureException
                || ex instanceof CannotGetJdbcConnectionException) {
            return true;
        }
        return jenisUntukSqlState(sqlState(ex)) != null;
    }

    private Counter counter(String jenis) {
        return Counter.builder(NAMA)
                .description("Jumlah request yang dijawab 503 karena database sibuk — issue #452")
                .tag("jenis", jenis)
                .register(registry);
    }
}
