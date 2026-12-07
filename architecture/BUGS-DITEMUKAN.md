# 🐞 BUGS-DITEMUKAN.md — Catatan Bug & Perbaikan

> Daftar bug nyata yang ditemukan saat membangun `kantin-be`, terutama dari
> mewarisi pola `admin-be`. Setiap entri: gejala → akar masalah → perbaikan.
>
> **Tujuan:** mencegah tim mengulang bug yang sama (terutama saat copy-paste
> dari `admin-be`).

Status: ✅ diperbaiki · ⚠️ perilaku disengaja (didokumentasikan) · 🔲 menunggu

---

## B1 — `spring-boot-starter-aop` tidak ada di Spring Boot 4

- **Gejala:** `mvn compile` gagal: `'dependencies.dependency.version' for org.springframework.boot:spring-boot-starter-aop:jar is missing`.
- **Akar:** Spring Boot 4 **menghapus** artifact `spring-boot-starter-aop` dari BOM; diganti **`spring-boot-starter-aspectj`**.
- **Perbaikan:** ✅ pakai `spring-boot-starter-aspectj` (`pom.xml`).
- **Catatan:** perubahan breaking tak terdokumentasi jelas — hati-hati saat menyalin dependency dari proyek lama.

## B2 — `@ConfigurationProperties` prefix + nama field salah

- **Gejala:** `cannot find symbol: method getCookieName()`.
- **Akar:** field bernama `name` + `@ConfigurationProperties(prefix="jwt.cookie")` → getter jadi `getName()`, bukan `getCookieName()`.
- **Perbaikan:** ✅ rename field ke `cookieName`, properti jadi `jwt.cookie.name` (`JwtConfigValues.java`).

## B3 — PostgreSQL 18 restart-loop di Docker

- **Gejala:** container `kantin-postgres` restart terus; log: *"there appears to be PostgreSQL data in /var/lib/postgresql/data (unused mount/volume)"*.
- **Akar:** PostgreSQL 18 mengubah tata letak data. Mount di `/var/lib/postgresql` (tanpa `/data`), bukan cara lama.
- **Perbaikan:** ✅ ubah volume di `docker-compose.yml` → `kantin_pgdata:/var/lib/postgresql`.
- **Catatan:** menghapus volume lama wajib (`docker compose down -v`) agar tidak bentrok.

## B4 — Spring Boot membuat user default ("generated security password")

- **Gejala:** log WARN `Using generated security password: <uuid>`.
- **Akar:** `UserDetailsServiceAutoConfiguration` aktif karena tak ada `UserDetailsService` — padahal `kantin-be` tak punya login sendiri (ADR-0002).
- **Perbaikan:** ✅ kecualikan autoconfig di `application.properties`.

## B5 — Jackson 3 di Spring Boot 4 (bukan Jackson 2)

- **Gejala:** (potensial) `NoClassDefFoundError: com/fasterxml/jackson/databind/ObjectMapper` saat menyalin kode.
- **Akar:** Spring Boot 4 memakai **Jackson 3** (`tools.jackson.*`). Import `com.fasterxml.jackson.databind.*` **tidak berlaku** untuk `ObjectMapper`/`JsonMapper`.
- **Perbaikan:** ✅ gunakan `tools.jackson.databind.json.JsonMapper` di filter & entry point.
- **Catatan:** anotasi (`com.fasterxml.jackson.annotation.*`) masih di Jackson 2 *annotations*; jangan tertukar.

## B6 — `CommonResponse.forbidden()` membalas HTTP 200

- **Gejala:** RBAC gagal → body `{"code":403,...}` tapi status HTTP **200**. FE sulit membedakan sukses/gagal.
- **Akar:** warisan `admin-be` — `forbidden()` memakai `ResponseEntity.ok(...)`.
- **Perbaikan:** ✅ ubah ke `ResponseEntity.status(HttpStatus.FORBIDDEN)` + set `code=403`.

## B7 — Validasi dijawab HTTP 200 + `code=100`

