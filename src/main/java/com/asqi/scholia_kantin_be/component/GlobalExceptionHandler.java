package com.asqi.scholia_kantin_be.component;

import com.asqi.scholia_kantin_be.component.exception.*;
import com.asqi.scholia_kantin_be.component.metrics.MetrikDatabaseSibuk;
import com.asqi.scholia_kantin_be.component.logging.ErrorLogger;
import com.asqi.scholia_kantin_be.config.ValidasiContractConfig;
import com.asqi.scholia_kantin_be.payload.response.CommonResponse;
import com.asqi.scholia_kantin_be.payload.response.Response;
import com.asqi.scholia_kantin_be.payload.response.SimpleResponse;
import com.asqi.scholia_kantin_be.security.IdentitasKantin;
import com.asqi.scholia_kantin_be.security.TenantContext;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Penanganan exception terpusat (parity {@code admin-be}, dengan perbaikan).
 *
 * <p><b>Perbaikan dari admin-be:</b>
 * <ul>
 *   <li>{@code ConstraintViolationException} (validasi {@code @Validated} pada
 *       parameter) ditangani → 400, bukan 500.</li>
 *   <li>{@code DataIntegrityViolationException} (mis. bentrok UNIQUE
 *       {@code idempotency_key}, CHECK saldo minus) dipetakan → 409 dengan pesan
 *       ramah, bukan 500 bocor SQL.</li>
 *   <li>{@code AccessDeniedException} RBAC → 403 (sebelumnya jatuh ke 500).</li>
 * </ul>
 */
@ControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    /**
     * Saklar status validasi (issue #361): nilai ini menggantikan static mutable
     * yang dulu tinggal di {@code CommonResponse}. Di-inject lewat konstruktor
     * supaya setiap instance (termasuk di test) memakai nilainya sendiri.
     */
    private final ValidasiContractConfig validasiContract;

    /**
     * Metrik 503 (issue #452). Opsional supaya konstruktor satu-argumen tetap
     * bisa dipakai unit test yang tidak peduli metrik.
     */
    private MetrikDatabaseSibuk metrikDatabaseSibuk;

    @Autowired(required = false)
    public void setMetrikDatabaseSibuk(MetrikDatabaseSibuk metrikDatabaseSibuk) {
        this.metrikDatabaseSibuk = metrikDatabaseSibuk;
    }

    /** Jeda yang disarankan untuk klien saat menerima 503 (detik). */
    static final int RETRY_AFTER_DETIK = 1;

    public GlobalExceptionHandler(ValidasiContractConfig validasiContract) {
        this.validasiContract = validasiContract;
    }

    private SimpleResponse buildSimpleResponse(String... messages) {
        SimpleResponse simpleResponse = new SimpleResponse();
        simpleResponse.setStatus(0);
        simpleResponse.setMessage(new ArrayList<>(Arrays.asList(messages)));
        return simpleResponse;
    }

    // ────────────────────────────────────────────────────────────────
    // VALIDASI INPUT → HTTP 400 (issue #251)
    //
    // Dulu error validasi dijawab HTTP 200 (body `status:0` untuk binding
    // dan `code=100` untuk body). Akibatnya klien tak bisa membedakan
    // sukses dari gagal lewat status code, dan request cacat pun "lolos"
    // sebagai 200 sehingga jalur RBAC-nya tak pernah diuji.
    //
    // Sekarang: HTTP 400 + body `{code, message, timestamp}` — bentuk yang
    // sudah dibaca FE tetap dipertahankan, hanya status HTTP-nya yang
    // diperbaiki. `kantin.validation.http-400=false` mengembalikan seluruh
    // respons validasi ke HTTP 200 (saklar mundur, lihat ValidasiContractConfig).
    // ────────────────────────────────────────────────────────────────

    @ExceptionHandler(ServletRequestBindingException.class)
    public ResponseEntity<?> handleServletRequestBindingException(ServletRequestBindingException ex) {
        return CommonResponse.badRequest("Permintaan tidak lengkap: " + ex.getMessage());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<?> handleMissingParam(MissingServletRequestParameterException ex) {
        return CommonResponse.badRequest("Parameter wajib tidak ada: " + ex.getParameterName());
    }

    /**
     * Part multipart wajib tidak dikirim (issue #574), mis. upload tanpa
     * {@code file}. Exception ini turunan {@code ServletException}, bukan
     * {@link ServletRequestBindingException}, jadi tanpa handler eksplisit ia
     * jatuh ke fallback 500 + log ERROR padahal kesalahan permintaan klien.
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<?> handleMissingPart(MissingServletRequestPartException ex) {
        return CommonResponse.badRequest("Bagian multipart wajib tidak ada: " + ex.getRequestPartName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<?> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return CommonResponse.badRequest(ex.getName() + " Type Data Salah");
    }

    /** Validasi parameter kendali (@RequestParam/@PathVariable) → 400. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<?> handleMethodValidation(HandlerMethodValidationException ex) {
        Map<String, String> pesan = new LinkedHashMap<>();
        for (ParameterValidationResult hasil : ex.getParameterValidationResults()) {
            String nama = hasil.getMethodParameter().getParameterName();
            for (MessageSourceResolvable galat : hasil.getResolvableErrors()) {
                pesan.put(nama, galat.getDefaultMessage());
            }
        }
        return CommonResponse.validationError(pesan, validasiContract.validasiHttp400());
    }

    /** Constraint jakarta.validation pada parameter → 400. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<?> handleConstraintViolation(ConstraintViolationException ex) {
        Map<String, String> pesan = new LinkedHashMap<>();
        for (ConstraintViolation<?> pelanggaran : ex.getConstraintViolations()) {
            pesan.put(pelanggaran.getPropertyPath().toString(), pelanggaran.getMessage());
        }
        return CommonResponse.validationError(pesan, validasiContract.validasiHttp400());
    }

    /** Body JSON rusak/tidak terbaca → 400 (dulu jatuh ke 500 generik). */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> handleBodyTidakTerbaca(HttpMessageNotReadableException ex) {
        return CommonResponse.badRequest("Body permintaan tidak valid");
    }

    // ────────────────────────────────────────────────────────────────
    // DOMAIN
    // ────────────────────────────────────────────────────────────────

    /**
     * Data tidak ada ATAU milik sekolah lain → 404 (PRD §11.4).
     *
     * <p>Tidak dicatat ERROR: 404 adalah kondisi normal (data memang tidak ada
     * atau milik tenant lain), bukan kesalahan server. Sebelumnya setiap 404
     * menulis log ERROR lewat {@code ErrorLogger} sehingga log dan metrik
     * error naik tanpa gangguan nyata (issue #575).
     */
    @ExceptionHandler(NotFoundEntity.class)
    public ResponseEntity<?> notFoundEntityExceptionHandler(NotFoundEntity e) {
        log.debug("Data tidak ditemukan: {}", e.getMessage());
        return CommonResponse.noData(e.getMessage());
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<?> unauthorizedExceptionHandler(UnauthorizedException e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.unauthenticated(e.getMessage());
    }

    @ExceptionHandler(JWTExpiredException.class)
    public ResponseEntity<?> handleJWTExpiredException(JWTExpiredException ex) {
        return CommonResponse.unauthenticated("Token kedaluwarsa");
    }

    @ExceptionHandler(TokenRefreshException.class)
    public ResponseEntity<?> handleTokenRefreshException(TokenRefreshException ex) {
        return CommonResponse.unauthenticated(ex.getMessage());
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<?> forbiddenExceptionHandler(ForbiddenException e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.forbidden(e.getMessage());
    }

    @ExceptionHandler(InvalidOperationException.class)
    public ResponseEntity<?> invalidOperationExceptionHandler(InvalidOperationException e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.badRequest(e.getMessage());
    }

    /**
     * Pelanggaran invarian internal (mis. qty ≤ 0 di {@code HppService},
     * perintah mutasi tanpa {@code sekolahId}) → 500.
     *
     * <p>Status &amp; body sengaja SAMA dengan fallback {@link Exception} di
     * bawah, supaya penggantian exception generik ke exception domain (#360)
     * tidak mengubah kontrak HTTP. Pesan teknis hanya masuk log.
     */
    @ExceptionHandler(InvariantViolationException.class)
    public ResponseEntity<?> invariantViolationHandler(InvariantViolationException e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.serverError("Terjadi kesalahan pada server");
    }

    @ExceptionHandler({ConflictException.class, IdempotencyConflictException.class})
    public ResponseEntity<?> conflictExceptionHandler(RuntimeException e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.conflict(e.getMessage());
    }

    // ────────────────────────────────────────────────────────────────
    // KEAMANAN
    // ────────────────────────────────────────────────────────────────

    @ExceptionHandler(ExpiredJwtException.class)
    public ResponseEntity<?> expiredJwtExceptionHandler(ExpiredJwtException e) {
        return CommonResponse.unauthenticated("Token kedaluwarsa");
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<SimpleResponse> handleBadCredentialsException(BadCredentialsException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(buildSimpleResponse("Kredensial tidak valid"));
    }

    /**
     * RBAC gagal → 403 (bukan 500 seperti admin-be).
     *
     * <p>Setiap penolakan method security dicatat level {@code WARN} (SEC-06)
     * agar anomali akses bisa dideteksi. Penolakan di level filter-chain
     * (mis. request tanpa token) ditangani entry point sebagai 401 dan tidak
     * lewat handler ini. Hanya path URI yang dicatat — query string tidak,
     * supaya parameter sensitif tidak masuk log. Identitas diambil dari
     * {@link TenantContext} yang masih terisi sampai filter selesai.
     *
     * @param ex      exception akses ditolak dari method security
     * @param request request yang ditolak
     * @return respons 403 standar
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<?> handleAccessDenied(AccessDeniedException ex,
                                                HttpServletRequest request) {
        IdentitasKantin identitas = TenantContext.get();
        log.warn("Akses ditolak (403): userId={}, sekolahId={}, uri={}",
                identitas == null ? null : identitas.getUserId(),
                identitas == null ? null : identitas.getSekolahId(),
                request.getRequestURI());
        return CommonResponse.forbidden("Anda tidak berhak mengakses aksi ini");
    }

    // ────────────────────────────────────────────────────────────────
    // VALIDASI INPUT
    // ────────────────────────────────────────────────────────────────

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<?> handleValidationException(MethodArgumentNotValidException ex) {
        BindingResult result = ex.getBindingResult();
        List<FieldError> fieldErrors = result.getFieldErrors();

        Map<String, String> validationMessages = new HashMap<>();
        for (FieldError fieldError : fieldErrors) {
            String errorMessage;
            if (Objects.equals(fieldError.getCode(), "typeMismatch")) {
                errorMessage = "Type data salah";
            } else {
                errorMessage = fieldError.getDefaultMessage();
            }
            validationMessages.put(fieldError.getField(), errorMessage);
        }
        return CommonResponse.validationError(validationMessages, validasiContract.validasiHttp400());
    }

    // ────────────────────────────────────────────────────────────────
    // DATABASE
    // ────────────────────────────────────────────────────────────────

    /**
     * Pelanggaran integritas DB → 409 dengan pesan ramah.
     *
     * <p>Validator terakhir ada di DB (CHECK saldo tidak minus, UNIQUE
     * idempotency_key). Bila kode lupa menangkapnya, jangan bocorkan SQL — ubah
     * jadi konflik yang bisa dipahami.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<?> handleDataIntegrity(DataIntegrityViolationException ex) {
        ErrorLogger.printFilteredStackTrace(ex);
        return CommonResponse.conflict("Operasi ditolak oleh aturan data (kemungkinan data ganda atau melanggar batas)");
    }

    /**
     * Timeout query, lock timeout, deadlock, serialization failure, atau kolam
     * koneksi penuh → 503 + {@code Retry-After} (issue #435, diperluas #452).
     *
     * <p>Setelah #435 memasang batas waktu, ketiga kondisi ini benar-benar bisa
     * muncul saat kontensi. Sebelumnya semuanya jatuh ke 500 generik sehingga
     * kasir tidak tahu apakah aman diulang. Tap bersifat idempoten, jadi 503
     * dengan pesan "ulangi" adalah kontrak yang tepat.
     */
    @ExceptionHandler({QueryTimeoutException.class, ConcurrencyFailureException.class,
            TransientDataAccessException.class, CannotGetJdbcConnectionException.class})
    public ResponseEntity<?> handleDatabaseBusy(RuntimeException ex) {
        String jenis = MetrikDatabaseSibuk.jenisUntuk(ex);
        if (metrikDatabaseSibuk != null) {
            metrikDatabaseSibuk.catat(jenis);
        }

        String pesan = switch (jenis) {
            case MetrikDatabaseSibuk.JENIS_QUERY_TIMEOUT ->
                    "Server sedang sibuk: permintaan memakan waktu terlalu lama. Silakan ulangi.";
            case MetrikDatabaseSibuk.JENIS_KUNCI, MetrikDatabaseSibuk.JENIS_DEADLOCK ->
                    "Server sedang sibuk: data sedang dipakai transaksi lain. Silakan ulangi.";
            case MetrikDatabaseSibuk.JENIS_SERIALISASI ->
                    "Server sedang sibuk: transaksi bentrok dan perlu diulang. Silakan ulangi.";
            case MetrikDatabaseSibuk.JENIS_KONEKSI ->
                    "Server tidak dapat terhubung ke database. Silakan ulangi beberapa saat lagi.";
            default -> "Server sedang sibuk. Silakan ulangi.";
        };

        log.warn("Database sibuk ({} -> {}): permintaan dikembalikan 503",
                ex.getClass().getSimpleName(), jenis);
        log.debug("Detail kondisi database sibuk", ex);
        return CommonResponse.serviceUnavailable(pesan, RETRY_AFTER_DETIK);
    }

    /**
     * 503 karena kapasitas internal penuh (mis. batas ekspor laporan bersamaan
     * tercapai) - issue #452. Bukan kesalahan data, jadi bukan 409.
     */
    @ExceptionHandler(ServerBusyException.class)
    public ResponseEntity<?> handleServerBusy(ServerBusyException ex) {
        if (metrikDatabaseSibuk != null) {
            metrikDatabaseSibuk.catat(MetrikDatabaseSibuk.JENIS_LAINNYA);
        }
        log.warn("Server sibuk: {}", ex.getMessage());
        return CommonResponse.serviceUnavailable(ex.getMessage(), RETRY_AFTER_DETIK);
    }

    /**
     * 503 karena penyimpanan berkas (MinIO/S3 atau disk lokal) tidak dapat
     * diakses — issue #575.
     *
     * <p>Dulu kondisi ini jatuh ke 400 "Gagal membaca berkas dari penyimpanan"
     * sehingga klien tidak bisa membedakan gangguan infrastruktur dari
     * permintaan cacat maupun dari berkas yang memang tidak ada (404). Pesan
     * generik dari service dipakai apa adanya; detail teknis hanya di log
     * (WARN, bukan ERROR — ini gangguan sementara yang aman diulang).
     */
    @ExceptionHandler(StorageUnavailableException.class)
    public ResponseEntity<?> handleStorageUnavailable(StorageUnavailableException ex) {
        log.warn("Penyimpanan berkas tidak dapat diakses: {}", ex.getMessage());
        return CommonResponse.serviceUnavailable(ex.getMessage(), RETRY_AFTER_DETIK);
    }

    /**
     * Sisa {@link DataAccessException} yang tidak tertangkap handler yang lebih
     * spesifik (issue #484).
     *
     * <p>Spring hanya menerjemahkan sebagian SQLState menjadi
     * {@link QueryTimeoutException}. Query yang dibatalkan karena
     * {@code SET LOCAL statement_timeout} (57014 — dipasang ekspor laporan di
     * #452) kadang tiba sebagai {@code UncategorizedSQLException} mentah,
     * sehingga dulu jatuh ke fallback 500 "Terjadi kesalahan pada server".
     * Sekarang SQLState "coba lagi nanti" dijawab 503 + {@code Retry-After};
     * kegagalan data lain tetap 500 generik agar SQL tidak bocor ke klien.
     */
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<?> handleDataAccessTakTerklasifikasi(DataAccessException ex) {
        if (MetrikDatabaseSibuk.apakahSibuk(ex)) {
            log.warn("Akses data gagal karena kondisi sementara (SQLState={}): dijawab 503",
                    MetrikDatabaseSibuk.sqlState(ex));
            return handleDatabaseBusy(ex);
        }
        log.error("Kesalahan akses data tak terklasifikasi: {}", ex.getClass().getName());
        ErrorLogger.printFilteredStackTrace(ex);
        return CommonResponse.serverError("Terjadi kesalahan pada server");
    }

    // ────────────────────────────────────────────────────────────────
    // FALLBACK
    // ────────────────────────────────────────────────────────────────

    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ResponseEntity<?> noResourceFoundExceptionHandler(NoResourceFoundException e) {
        return CommonResponse.noEndpoint("endpoint tidak ditemukan: " + e.getResourcePath());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> maxUploadSizeExceededException(MaxUploadSizeExceededException ex) {
        return CommonResponse.badRequest(
                "Jumlah upload file terlalu besar, harus kurang dari batas yang ditentukan");
    }

    /**
     * Metode HTTP tidak didukung endpoint (issue #578), mis. {@code GET} ke
     * endpoint {@code POST}. Sebelumnya jatuh ke fallback {@code Exception} →
     * 500; {@code ExceptionHandlerExceptionResolver} berjalan sebelum resolver
     * bawaan Spring sehingga pemetaan 405 bawaan tidak pernah tercapai.
     *
     * @param ex exception Spring yang membawa daftar metode yang sah
     * @return 405 dengan header {@code Allow} bila daftar metode tersedia
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<?> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        ResponseEntity<Response<Object>> dasar = CommonResponse.methodNotAllowed(
                "Metode HTTP tidak didukung untuk endpoint ini");
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(dasar.getStatusCode());
        Set<HttpMethod> didukung = ex.getSupportedHttpMethods();
        // Paritas DefaultHandlerExceptionResolver Spring: bila exception tidak
        // membawa daftar metode (mis. dibuat manual tanpa daftar), header Allow
        // tidak bisa disusun. Jalur normal selalu membawa daftar dari
        // RequestMappingHandlerMapping sehingga 405 tetap menyertakan Allow.
        if (didukung != null && !didukung.isEmpty()) {
            builder.allow(didukung.toArray(HttpMethod[]::new));
        }
        return builder.body(dasar.getBody());
    }

    /**
     * {@code Content-Type} tidak didukung endpoint (issue #578), mis. body JSON
     * dikirim ke endpoint {@code multipart/form-data}. Sebelumnya 500; sekarang
     * 415 + header {@code Accept} berisi tipe yang sah.
     *
     * @param ex exception Spring yang membawa daftar tipe media yang sah
     * @return 415 dengan header {@code Accept} bila daftar tipe tersedia
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<?> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        ResponseEntity<Response<Object>> dasar = CommonResponse.unsupportedMediaType(
                "Content-Type tidak didukung untuk endpoint ini");
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(dasar.getStatusCode());
        List<MediaType> didukung = ex.getSupportedMediaTypes();
        if (didukung != null && !didukung.isEmpty()) {
            builder.header(HttpHeaders.ACCEPT, MediaType.toString(didukung));
        }
        return builder.body(dasar.getBody());
    }

    /**
     * {@code Accept} klien tidak bisa dipenuhi endpoint (issue #581), mis.
     * {@code Accept: application/xml} ke endpoint JSON. Sebelumnya jatuh ke
     * fallback {@code Exception}: tercatat ERROR palsu lewat {@link ErrorLogger},
     * lalu upaya menulis body JSON memicu kegagalan negosiasi kedua sehingga
     * {@code DefaultHandlerExceptionResolver} baru mengirim 406 body kosong.
     *
     * <p><b>Jangan menulis body di sini.</b> Negosiasi konten sudah gagal, jadi
     * body apa pun (termasuk JSON) akan ditolak klien dan memicu exception
     * kedua. Respons sengaja tanpa body; kontrak {@code {code,message,timestamp}}
     * tidak berlaku untuk 406.
     *
     * @param ex exception Spring yang membawa daftar tipe yang bisa dihasilkan
     * @return 406 tanpa body
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<?> handleMediaTypeNotAcceptable(HttpMediaTypeNotAcceptableException ex) {
        log.warn("Accept klien tidak bisa dipenuhi endpoint: tipe didukung={}",
                ex.getSupportedMediaTypes());
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> exceptionHandler(Exception e) {
        ErrorLogger.printFilteredStackTrace(e);
        return CommonResponse.serverError("Terjadi kesalahan pada server");
    }
}