- **Gejala:** input tidak valid → HTTP 200, `code=100`, field `validation`.
- **Akar:** kontrak FE SKOOLIA lama (warisan `admin-be`).
- **Perbaikan:** ✅ **diubah ke HTTP 400** (issue #251, 2026-10-22). Bentuk body dipertahankan (`code`/`message`/`timestamp` + `validation`), hanya status HTTP-nya yang dibetulkan — sekarang juga berlaku untuk error parameter (`MissingServletRequestParameterException`, `MethodArgumentTypeMismatchException`, `HandlerMethodValidationException`, `ConstraintViolationException`) dan body JSON rusak (`HttpMessageNotReadableException`, dulu jatuh ke 500).
- **Saklar mundur:** `kantin.validation.http-400=false` mengembalikan seluruh respons validasi ke HTTP 200 (lihat `ValidasiContractConfig`).
- **Sisa pekerjaan (di luar #251):** pesan `message` untuk body validasi masih `"ERROR MAPPING"` — teks tak berguna bagi pengguna; pesan per-field ada di `validation`, tapi FE belum membacanya.

## B8 — Endpoint tak dikenal membalas 401, bukan 404

- **Gejala:** `GET /api/tidak-ada` tanpa token → **401** (bukan 404).
- **Akar:** filter security menolak sebelum routing; request tanpa token ke path apa pun → 401. Setelah token valid, path tak dikenal → 404.
- **Keputusan:** ⚠️ **diterima** — ini praktik aman (tidak membocorkan endpoint mana yang ada). 404 tetap muncul untuk path tak dikenal **dengan token valid**.

## B9 — Filter JWT berstate (race condition)

- **Gejala:** (potensial) token salah issuer terverifikasi saat request konkuren.
- **Akar:** draft awal menyimpan hasil verifikasi di field instance filter (di-share antar thread).
- **Perbaikan:** ✅ hasil verifikasi dikembalikan sebagai `record HasilVerifikasi` lokal — tanpa state bersama.

## B10 — TenantContext bocor antar request

- **Gejala:** (potensial) request tanpa token bisa memakai sekolah dari request sebelumnya.
- **Akar:** `ThreadLocal` (dipakai Tomcat) tidak dibersihkan.
- **Perbaikan:** ✅ `TenantContext.clear()` di blok `finally` filter.

---

## 🔍 Audit Keamanan Lanjutan (Fase 3+) — B11–B18

Ditemukan pada audit menyeluruh (skill *backend-security-coder* + *bug-hunter*)
terhadap kriteria **Security & Controller / Service & Repository / Database &
Integration**. Semua sudah ditindaklanjuti kecuali yang ditandai menunggu.

## B11 — CORS `*` + `allowCredentials(true)` (celah lintas-origin)

- **Gejala:** kombinasi origin wildcard **dan** kredensial aktif.
- **Akar:** `WebSecurityConfig` memakai `setAllowedOriginPatterns(List.of("*"))` **bersamaan dengan** `setAllowCredentials(true)`. Ini membuat **setiap situs** dapat mengirim request ber-kredensial (cookie `skoolia-cookies`) dan membaca respons — isolasi origin praktis hilang.
- **Perbaikan:** ✅ origin eksplisit dari properti `kantin.cors.allowed-origins` (default dev `http://localhost:5173,http://localhost:3000`), header di-allowlist, wildcard **dibuang** meski ada di config.
- **Catatan:** wajib diset eksplisit sebelum production (via env `KANTIN_CORS_ORIGINS`).

## B12 — Verifikasi `alg` dilakukan di *claims*, bukan *header* (proteksi palsu)

- **Gejala:** blok kode "menolak token ber-header alg lain" tidak pernah berjalan.
- **Akar:** `KantinJwtDecoder.verifikasi` memeriksa `claims.get("alg")`. `alg` adalah **header** JWT, bukan klaim — nilainya selalu `null` → blok terlewati (komentar menyesatkan).
- **Perbaikan:** ✅ periksa `parsed.getHeader().getAlgorithm()` dan tolak bila ≠ `RS256`.

## B13 — Issuer JWT tidak pernah diverifikasi (token lintas-issuer lolos)

- **Gejala:** token dari issuer lain (walau signature sah dengan key yang sama) diterima.
- **Akar:** `JwtProperties.verifyIssuer` default `false` dan `KantinJwtDecoder` **tidak pernah** memanggil `requireIssuer(...)`. Janji `SECURITY.md` ("verifikasi terhadap 2 issuer") tidak terwujud.
- **Perbaikan:** ✅ `verifyIssuer` default **`true`**; decoder memanggil `requireIssuer(...)` sesuai `SumberToken` (admin vs mobile). Bisa dimatikan sementara via `jwt.verify-issuer=false` bila token uji belum memuat issuer yang sesuai (Q1/Q2).

## B14 — Replay idempotency tap tidak memeriksa tenant (kebocoran lintas-sekolah)

- **Gejala:** idempotency key yang sama dari sekolah lain dapat mengembalikan detail transaksi sekolah pemilik key.
- **Akar:** `TapService.bangunReplay` memakai `findByIdempotencyKey` (tanpa filter `sekolah_id`) dan **tidak** membandingkan `trx.getSekolahId()` dengan sekolah pemanggil. Key dibuat klien → bisa bentrok/berulang.
- **Perbaikan:** ✅ guard tenant di `bangunReplay` → `NotFoundEntity` (HTTP 404, bukan bocor) bila transaksi bukan milik sekolah pemanggil.

## B15 — Koreksi saldo tanpa idempotency key (double-apply)

- **Gejala:** retry jaringan / double-submit koreksi bendahara menambah/mengurangi saldo **dua kali**.
- **Akar:** `SaldoTopUpService.koreksi` membangun `PerintahMutasiSaldo` **tanpa** `.idempotencyKey(...)` (bandingkan `topUpTunai` yang benar). Jalur penanganan balapan `DataIntegrityViolationException` di `LedgerSaldoService` hanya bekerja bila key ada → tanpa key, retry jadi error 500, bukan idempoten.
- **Perbaikan:** ✅ `koreksi` kini **wajib** `referensiId` (nomor berita acara) → idempotency key `KOREKSI-<referensiId>`; validasi menolak bila kosong.

## B16 — Audit koreksi mengisi `nilai_lama` dengan saldo *sesudah*

- **Gejala:** audit log koreksi kehilangan saldo sebelum mutasi.
- **Akar:** `SaldoTopUpService.koreksi` melempar `hasil.getSaldoSetelah()` ke slot `nilai_lama` (harusnya saldo sebelumnya).
- **Perbaikan:** ✅ hitung saldo sebelum (`saldoSetelah ∓ nominal` sesuai arah) → `nilai_lama = saldoSebelum`, `nilai_baru = saldoSetelah`; audit hanya untuk mutasi baru (bukan replay).

## B17 — Lock/read ledger tidak ter-scope tenant pada `WHERE`

- **Gejala:** baris `saldo_cache`/`stok_cache`/`sesi_kasir` sekolah lain ikut terkunci/serialisasi (blast radius bila cek pasca-lock terlewat).
- **Akar:** `SaldoCacheRepository.kunciUntukUpdate(subjekTipe, subjekId)`, `StokCacheRepository.kunciUntukUpdate(menuId)`, `SesiKasirRepository.kunciBerdasarkanTitikTanggal(...)` tidak menyertakan `sekolah_id` di `WHERE` (PK cache juga tidak memuat `sekolah_id`). Tenant baru dicek **setelah** lock di service.
- **Perbaikan:** ✅ `sekolah_id` kini **wajib** ikut di `WHERE` ketiga query kunci (`SaldoCacheRepository`, `StokCacheRepository`, `SesiKasirRepository.kunciUntukUpdate` & `kunciBerdasarkanTitikTanggal`); pemanggil di `LedgerSaldoService`/`LedgerStokService`/`SesiKasirService` diperbarui. Cek tenant pasca-lock **tetap** dipertahankan sebagai pertahanan berlapis. Diuji oleh `IsolasiTenantLockIT`.
- **Catatan:** query read (`findBySekolahIdAnd…`) sudah tenant-scoped sebelumnya.

## B18 — Audit logger baru placeholder; opname & barang masuk belum diaudit

- **Gejala:** audit §11.7 tidak tahan-restart & tidak bisa di-query (hanya `log.info`).
- **Akar:** `AuditLogger.catat` masih placeholder (tabel `audit_log` belum ada). Selain itu `LedgerStokService.masukBarang` & `sesuaikanOpname` **belum** memanggil audit sama sekali, padahal "barang masuk & pembalik" + "opname" **wajib** diaudit (`CONVENTIONS.md` §6).
- **Perbaikan:** ✅ dibuat migrasi `V5__CreateAuditLog.sql` (tabel `audit_log` append-only + trigger + indeks), model `AuditLog` (`@Immutable`, `Persistable`), repositori `AuditLogRepository`, dan `AuditLogger` kini **menulis baris DB nyata** (`Propagation.MANDATORY` → audit ikut transaksi aksi). `masukBarang` & `sesuaikanOpname` memanggil audit (`BARANG_MASUK` / `OPNAME_STOK` + alasan + `nilai_lama`→`nilai_baru`). Diuji oleh `AuditLoggerIT`.

## B19 — `S3Storage.viewFile`/`deleteFile` tanpa validasi nama objek (path-traversal / IDOR)

- **Gejala:** pemanggil bisa meminta objek di luar prefix tenant-nya (mis. menyisipkan `../`) atau membaca objek internal mana pun di bucket.
- **Akar:** `viewFile`/`deleteFile` langsung meneruskan `objectName` ke MinIO tanpa validasi; hanya `uploadFile` yang memvalidasi **ekstensi**.
- **Perbaikan:** ✅ ditambahkan `validasiObjectName(...)` (tolak absolut/`..`/`\`/NUL, allowlist karakter `[A-Za-z0-9._-]`) yang dipanggil di `uploadFile`, `viewFile`, dan `deleteFile`.
- **Catatan:** endpoint HTTP file belum dibuat; bila nanti dibuat, **wajib** juga memaksa prefix tenant (`sekolah-<id>/`) sebelum memanggil helper ini.
- **Hardening unggah (#374, M-01..M-03):**
  - Batas ukuran per folder di `StorageService`: foto `menu` **5 MB**, folder lain **10 MB** (selaras `spring.servlet.multipart.max-file-size=10MB`, `max-request-size=12MB`). Sebelumnya batas global 50 MB.
  - Allowlist ekstensi khusus `menu`: `.jpg`, `.jpeg`, `.png`, `.webp` — `.svg`/arsip/multimedia ditolak walau `S3Storage` mengizinkannya untuk folder lain.
  - `Content-Type` objek ditentukan **server-side** dari ekstensi (`S3Storage.contentTypeUntuk`), bukan header klien; ekstensi tak dikenal → `application/octet-stream`. `.svg` juga dipetakan ke `application/octet-stream` agar berkas berisi `<script>` tidak dirender bila bucket publik.
  - `MenuRequest.fotoUrl` divalidasi `@Pattern` (tolak `javascript:`/`data:`/`file:`/`vbscript:`), lalu `KatalogService` memastikan path relatif, query `?path=`, dan URL absolut ke host `minio.url-final` semuanya berada di prefix tenant pemanggil; segmen `..`/backslash ditolak.

## B20 — Artefak generator ID tak-aman di `Constants` berisiko diwarisi

- **Gejala:** `Constants.idGenerator()` (epoch-millis + 3 digit acak) & `sortableIdGenerator()` berpotensi **tabrakan PK** pada trafik tinggi bila disalin dari `admin-be`.
- **Akar:** method statis lama tetap ada meski seluruh entitas sudah memakai bean `IdGenerator` (monoton + offset per-JVM).
- **Perbaikan:** ✅ `sortableIdGenerator()` ditandai `@Deprecated(forRemoval=true)`; dokumentasi `idGenerator()` diberi peringatan tegas "JANGAN dipakai"; semua pemakaian internal sudah memakai bean `IdGenerator`.

---

## B21 — (bukan bug) Audit top-up & void SUDAH ada

- **Status:** ✅ Terverifikasi saat audit lanjutan — `SaldoTopUpService` (`TOPUP_TUNAI`, `KOREKSI_SALDO`) dan `VoidService` (`VOID_TRANSAKSI`) **sudah** memanggil `AuditLogger.catat`, hanya saat mutasi baru (`!isIdempotentReplay()`) agar replay tidak menggandakan jejak. Tidak ada perbaikan diperlukan.

## B22 — `CommonResponse.serverError(Exception)` / `databaseError(Exception)` membocorkan pesan internal

- **Gejala:** kedua method memakai `e.getMessage()` sebagai pesan respons ke klien — bisa memuat detail SQL/stack internal (info-leak).
- **Akar:** warisan pola `admin-be`. Keduanya **tidak dipakai** di kantin-be (`GlobalExceptionHandler` selalu memakai pesan generik), tetapi berisiko disalin tim.
- **Perbaikan:** ✅ `serverError(Exception)` kini mengembalikan pesan generik (`Terjadi kesalahan pada server`); `databaseError(Exception)` ditandai `@Deprecated(forRemoval=true)` + pesan generik. Detail asli tetap dicatat server-side via `ErrorLogger`.

## B23 — Redis dead config (belum dipakai) & health check menyesatkan

- **Gejala:** bean `RedisTemplate` ada & terkonfigurasi, tetapi **tidak ada pemakai** di kode bisnis. Health check Redis bawaan bisa melaporkan `DOWN` di dev yang sengaja tanpa Redis.
- **Akar:** Redis disiapkan untuk rate-limit/blacklist token yang belum diimplementasi (`SECURITY.md` §7).
- **Perbaikan:** ✅ `management.health.redis.enabled=${REDIS_HEALTH_ENABLED:false}` (dev tanpa Redis tidak DOWN palsu) + `spring.data.redis.timeout` + dokumentasi status di `SECURITY.md`. **Keputusan**: pertahankan (parity admin-be, siap dipakai) alih-alih hapus — tetapi **jangan** jadikan dependency wajib sampai benar-benar dipakai.

## B24 — (perbaikan) Endpoint tap stub + duplikasi konversi aktor id

- **Gejala:** (a) `KasirController.tap()` masih `throw InvalidOperationException` — `TapService` yang sudah lengkap & teruji **tidak terpanggil**, fitur inti kasir tak bisa dipakai; (b) konversi `userId` (String) → `Long` aktor id diduplikasi di tiap pemanggil (`TapService.idPetugas`), rawan inkonsistensi pesan error.
- **Akar:** controller sengaja di-stub menunggu Q1/Q2/Q7 (sudah usang karena service selesai).
- **Perbaikan:** ✅
  - `KasirController` kini memanggil service nyata: `POST tap`, `POST transaksi/{id}/void`, `POST sesi/buka`, `GET sesi/{id}/rekap`, `POST sesi/{id}/tutup`, `GET sesi/{id}`. Tenant dari `TenantContext` (bukan body).
  - Konversi aktor dipusatkan di `IdentitasKantin.aktorIdWajib()` (single source of truth); `TapService` memakainya.
  - DTO baru: `VoidRequest`, `BukaSesiRequest`.
  - Tes: `IdentitasKantinTest` (5), `KasirControllerTest` (3, MockMvc standalone).

## B25 — (perbaikan) Endpoint saldo & stok belum di-expose

- **Gejala:** `SaldoTopUpService`, `LedgerSaldoService`, `LedgerStokService` lengkap & teruji, tetapi **tidak ada controller** — fitur top-up, koreksi, barang masuk, opname, baca saldo/stok tak bisa dipakai via HTTP.
- **Akar:** controller belum dibuat; plus operasi tulis stok bertanda `@Transactional(MANDATORY)` sehingga controller tak boleh memanggil service langsung.
- **Perbaikan:** ✅
  - `SaldoController` (`/api/saldo`): topup, koreksi, lihat, rekonsiliasi.
  - `StokController` (`/api/stok`): barang-masuk, opname, lihat, menipis, rekonsiliasi.
  - Facade **transaksi-owning** `StokOperasiService` (membuka transaksi lalu mendelegasikan ke `LedgerStokService`) + `SaldoOperasiService` (baca-agregat).
  - DTO: `TopUpRequest`, `KoreksiSaldoRequest`, `BarangMasukRequest`, `OpnameRequest`, `SaldoResponse`, `MutasiSaldoItem`, `StokResponse`.
  - Dokumen baru `architecture/API-ENDPOINTS.md` (single source of truth endpoint).
  - Tes: `SaldoControllerTest` (3), `StokControllerTest` (3).

## B26 — (fitur) Modul Katalog Menu & Kategori

- **Gejala:** `MenuLookupPort` masih dilayani `MenuLookupFallback` yang selalu `null` → kasir tak bisa menjual menu apa pun; barang masuk/opname tak punya master item.
- **Perbaikan:** ✅
  - Migrasi `V6__CreateKatalog.sql`: tabel `kategori_menu` & `menu` (soft delete `is_active`, `stok_minimum`, FK `ON DELETE RESTRICT`, CHECK satuan `PCS/PORSI/BOTOL`).
  - Entity `KategoriMenu`, `Menu` (`Persistable`, id dari `IdGenerator`) + enum `SatuanMenu`.
  - Repository `KategoriMenuRepository`, `MenuRepository` (semua query **tenant-scoped**).
  - `KatalogService`: CRUD + soft delete; **ubah harga jual → audit `UBAH_HARGA_JUAL`** (PRD §7.1); kategori terpakai tak bisa dinonaktifkan.
  - `MenuLookupKatalogAdapter`: implementasi **nyata** `MenuLookupPort` (menggantikan fallback) → kasir kini dapat snapshot harga/kategori/status aktif.
  - `KatalogController` (`/api/katalog`): 8 endpoint kategori/menu.
  - Tes: `KatalogServiceIT` (7, Testcontainers), `KatalogControllerTest` (3).
- **Belajar (`/bug-hunter`):** dua bean `@Primary` untuk `MenuLookupPort` (adapter + fake test) menyebabkan `NoUniqueBeanDefinitionException`. Solusi: adapter **tanpa `@Primary`** (di produksi hanya satu bean); fake test tetap `@Primary` sehingga menang. `@ConditionalOnMissingBean` pada `@Service` component-scan **tidak andal** — hindari.

## B27 — (fitur) Rate limit Redis (SECURITY.md §7)

- **Gejala:** Redis terpasang tapi **belum dipakai** (dead config, B23) → tidak ada proteksi banjir request / brute force.
- **Perbaikan:** ✅
  - `RateLimitProperties` (`kantin.rate-limit.*`) — saklar, jendela, batas per kategori, mode gagal.
  - `RateLimiterRedis` — fixed-window **atomik via Lua** (INCR+EXPIRE), kunci `rl:{kategori}:{identitas}`.
  - `RateLimitFilter` — kategori dari path; **429** + `Retry-After` + `X-RateLimit-Limit`; identitas `sekolahId:userId` atau IP.
  - `CommonResponse.tooManyRequests` + `ResponseCode.TOO_MANY_REQUESTS`.
  - Terdaftar di chain **sebelum** JWT filter (tolak banjir sebelum verifikasi kripto mahal).
  - Tes: `RateLimiterRedisTest` (6), `RateLimitFilterTest` (6).
- **Keputusan desain — Gagal-terbuka default:** Redis mati ⇒ request tetap dilayani. Alasannya: melumpuhkan seluruh transaksi kantin karena infra cache rusak lebih merugikan daripada melewatkan sebagian limit. Bisa diubah ke gagal-tertutup via `KANTIN_RATE_LIMIT_FAIL_CLOSED=true` bila kebijakan menuntut.
- **Belajar (`/bug-hunter`):** hitung pakai `INCR` + `EXPIRE` **harus atomik** (Lua) — bila dipisah, request paralel bisa lolos tanpa TTL → kunci bocor permanen.
- ⚠️ **DILARANG** memakai Redis untuk cache status blokir kartu (PRD §11.11) — tetap diperiksa di DB setiap tap.

## B28 — (fitur) Cabut token / blacklist Redis (SECURITY.md §7)

- **Gejala:** token yang dikelola platform tidak bisa dicabut sebelum kedaluwarsa — akun dinonaktifkan / token bocor tetap bisa dipakai sampai `exp`.
- **Perbaikan:** ✅
  - `TokenBlacklistPort` + `TokenBlacklistRedis` — kunci `bl:<sha256(token)>`, TTL = sisa umur token.
  - `SidikJari` — SHA-256 heksadesimal (token mentah **tidak** disimpan di Redis).
  - `JwtAuthTokenFilter` menolak token tercabut (401) **setelah** signature valid.
  - `AuthController.cabut` — `POST /api/auth/cabut` (`@PerluPeran` ADMIN_SEKOLAH/TU_SEKOLAH).
  - Tes: `SidikJariTest` (4), `TokenBlacklistRedisTest` (7), `AuthControllerTest` (4).
- **Konteks penting (ADR-0002):** kantin-be tidak punya login/logout sendiri; endpoint `/cabut` untuk mencabut token yang **dikelola platform** (akun nonaktif, token bocor, sesi dipaksa berakhir).
- **Gagal-terbuka:** Redis mati ⇒ token dianggap belum dicabut. Konsisten dengan kebijakan rate limit (B27).
- **Belajar (`/bug-hunter`):** (1) simpan **hash**, bukan token mentah — bila Redis bocor, penyerang tak langsung dapat token yang bisa dipakai. (2) Periksa blacklist **setelah** verifikasi signature, agar token palsu tidak menghabiskan query Redis.

## B29 — (audit) Dokumen arsitektur basi vs kondisi kode

- **Gejala:** audit menyeluruh menemukan **tidak ada bug kode baru**, tetapi **dokumen/ADR tertinggal** dari kenyataan — berisiko menyesatkan tim (manusia & agen AI).
- **Rincian yang diperbaiki:** ✅
  1. **ADR-0001, 0002, 0003 masih "Diusulkan"** padahal sudah diimplementasi & teruji → diubah jadi **"Diterima"** dengan bukti implementasi.
  2. **`OPEN-QUESTIONS.md` Q9 & Q12 masih 🟡** padahal sudah diputuskan (Java 25; locking pessimistic ADR-0003) → **🟢**.
  3. **`API-ENDPOINTS.md` §6.5** masih menulis "rate limit & blacklist token belum aktif" → **sudah aktif** (B27 & B28).
- **Hasil audit kode (bersih):** tidak ada TODO/FIXME; semua request DTO `@Valid`; semua 11 repository tenant-scoped; indeks DB lengkap untuk query panas; `ddl-auto=none` + `open-in-view=false`; tanpa rahasia yang ditulis langsung di kode; `VoidService` memvalidasi tenant + status sesi + audit (diperiksa manual).
- **Catatan:** `SesiKasirService.tutupSesi` **tidak** mengubah status transaksi individual — "mengunci" ditegakkan lewat status **sesi** (`VoidService` menolak void bila sesi tidak terbuka). Javadoc diringkas agar tidak menyesatkan.
- **Pelajaran:** dokumentasi adalah bagian dari DoD. Setiap commit fitur **wajib** memperbarui ADR/OPEN-QUESTIONS/API-ENDPOINTS sekaligus — bukan menyusul.

## B30 — (fitur) Penjadwal auto-tutup sesi kasir (PRD §6.4)

- **Gejala:** `SesiKasirService.tutupOtomatis()` sudah ada & teruji, tetapi **tidak ada `@Scheduled`** yang memanggilnya — sesi kasir yang lupa ditutup bisa tertinggal `TERBUKA` selamanya (total bersih tak terkunci, Buku Kas tak lengkap).
- **Perbaikan:** ✅
  - `SesiKasirScheduler` (`@Scheduled` cron `0 59 23 * * *`, zona kantin) — aktif via `@EnableScheduling`.
  - `SesiKasirService.tutupOtomatisLintasTenant()` — proses **semua sekolah** secara terpisah (satu tenant gagal ≠ menggagalkan yang lain).
  - Repository: `daftarSekolahIdDenganStatus`, `findBySekolahIdAndStatusAndTanggalBefore`.
  - Bisa dimatikan: `kantin.scheduler.sesi.enabled=false` (test/dev).
  - Tes: `SesiKasirSchedulerTest` (2), skenario IT tertinggal (1) di `SesiKasirServiceIT`.
- **Desain kunci — hanya tutup sesi bertanggal `< hari ini`:** aman bila penjadwal tergeser/terlambat; sesi yang baru dibuka lewat tengah malam tidak ikut tertutup keliru. Idempoten.
- **Catatan multi-tenant:** kantin-be tidak menyimpan tabel `sekolah` (milik admin-be) — daftar tenant diturunkan dari `SELECT DISTINCT sekolah_id` pada `sesi_kasir`.

## B31 — (perbaikan FE) `stokBerjalan` di katalog & endpoint unggah berkas

- **Gejala (dilaporkan FE):**
  1. Tabel katalog menu perlu menampilkan **total stok berjalan** per item, tetapi `GET /api/katalog/menu` hanya mengirim `stokMinimum`. Memanggil `GET /api/stok/{menuId}` per item = **N+1 query** (lambat).
  2. Form buat menu butuh **unggah foto**, tetapi belum ada endpoint upload (`API-ENDPOINTS.md §6.4` lama).
- **Perbaikan:** ✅
  1. **`stokBerjalan` pada `MenuResponse`.** Field baru `int stokBerjalan` diisi dari `stok_cache` lewat **satu query batch** `StokCacheRepository.findBySekolahIdAndMenuIdIn(sekolahId, menuIds)` (tenant-scoped) — bukan per-item. `KatalogService.stokBerjalan(sekolahId, menuIds)` mengembalikan peta `menuId → stok`; controller memakai `getOrDefault(id, 0)`. `GET /api/katalog/menu/{id}` juga menyertakan `stokBerjalan` (satu menu).
  2. **Endpoint unggah** `POST /api/storage/upload` (`multipart/form-data`, field `file`, `folder` opsional) → mengembalikan `{ path, url, namaAsli, ukuran }`; FE menyimpan `url`/`path` ke `fotoUrl` pada `MenuRequest`. Plus `GET /api/storage/file?path=` untuk menampilkan (bila URL publik belum diset).
- **Keamanan (B19, PRD §11.4):** prefix objek `sekolah-<id>/` dibentuk **server-side** dari tenant token (bukan input klien); `folder` dibatasi allowlist (`menu`/`nota`/`kartu-tamu`/`lain`); berkas sekolah lain ⇒ **404** (`NotFoundEntity`), bukan 403. Error validasi ekstensi → **400**; error infra MinIO → pesan generik (detail hanya di log server).
- **Konfigurasi:** `minio.url-final` (opsional) menjadi basis URL publik; bila kosong, `url` = `path`.
- **Tes:** `StorageServiceTest` (9), `StorageControllerTest` (1), `KatalogControllerTest` (+3), `KatalogServiceIT` (+2).
- **Catatan:** tak ada migrasi Flyway baru — `stok_cache` sudah ada (V3) dan `menu.foto_url` sudah ada (V6).

## B32 — (fitur) Barang masuk pembalik + riwayat stok

- **Gejala (dilaporkan tim/FE):** barang masuk yang **salah input** tak bisa dikoreksi. Belum ada endpoint pembalik (PRD §7.2) padahal enum `JenisMutasiStok.BARANG_MASUK_PEMBALIK` sudah ada sejak awal. FE juga tak punya cara melihat daftar restock sebelum memilih baris yang dibatalkan (hanya ada `GET /api/stok/{menuId}` & `menipis`).
- **Perbaikan:** ✅
  - **Migrasi `V8__MutasiStokPembalik.sql`** — tambah `mutasi_stok.harga_beli_satuan` (harga beli/unit saat `BARANG_MASUK`, dasar hitung HPP saat dibalik) & `mutasi_stok.mutasi_asal_id` (menunjuk baris asal untuk `BARANG_MASUK_PEMBALIK`), plus indeks `idx_mutasi_stok_asal` & UNIQUE parsial `uq_mutasi_stok_pembalik_referensi` (idempotency bukti pembalik). **Tak ada UPDATE/DELETE** — tetap append-only.
  - `HppService.hitungRataRataSetelahPembalik(...)` — kebalikan rata-rata tertimbang: `(stok×HPP − qty×hargaBeliAsal) ÷ (stok−qty)`, dijepit ke 0.
  - `LedgerStokService.pembalikBarangMasuk(...)` — validasi (wajib alasan & bukti; baris harus `BARANG_MASUK`; qty ≤ sisa belum dibalik; stok cukup), catat mutasi `KELUAR/BARANG_MASUK_PEMBALIK` + audit `BARANG_MASUK_PEMBALIK`. Idempoten lewat `referensiId`.
  - `POST /api/stok/barang-masuk-pembalik` (`BarangMasukPembalikRequest`: `mutasiId`, `qty?`, `alasan`, `referensiId`).
  - `GET /api/stok/riwayat` — riwayat mutasi berhalaman (filter `menuId`/`jenis`/`dari`/`sampai`); tiap `BARANG_MASUK` menyertakan `sudahDibalik`/`sisaDapatDibalik`/`dapatDibalik` (dihitung **batch**, hindari N+1) agar FE tahu mana yang masih bisa dibatalkan.
  - DTO `BarangMasukPembalikRequest`, `RiwayatStokItem`, `HalamanResponse<T>`.
  - Tes: `HppServiceTest` (+5), `LedgerStokServiceIT` (+6, Testcontainers), `StokControllerTest` (+3).
- **Keputusan desain — koreksi = mutasi pembalik, bukan edit/hapus (PRD §7.2, §11.1).** Baris asal tetap utuh; jejak koreksi ada di baris baru (`mutasi_asal_id`). Bila stok saat ini < qty yang dibalik (sebagian sudah terjual) ⇒ **409** arahkan ke opname — bukan memaksa stok minus.
- **Catatan:** harga beli asal kini disimpan pada `BARANG_MASUK`; untuk baris lama (pra-V8) yang `harga_beli_satuan` null, HPP pembalik memakai `hpp_snapshot` sebagai fallback (aproksimasi).

## B33 — (audit keamanan) Idempotency tak tenant-scoped + barang masuk tak idempoten + rate-limit bisa di-spoof

- **Konteks:** audit keamanan terarah (bug-hunter `/security`). Empat cacat nyata ditemukan dan **direproduksi dengan uji gagal lebih dulu**, lalu diperbaiki. Semua punya uji regresi.
- **Cacat & perbaikan:**
  1. **Barang masuk TIDAK idempoten (kontrak dilanggar).** `BarangMasukRequest.referensiId` didokumentasikan sebagai idempotency key ("input ulang tidak menggandakan stok") tetapi `LedgerStokService.masukBarang` tak punya kunci unik maupun jalur replay → retry jaringan **menggandakan stok & nilai persediaan**. Perbaikan: migrasi **`V9`** UNIQUE parsial `uq_mutasi_stok_barang_masuk_referensi (sekolah_id, referensi_id, menu_id) WHERE jenis='BARANG_MASUK'` + jalur replay di service. (Bukti: `AuditKeamananStokIT.barangMasukHarusIdempoten` — 2 baris sebelum, 1 sesudah.)
  2. **Idempotency saldo & transaksi GLOBAL, bukan per-sekolah (bocor lintas-tenant).** `saldo_ledger.idempotency_key` UNIQUE global + `findByIdempotencyKey` tanpa `sekolah_id`; nomor bukti top-up (`TU-2026-0001`) **berulang tiap sekolah** → top-up sekolah B tertelan sebagai "replay" milik sekolah A: **saldo B tidak bertambah** dan respons B **membocorkan saldo A** (PRD §11.4). Perbaikan: migrasi **`V10`** UNIQUE `(sekolah_id, idempotency_key)`; lookup replay saldo (`LedgerSaldoService`) & tap (`TapService`) jadi tenant-scoped (`findBySekolahIdAndIdempotencyKey`); varian global di-`@Deprecated`. (Bukti: `AuditKeamananSaldoIT` — gagal sebelum, hijau sesudah.)
  3. **Barang masuk/opname ke menu tak dikenal membuat "stok hantu".** `masukBarang` tak memverifikasi menu milik tenant → `POST /api/stok/barang-masuk` dengan `menuId` sembarang menulis baris `stok_cache` untuk menu yang tak ada. Perbaikan: guard `pastikanMenuMilikSekolah` di `StokOperasiService` (404, bukan 403). (Bukti: `AuditKeamananStokIT.barangMasukMenuTidakDikenal`.)
  4. **Rate limit bisa dilewati (XFF spoof).** `RateLimitFilter.alamatIp` memakai entri **paling kiri** `X-Forwarded-For` (dikendalikan klien) sebagai kunci → penyerang memutar XFF tiap request untuk ember baru → limit terlewati di endpoint publik. Perbaikan: XFF hanya dipercaya bila `remoteAddr` ada di `kantin.rate-limit.trusted-proxies` (default **kosong** = jangan percaya XFF); ambil entri **paling kanan** dari proxy tepercaya. (Bukti: `AuditRateLimitSpoofTest` — `ip:1.2.3.4` palsu sebelum, `ip:10.0.0.9` asli sesudah.)
- **Catatan positif (bukan bug):** pembalik sudah aman karena UNIQUE `uq_mutasi_stok_pembalik_referensi` mencegah dobel saat balapan (loser dapat 409, bukan stok dobel). `saldo_cache`/`stok_cache` berkunci `(subjek_tipe, subjek_id)`/`menu_id` **memang benar** — `subjekId`/`menuId` global unik (lihat `IsolasiTenantLockIT` B17).
- **Uji baru:** `AuditKeamananStokIT` (3), `AuditKeamananSaldoIT` (1), `AuditRateLimitSpoofTest` (1), `PeranAspectTest` (4 — RBAC sebelumnya **tak teruji**). Total **92 unit + 71 IT hijau**.

## B34 — (audit keamanan) Endpoint webhook `permitAll` tanpa verifikasi signature

> ⚠️ **CATATAN HISTORIS — sudah tidak berlaku.** Seluruh jalur webhook masuk
> (`/api/webhook/**`, `WebhookController`, `WebhookSignatureFilter`,
> `WebhookProperties`, `KANTIN_WEBHOOK_*`, tabel `webhook_event`) **dihapus di
> skema v2** (issue #489). Entri ini dipertahankan sebagai catatan pelajaran;
> kelas & tes yang disebut di bawah **tidak ada lagi** di kode. Keadaan terkini:
> `architecture/SECURITY.md` §5.1 dan `architecture/INTEGRATIONS.md` §5.

- **Konteks:** `WebSecurityConfig` membuka `/api/webhook/**` dengan `permitAll` (agar SKOOLIA bisa memanggil tanpa token user), tetapi **belum ada** controller yang menanganinya. Celah ini menjadi **nyata** begitu webhook diimplementasikan: `permitAll` berarti tanpa autentikasi apa pun, sehingga siapa pun bisa memalsukan event (mis. memalsukan pembayaran/saldo). PR #6 (B33) menyisakan temuan ini sebagai pekerjaan lanjutan.
- **Perbaikan (gagal-tertutup, berlapis):**
  1. **Verifikasi HMAC-SHA256 wajib.** `WebhookSignatureFilter` menolak setiap request `/api/webhook/**` tanpa tanda tangan sah. Skema: `signature = hex(HMAC-SHA256(rahasia, timestamp + "." + badan_mentah))` — timestamp ikut ditandatangani agar tak bisa digeser. Perbandingan **konstan-waktu** (`MessageDigest.isEqual`) untuk mencegah timing attack.
  2. **Rahasia dari environment, bukan ditulis langsung di kode.** `kantin.webhook.secret` ← `KANTIN_WEBHOOK_SECRET`. Bila **kosong**, endpoint menjawab **503** (bukan terbuka) — lupa konfigurasi tidak pernah membuka celah.
  3. **Anti-replay.** Header `X-Webhook-Timestamp` (epoch detik) wajib dalam jendela `±kantin.webhook.tolerance-seconds` (default 300 dtk) → di luar itu **401** walau signature sah.
  4. **Allowlist IP opsional.** `kantin.webhook.allowed-ips` (IP/CIDR) → di luar daftar **403**. XFF hanya dipercaya dari proxy tepercaya (`kantin.webhook.trusted-proxies`) — pola anti-spoof sama dengan B33.
  5. **Idempotency per event id.** Migrasi **`V12`** tabel `webhook_event` + UNIQUE `(sumber, event_id)`. Retry event yang sama → **tidak diproses ulang** (dijawab sebagai `replay=true`); event id sama dengan isi permintaan berbeda → **409**. Tabel append-only (trigger `tolak_perubahan_ledger`).
  6. **Batas ukuran badan** (`kantin.webhook.max-body-bytes`, default 1 MiB) → lewat batas **413** (mencegah HMAC atas badan raksasa).
- **Perluasan kontrak:** handler event (top-up online Q4, sinkronisasi kartu Q7) masuk lewat port `WebhookHandlerPort`; belum ada implementasi → event dicatat `DIABAIKAN` (pipa keamanan tak terblokir menunggu kontrak).
- **Uji:** `WebhookSignatureVerifierTest` (8), `WebhookSignatureFilterTest` (9 — signature salah ⇒ 401, replay ⇒ 401, rahasia kosong ⇒ 503, IP luar allowlist ⇒ 403), `TandaTanganWebhookTest` (4), `IpAllowlistTest` (6), `WebhookControllerTest` (3), `WebhookServiceIT` (5 — Testcontainers: retry ⇒ handler dipanggil **sekali**, isi permintaan beda ⇒ 409, jurnal append-only). Semua GAGAL dulu (repro) / kini hijau.
- **Catatan:** `FilterRegistrationBean.setEnabled(false)` mencegah filter ber-`@Component` didaftarkan **dua kali** (rantai servlet + rantai Security) — kelas masalah urutan ganda yang sama dengan B33.

## B35 — (audit integrasi Q1) Token staf admin-be ditolak & `user_id` terbaca `"42.0"`

- **Konteks:** menindaklanjuti Q1 (#14) — kompatibilitas token staf dari admin-be. Repo `admin-be` ada di lokal (`skoolia/admin-be`, GitLab), jadi format klaim dibaca **langsung dari sumber** (`JwtUtils.buildToken()`), bukan ditebak. Dua bug integrasi ditemukan dan **direproduksi dengan uji gagal lebih dulu** (`KompatibilitasTokenStafAdminTest`).
- **Cacat & perbaikan:**
  1. **Klaim `iss` absen → token staf yang SAH ditolak.** admin-be menerbitkan `sub`/`typ`/`user_id`/`nama`/`role`/`sekolah_id` tetapi **tidak** menyetel `iss`. Kantin-be memakai `requireIssuer("skoolia-admin")` (default `jwt.verify-issuer=true`) → jjwt melempar `MissingClaimException: Missing 'iss' claim`. Artinya **semua** token staf ditolak 401 di staging meski signature benar. Perbaikan (`KantinJwtDecoder.verifikasi`): `iss` **salah** tetap DITOLAK, tetapi `iss` **absen** DITERIMA + peringatan log. Pemisahan issuer sejati tetap ditegakkan **public key berbeda per sumber** (token mobile-be tak lolos verifikasi tanda tangan dengan kunci admin-be), jadi keamanan tidak melemah. (Bukti: `tokenTanpaIssuerDiterimaSetelahPerbaikan` + kontrol `tokenIssuerSalahDitolak` & `tandaTanganSalahDitolak`.)
  2. **`user_id` numerik terbaca `"42.0"` → `aktorIdWajib()` gagal.** jjwt-gson mendeserialisasi angka JSON apa pun menjadi `Double`; klaim `user_id`=`42` (Long di admin-be) terbaca `42.0`, sehingga `String.valueOf` → `"42.0"` dan `Long.valueOf("42.0")` melempar `NumberFormatException`. Dampak: **seluruh endpoint tulis** (saldo, kartu tamu, katalog) error dengan token staf yang sah. Perbaikan (`KlaimResolver.stringDari`): angka integral dinormalkan ke bentuk tanpa pecahan (`"42"`). (Bukti: `userIdNumerikTerbacaSebagaiLong` → `aktorIdWajib()==42L`.)
- **Temuan dokumentasi:** javadoc `IdentitasKantin` masih menyatakan "token admin-be tidak membawa `sekolah_id`/`role`" — **usang** (admin-be sekarang mengeluarkannya). Diperbarui.
- **Belum selesai (masih terblokir):** **public key RS256 masih temporary** (`.env.jwt-temporary` admin-be + `application-local.properties` kantin-be). Format klaim ✅ terjawab; lokasi key produksi ⏳ masih menunggu admin-be. Q1 → 🟡 **SEBAGIAN TERJAWAB**.
- **Uji baru:** `KompatibilitasTokenStafAdminTest` (5).


## B36 — (audit keamanan #13) Filter keamanan terdaftar DUA KALI (auto-register + addFilterBefore)

- **Konteks:** menindaklanjuti issue #13 (turunan B33). `RateLimitFilter` & `JwtAuthTokenFilter` adalah `@Component` → Spring Boot **auto-register** keduanya ke rantai filter servlet, **dan** `WebSecurityConfig` mendaftarkannya lagi lewat `http.addFilterBefore(...)`. Reproduksi dibuat lebih dulu (`FilterGandaIT`, gagal sebelum perbaikan).
- **Cacat:** filter keamanan terdaftar **dua kali** per request. Gejala yang didokumentasikan issue (kuota rate-limit terpotong separuh) **TIDAK tereproduksi** pada kondisi sekarang — karena keduanya `OncePerRequestFilter`, eksekusi ke-2 di-dedup oleh servlet container (`PERIKSA-DIPANGGIL=1` baik sebelum maupun sesudah). Jadi ini **cacat laten/rapuh**, bukan kerusakan aktif: registrasi ganda adalah jaminan tak-terjaga yang akan menimbulkan eksekusi ganda begitu filter diganti `Filter` biasa, dedup dilepas, atau ada `RequestDispatcher.forward`/`ERROR` dispatch. Tetap harus dibereskan agar perilaku filter **tidak bergantung** pada dedup internal Spring.
- **Perbaikan:** `WebSecurityConfig` menambah dua `FilterRegistrationBean` dengan `setEnabled(false)` untuk `RateLimitFilter` & `JwtAuthTokenFilter` → auto-registrasi servlet container dimatikan; keduanya hanya hidup di `SecurityFilterChain`. (Bukti: `FilterGandaIT.filterTidakTerdaftarDiServletContainer` — `jwtAuthTokenFilter` & `rateLimitFilter` **hilang** dari `ServletContext.getFilterRegistrations()` sesudah perbaikan; `satuRequestSatuKuota` → `periksa` dipanggil **tepat 1×**; `filterMasihAktif` → `/api/auth/me` tanpa token tetap **401**, memastikan perbaikan tidak melumpuhkan filter.)
- **Uji baru:** `FilterGandaIT` (3 — IT, butuh Docker). Total **99 unit + 85 IT hijau**.

## B37 — (audit RBAC) Peran `PETUGAS_KANTIN` dipetakan ke `PENGELOLA_KANTIN` (eskalasi hak)


- **Konteks:** ditemukan saat membangun **harness JWT dummy** (#14/#15). Saat menguji token dummy berperan `PETUGAS_KANTIN`, `KlaimResolver.petakanPeran` mengembalikan `PENGELOLA_KANTIN` — bukan `PETUGAS_KANTIN`.
- **Gejala:** `KlaimResolver.petakanPeran` memeriksa cabang generik `r.contains("KANTIN")` **sebelum** cabang spesifik `r.contains("PETUGAS")`. Karena `"PETUGAS_KANTIN"` mengandung `"KANTIN"`, ia tertangkap lebih dulu → dipetakan ke `PENGELOLA_KANTIN`.
- **Dampak:** `PENGELOLA_KANTIN` punya hak lebih tinggi daripada `PETUGAS_KANTIN` (katalog, stok, HPP, laporan). Kasir ber-token `PETUGAS_KANTIN` akan **mendapat hak pengelola** — **eskalasi hak istimewa** (melanggar PRD §11.5). Bug **laten**: admin-be saat ini belum punya role bernama mengandung "KANTIN" (role-nya `ADMIN`/`TU`/`BENDAHARA`/`KEPSEK`/`GURU`/dll.), jadi baru aktif begitu role kantin ditambahkan.
- **Perbaikan:** pindahkan cek `contains("PETUGAS")`/`contains("KASIR")` ke **atas** cek generik `contains("KANTIN")`; sisa urutan dipertahankan agar perilaku peran lain tak berubah.
- **Bukti:** `KlaimResolverPeranTest` — `PETUGAS_KANTIN → PETUGAS_KANTIN` (sebelumnya `PENGELOLA_KANTIN`) + 18 kasus pemetaan peran lain. Pemetaan peran **sebelumnya tak teruji**; uji ini jadi guard regresi.
- **Catatan positif:** pemisahan peran lain sudah benar (`ADMIN`→`ADMIN_SEKOLAH`, `TU`/`BENDAHARA`→`TU_SEKOLAH`, `ORANG_TUA`/`ORTU`→`ORANG_TUA`, tak dikenal→`TIDAK_DIKENAL` gagal-tertutup).



## B38 — (bug laporan #41) `stok_cache.stok_minimum` tidak pernah disinkron dari katalog → penanda "stok menipis" selalu salah

- **Konteks:** ditemukan saat menulis `LaporanServiceIT` untuk modul laporan (#41, PRD §9.5). Uji `laporanStok` mengharapkan menu dengan stok 1 (min 2) ditandai **menipis**, tetapi hasilnya `false`.
- **Gejala:** `stok_cache.stok_minimum` **selalu 0** — tidak ada kode yang menyalin `menu.stok_minimum` ke `stok_cache` saat katalog dibuat/diubah. Akibatnya `stok <= stokMinimum` nyaris tak pernah benar (hanya saat stok 0).
- **Dampak:** laporan stok "menipis" (PRD §9.5) dan **peringatan stok minimum** (PRD §7.1) tidak pernah menyala untuk stok > 0 → pengelola tak diberi tahu saat persediaan hampir habis. Bukan hanya laporan: fitur notifikasi stok menipis apa pun yang membaca `stok_cache.stok_minimum` ikut salah.
- **Perbaikan (sisi laporan):** `LaporanService.laporanStok` mengambil `stok_minimum` dari **katalog `menu`** (sumber kebenaran PRD §7.1), bukan dari `stok_cache`. Sekaligus mengisi `kategoriId` dari menu.
- **Perbaikan lanjutan yang disarankan (di luar #41):** sinkronkan `menu.stok_minimum` → `stok_cache.stok_minimum` saat menu dibuat/diubah (atau jadikan `stok_cache` tanpa kolom itu dan baca dari katalog di semua pemakaian), agar fitur peringatan stok lain konsisten. Perlu keputusan apakah `stok_minimum` memang milik katalog (ya, PRD §7.1) — bila ya, `stok_cache.stok_minimum` adalah kolom **redundan** yang layak dihapus.
- **✅ Keputusan #196 (OPSI 2):** `stok_cache.stok_minimum` **dipertahankan** agar `GET /api/stok/menipis` & `GET /api/stok/{menuId}` tetap membaca **satu** tabel (jalur baca cepat), tetapi konsistensinya kini dijamin **trigger DB** `trg_menu_sinkron_stok_minimum` pada tabel `menu` (`AFTER INSERT OR UPDATE OF stok_minimum`, migrasi `V23__TriggerSinkronStokMinimum.sql`). Trigger berlaku untuk **semua** jalur tulis — service, seed, migrasi, `UPDATE` SQL langsung, update massal — sehingga tidak lagi bergantung pada disiplin pemanggil (akar bug #113 terulang). **Opsi 1** (hapus kolom + join ke `menu`) ditolak: menambah join pada jalur baca dan memerlukan migrasi destruktif tanpa manfaat tambahan.
- **Bukti regresi #196:** `StokMinimumSinkronIT` (5) menulis lewat **SQL langsung** (mem-bypass service) — **gagal bila trigger tidak ada**; `KatalogServiceIT` #113 (2) tetap lulus semata-mata karena trigger. `StokCacheRepository.sinkronStokMinimum` **dihapus** (dead code) karena tak lagi diperlukan.
- **Bukti:** `LaporanServiceIT.laporanStok` — menu stok 1 (min 2) → `menipis=true`; `hanyaMenipis=true` hanya mengembalikan menu tersebut.


## B39 — (RBAC #123) Peran Kepsek dipetakan ke `ADMIN_SEKOLAH` → eskalasi hak (CRUD bocor ke kepala sekolah)

- **Konteks:** issue #123 (PRD §9.5/§9.6). PRD §9.5 hanya memberi **Kepala Sekolah (Kepsek)** hak **baca** sebagian laporan; §9.6 menaruh "Kantin – Pengaturan & Titik Kasir → **Admin (CRUD)**". `AktorKantin` tidak punya peran `KEPSEK` tersendiri.
- **Gejala:** `KlaimResolver.petakanPeran` baris lama `if (r.contains("ADMIN") || r.contains("KEPSEK") || r.contains("KEPALA_SEKOLAH")) return ADMIN_SEKOLAH;` — peran kepsek **dilebur** ke `ADMIN_SEKOLAH`.
- **Dampak:** kepala sekolah **mewarisi hak CRUD** admin: ubah pengaturan kantin & titik kasir (§9.6), blokir/limit kartu, ubah kebijakan, bahkan cabut token — **eskalasi hak** (melanggar least-privilege & PRD §11.5). `LaporanController` juga mencatat keterbatasan ini (kepsek belum dipetakan → laporan dibuka untuk peran back-office).
- **Perbaikan:** tambah `AktorKantin.KEPSEK`; cek `KEPSEK`/`KEPALA_SEKOLAH` **sebelum** cabang generik `contains("ADMIN")` → kembali ke `KEPSEK`. Terapkan **read-only**:
  - `@PerluPeran` laporan §9.5 yang menyebut kepsek (penjualan/laba kotor, saldo mengendap, rekonsiliasi, kerugian stok) menyertakan `KEPSEK`; laporan **stok** tetap tanpa kepsek (§9.5 hanya Pengelola & Bendahara).
  - `GET /api/laporan/ekspor` menegakkan batas per jenis → kepsek meminta `STOK`/`BARANG_MASUK` = **403**.
  - `GET /api/saldo/refund/kandidat` (§9.6 "Refund & Koreksi — Kepsek read") menyertakan `KEPSEK`; endpoint tulis refund/pindah tetap tanpa kepsek.
  - Seluruh endpoint tulis pengaturan/titik kasir/kebijakan/kontrol kartu/cabut token **tetap** tanpa `KEPSEK`.
- **Keputusan arsitektur:** ADR-0012.
- **Bukti:** `RbacKepsekGuardTest` (9) — pemetaan peran, kepsek → 403 pada aksi `@PerluPeran(ADMIN_SEKOLAH)`, anotasi endpoint tulis tak memuat `KEPSEK`, laporan berhak memuat `KEPSEK`, ekspor per-jenis menolak kepsek; `KlaimResolverPeranTest` diperluas (`KEPSEK`/`KEPALA_SEKOLAH` → `KEPSEK`).
- **Catatan untuk FE:** `KonteksResponse.peran` untuk token kepsek kini bernilai `KEPSEK` (bukan `ADMIN_SEKOLAH`).


## B40 — (performa #180) Cold-start 100 tap/dtk melanggar SLO karena antrean kolam koneksi Hikari

- **Konteks:** SLO PRD §12 no.8 (p95 tap ≤ 1 dtk). Uji beban nightly semula hanya mengukur **steady state** (ada warmup 30 dtk), sehingga temuan cold-start dari #172 belum punya gerbang tersendiri.
- **Gejala:** 100 tap/dtk pada **JVM baru boot tanpa warmup** → p95 klien 1 163–1 398 ms, dan **5,74 %** permintaan >1 dtk **di sisi server** (`kantin_tap_duration_seconds` → `lulus_slo=false`).
- **Diagnosa:** CPU proses hanya 17 %, total jeda GC 0,1 dtk, throughput tetap 99,3 tap/dtk → **bukan** CPU/JIT. `hikaricp_connections_acquire_seconds_sum` = **1 327 dtk** dari total 1 522 dtk durasi tap (**87 %**); satu tap mengambil koneksi Hikari **~3×**; saat hangat tunggu itu hanya **0,09 ms**. Jadi tail = **antrean kolam koneksi** (rho → 1 ketika transaksi cold lebih lama).
- **Perbaikan:** `spring.datasource.hikari.maximum-pool-size=30` (`KANTIN_DB_POOL_MAX`), `server.tomcat.threads.min-spare=100` (`KANTIN_TOMCAT_MIN_SPARE`), opsi JVM `-Xms=-Xmx -XX:+AlwaysPreTouch` di workflow, serta input dispatch `warmup=false` agar skenario cold-start dapat diukur eksplisit.
- **Bukti:** 4 run cold-start — `38536059471` (kolam 10) p95 1 167 ms; `38536969811` (kolam 30) **689 ms**; `38537759753` & `38538444320` (kolam 30, konfigurasi **sama**) 2 446 / 2 366 ms; SHA lama diulang 1 708 ms. Rincian di `docs/uji-beban-tap.md` §5.3.
- **Kesimpulan:** penyebab terkonfirmasi (antrean kolam; 1 tap = 3× ambil koneksi) dan mitigasi sudah dipasang, tetapi **cold-start tidak stabil di runner bersama** (p95 689–2 446 ms dengan konfigurasi sama) → tidak layak dijadikan gerbang mutlak dari satu run.
- **Sisa (SELESAI):** kurangi **3 → 1 pengambilan koneksi per tap** — kedua pra-cek idempotency kini dijalankan **di dalam** transaksi utama (`TapService.jalankanTap`), memangkas permintaan kolam ~66 % dan menyentuh penyebab langsung. Diverifikasi uji regresi `TapKoneksiPerTapIT` (metrik `hikaricp.connections.acquire` = 1 per tap) + seluruh `TapServiceIT`/`DemoE2EIT` tetap hijau.

## Ringkasan untuk tim

Saat menyalin kode dari `admin-be`, **selalu periksa**:
1. Spring Boot 4: nama starter berubah (`-aop` → `-aspectj`).
2. Jackson 3 (`tools.jackson`), bukan `com.fasterxml`.
3. Kembalikan **HTTP status** yang benar di `CommonResponse`, bukan selalu `ok()`.
4. Bersihkan `ThreadLocal` (tenant) di `finally`.
