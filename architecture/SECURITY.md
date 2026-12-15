# 🔐 SECURITY.md — Autentikasi & Otorisasi `kantin-be`

> Sumber tunggal cara kerja keamanan. Baca bersama `INTEGRATIONS.md` &
> `ADR-0002-jwt-rs256-tanpa-login-sendiri.md`.

---

## 1. Prinsip

1. **Tanpa login sendiri** (ADR-0002). `kantin-be` tidak punya `/login`,
   `/refresh`, `/logout`, tabel user, atau password. Identitas **hanya** dari
   JWT yang diterbitkan `admin-be` (staf) & `mobile-be` (ortu).
2. **Gagal-tertutup.** Ragu = tolak. Token tanpa identitas valid → 401.
   Peran tak dikenal → `TIDAK_DIKENAL` (tak punya hak apa pun).
3. **Keamanan di backend** (PRD §11.5). Menyembunyikan tombol di FE **bukan**
   pengaman. Setiap endpoint wajib dijaga di server.
4. **Tenant terpisah.** Data sekolah lain dijawab **404**, bukan 403
   (PRD §11.4) — agar keberadaan data sekolah lain tidak bocor.

---

## 2. Alur Verifikasi Token

```
Request (Authorization: Bearer <jwt>  atau  Cookie: skoolia-cookies — hanya GET /api/storage/**)
   │
   ▼
JwtAuthTokenFilter  ──►  KantinJwtDecoder
   │                        ├─ coba verify pakai public key ADMIN (RS256)
   │                        └─ gagal? coba public key MOBILE (RS256)
   │
   ├─ token kadaluwarsa / signature salah  → 401
   ├─ token typ=refresh dipakai sebagai access → 401
   │
   ▼
KlaimResolver  ──►  IdentitasKantin { userId, nama, sekolahId, peran, sumber, siswaId }
   │                (toleran nama klaim; normalisasi peran)
   │
   ├─ userId kosong → 401
   │
   ▼
SecurityContext + TenantContext diisi
   │
   ▼
@PerluPeran (RBAC) ──► 403 bila peran tak berhak
   │
   ▼
SekolahGuard ──► 404 bila data milik sekolah lain
   │
   ▼
Controller (tipis) ──► Service (aturan bisnis) ──► DB
```

---

## 3. Kelas Kunci

| Kelas | Peran |
|---|---|
| `config/security/KantinJwtDecoder` | Verifikasi RS256 terhadap 2 issuer (admin & mobile) |
| `security/KlaimResolver` | Petakan klaim JWT → `IdentitasKantin` (toleran nama klaim) |
| `security/IdentitasKantin` | Principal terverifikasi (pengganti `User`) |
| `security/TenantContext` | `ThreadLocal` sekolah pemanggil; **wajib** di-clear |
| `security/SekolahGuard` | Pastikan data milik tenant (404 bila bukan) |
| `security/PerluPeran` + `PeranAspect` | RBAC deklaratif per method |
| `config/internal/InternalSignatureFilter` + `BadanTertampung` | Verifikasi HMAC endpoint internal + anti-replay + allowlist IP (#29) |
| `helper/TandaTanganHmac` | HMAC-SHA256 `timestamp + "." + body` (dipakai filter internal & klien integrasi) |
| `config/security/WebSecurityConfig` | Rantai filter, endpoint publik, CORS |

---

## 4. Peran (AktorKantin)

| Peran | Deskripsi | Hak umum |
|---|---|---|
| `PETUGAS_KANTIN` | Operator titik kasir | Tap, lihat transaksi sendiri |
| `PENGELOLA_KANTIN` | Pengelola menu/stok | Semua petugas + katalog, stok, opname |
| `TU_SEKOLAH` | Tata usaha | Top-up tunai, Buku Kas, laporan |
| `ADMIN_SEKOLAH` | Admin sekolah | Semua + sesi kasir, konfigurasi |
| `ORANG_TUA` | Dari mobile-be | **Hanya baca** saldo/riwayat anak sendiri |
| `TIDAK_DIKENAL` | Fallback | Tidak ada hak |

> ⚠️ Pemetaan string peran SKOOLIA → enum ini di `KlaimResolver.petakanPeran`.
> **Persempit setelah Q1/Q2 terjawab** (saat ini toleran banyak variasi).

---

## 5. Kontrak Endpoint

| Endpoint | Auth | Peran |
|---|---|---|
| `GET /actuator/health` | publik | — |
| `GET /actuator/prometheus` | token (default fail-closed; set `KANTIN_METRICS_PUBLIC=true` untuk membuka scrape tanpa JWT) | — |
| `GET /api/internal/**` | **HMAC-SHA256 + anti-replay** (rahasia terpisah) | — (mesin-ke-mesin) |
| `POST /api/internal/topup-online` | **HMAC-SHA256 + anti-replay** (rahasia terpisah); idempoten per `refId`, tenant-scoped (#496) | — (callback PG/callback-be) |
| `GET /api/auth/me` | token | apa pun yang valid |
| `POST /api/kasir/tap` | token | PETUGAS/PENGELOLA/ADMIN |

### 5.1 Webhook masuk — DIHAPUS di skema v2

`/api/webhook/**` beserta `WebhookController`, `WebhookSignatureFilter`,
`WebhookProperties`, dan konfigurasi `kantin.webhook.*` **sudah dihapus**
(issue #489). Tabel `webhook_event` (V12) ikut hilang karena `V28` membangun ulang
skema v2 tanpa tabel itu. Notifikasi keluar kini lewat `NotifikasiPort`
(`service/integrasi`), dan top-up online **belum punya endpoint** — lihat
`architecture/INTEGRATIONS.md` §5.

Karena endpoint-nya tidak ada, tidak ada rahasia webhook yang perlu diisi di
deploy. Jangan menambahkan kembali `KANTIN_WEBHOOK_*` berdasarkan dokumen lama;
`AktivasiModulFilter` juga tidak lagi mengecualikan jalur webhook.

---

## 6. Status HTTP yang Benar

| Situasi | HTTP | `code` body |
|---|---|---|
| Sukses | 200 | 200 |
| Validasi input | **200** (default; bisa 400 via saklar) | 100 |
| Belum autentikasi | 401 | 401 |
| Tidak berhak (RBAC) | **403** | 403 |
| Data/tenant lain | **404** | 404 |
| Konflik (idempotency, saldo) | **409** | 409 |
| Error server | 500 | 500 |

Lihat `BUGS-DITEMUKAN.md` B6–B8 tentang perbaikan status 403 dari `admin-be`.

**Logging 403 (SEC-06):** penolakan dari method security (`@PerluPeran`) dicatat
`WARN` di `GlobalExceptionHandler` beserta `userId`, `sekolahId`, dan path URI
(tanpa query string). Penolakan di level filter-chain (mis. request tanpa token
ke endpoint terproteksi) ditangani `JwtAuthenticationEntryPoint` sebagai 401 dan
**belum** masuk log yang sama — batasan yang diketahui, kandidat follow-up untuk
deteksi anomali A09.

---

## 7. Yang Belum & Menunggu

- 🔴 **Q1/Q2**: public key RS256 + format klaim JWT (admin & mobile). Decoder
  saat ini **gagal-tertutup** bila key kosong — semua request → 401.
- ✅ **CORS** — sudah diperbaiki (B11): origin eksplisit dari
  `kantin.cors.allowed-origins` (tanpa wildcard saat kredensial aktif). Set
  daftar origin production sebelum rilis.
- ✅ **Rate limit Redis** (B27, SECURITY.md §7) — fixed-window atomik (Lua),
  per kategori: `auth` 20/menit, mutasi non-auth yang sensitif
  (kasir/saldo/stok/katalog/kontrol-kartu/storage) 60/menit, request baca umum (`GET`/`HEAD`,
  termasuk POS) 600/menit, `umum` lainnya
  600/menit. `GET /api/kontrol-kartu/bulk` sengaja tetap `umum` (dipakai layar
  kasir/POS, read-only); biaya kuerinya dibatasi di service — maksimal 100
  `siswaIds` per permintaan. **Gagal-terbuka** default (`kantin.rate-limit.fail-closed=false`):
  Redis mati ⇒ request tetap dilayani agar kantin tidak lumpuh. Balas **429** +
  `Retry-After`, dan setiap respons membawa `X-RateLimit-Limit` (batas kategori)
  + `X-RateLimit-Remaining` (sisa kuota jendela berjalan; `0` saat ditolak).
  Ketiganya diekspos lewat CORS agar bisa dibaca FE (#508).
- ✅ **Cabut token (blacklist Redis)** (B28) — `POST /api/auth/cabut` (admin/TU).
  Token disimpan sebagai SHA-256 (bukan mentah) dengan TTL = sisa umur token.
  Filter menolak token tercabut **setelah** signature valid. **Gagal-terbuka**: Redis
  mati ⇒ token dianggap belum dicabut (gangguan infra tidak melumpuhkan kantin).

> **Fixed window: batas burst & keputusan sliding window (issue #508).** Jendela
> rate limit bersifat **fixed window** (`kantin.rate-limit.window-seconds`, default
> 60 dtk) dan dihitung atomik di Redis (INCR + EXPIRE dalam satu skrip Lua).
> Konsekuensi yang perlu diketahui operator: pada detik peralihan jendela klien
> bisa mengirim hingga **≈2× batas** (sisa jendela lama + jendela baru) — untuk
> `auth` (20/menit) berarti 40 request, untuk mutasi sensitif (60/menit) 120
> request. Keputusan: **tetap fixed window**, tidak pindah ke sliding window/log,
> dengan alasan (1) filter ini jalan di setiap request kasir sehingga biaya
> tambahan harus nol — satu round-trip Redis dan satu skrip; (2) burst sudah
> dikompensasi batas lebih ketat untuk jalur bernilai uang (`/api/internal` ikut
> `sensitif` sejak #496) sementara kontrol utamanya tetap HMAC/JWT; (3) klien
> dapat menghindari burst memakai `X-RateLimit-Remaining` tanpa mengubah
> algoritme server. Bila kelak butuh ketepatan jendela, opsi termurah adalah
> *sliding window counter* (dua jendela berbobot) yang masih satu round-trip.

### 7.1 Keputusan Fail-Open per Jalur (issue #439)

Sesuai keputusan pilot di `docs/checklist-pra-rilis.md §D`, jalur infrastruktur berikut dipertahankan **fail-open** demi ketersediaan layanan kasir, sementara kondisi bypass dipantau lewat metrik `MetrikFailOpen` di `/actuator/prometheus` (aturan alert di `docs/OBSERVABILITY.md §4`):

| Jalur & Komponen | Perilaku Saat Gangguan | Alasan Keputusan | Kontrol Keamanan yang Tetap Aktif | Metrik Observability |
|---|---|---|---|---|
| **Rate limit HTTP** (`RateLimiterRedis`, `RateLimitFilter`) | `fail-closed=false` (default): Redis error / timeout ⇒ permintaan tetap diteruskan | Redis down tidak boleh memblokir seluruh transaksi kasir (checklist §D) | Autentikasi JWT RS256, RBAC `@PerluPeran`, isolasi tenant `SekolahGuard`, validasi bisnis & batasan Hikari pool | `ratelimit_bypass_total{reason="redis_error" \| "disabled"}` |
| **Blacklist token JWT** (`TokenBlacklistRedis`) | Redis error saat `cabut()` / `tercabut()` ⇒ dianggap belum dicabut | Token pendek + gangguan cache blacklist tidak boleh memutus sesi kasir aktif | Verifikasi signature RS256, `exp` TTL token, `typ!=refresh`, RBAC | `integrasi_fail_open_total{adapter="token_blacklist"}` |
| **Cache aktivasi modul** (`AktivasiModulFilter`) | Redis error saat baca/tulis cache `akt:modul:*` ⇒ lanjut cek `AktivasiModulService` | Gangguan cache tidak boleh menghentikan penegakan aktivasi | Fallback ke adapter `AktivasiModulPort`, JWT, RBAC, isolasi tenant | `integrasi_fail_open_total{adapter="aktivasi_cache"}` |
| **Adapter aktivasi modul** (`AktivasiModulRestClient`) | Endpoint internal-be gagal / 4xx / 5xx ⇒ `diketahui=false` (modul dianggap aktif) | Kontrak/layanan internal-be tak tersedia tidak boleh melumpuhkan kantin (PRD §10) | Autentikasi endpoint internal HMAC + seluruh kontrol inti `kantin-be` | `integrasi_fail_open_total{adapter="aktivasi_modul"}` |
| **Adapter cek UID siswa** (`UidSiswaRestClient`) | Endpoint admin-be gagal / 4xx / 5xx ⇒ kembalikan `null` ("tidak diketahui") | Integrasi tak siap tidak boleh menolak registrasi Kartu Tamu yang sah (Q7) | Keunikan UID lokal antar Kartu Tamu di DB `kantin_db`, RBAC admin, audit log | `integrasi_fail_open_total{adapter="uid_siswa"}` |
| **Sesi idle** (`IdleSesiRedis`) | Redis error saat cek/segarkan ⇒ **fail-open** (sesi dianggap aktif). Kunci **hilang** (`FLUSHALL`/eviction/restart tanpa AOF) ⇒ token yang lebih tua dari batas idle **ditolak** (fail-closed, issue #506) | Auto-logout adalah kontrol keamanan: hilangnya jejak sesi tidak boleh menghidupkan kembali token yang seharusnya sudah logout | Verifikasi JWT RS256 + `exp`, blacklist token, RBAC `@PerluPeran`, isolasi tenant | `kantin_auth_idle_fail_open_total`, `kantin_auth_idle_ditolak_total` |

> Jalur autentikasi & verifikasi mesin-ke-mesin (`/api/internal/**` dan `KantinJwtDecoder`) tetap **gagal-tertutup (*fail-closed*)** (§1, §5, §7) dan **tidak** tercakup pengecualian di atas. Jalur webhook sudah dihapus di skema v2, jadi tidak ada endpoint publik tanpa token yang perlu dikecualikan.

> **Penjaga startup Redis (#501).** `PemeriksaRedis` memeriksa `REDIS_PASSWORD`
> saat aplikasi siap. Bila kosong dan opt-in `kantin.redis.izinkan-tanpa-password`
> tidak diset `true`, proses berhenti dengan pesan yang menyebut variabelnya.
> Tanpa ini, password kosong membuat ketiga jalur di atas fail-open secara
> senyap: Spring Data Redis tidak mengirim `AUTH` (`RedisPassword.of("")` =
> `none`) sehingga setiap command dijawab `NOAUTH`. Opt-in eksplisit dipakai
> (bukan inferensi profil/host) karena `spring.profiles.active` default `local`
> sehingga produksi yang lupa menyetel `SPRING_PROFILES_ACTIVE` terlihat sebagai
> "profil dev" — dan dengan Redis di mesin yang sama (`REDIS_HOST=localhost`)
> inferensi profil+host justru meloloskan konfigurasi yang paling sering terjadi.
> Opt-in default `false`; hanya dev/uji yang menyalakannya
> (`application-local.properties.example`, `pom.xml` surefire/failsafe).

> **Topologi & TLS Redis (#502).** Keputusan: Redis **wajib** satu host/VPC
> privat dengan aplikasi dan port tidak dipublikasikan; TLS **wajib** bila
> koneksi melewati jaringan bersama. `PemeriksaRedis` menegakkannya saat start:
> host non-loopback tanpa TLS **menggagalkan start** kecuali operator menulis
> opt-out eksplisit `kantin.redis.izinkan-plaintext-non-lokal=true`. Tanpa TLS,
> password Redis dan isi kunci (`rl:`, `bl:`, `idle:`) melintas plaintext;
> penyerang yang menyadap jalur dapat menghapus `bl:*` sehingga token yang
> sudah dicabut berlaku lagi. TLS tidak diaktifkan sekarang karena Redis hanya
> diakses lewat loopback (`docker-compose.yml` mempublish `127.0.0.1:6379`),
> sehingga manfaatnya nol sementara biaya sertifikat/healthcheck/exporter
> nyata. Pemicu tinjau ulang: Redis keluar dari loopback atau naik dari pilot
> satu sekolah. Resep TLS (termasuk jebakan verifikasi hostname di Lettuce)
> ada di [`docs/tls-redis.md`](../docs/tls-redis.md).

> **Sesi idle saat kunci Redis hilang (issue #506).** Skrip idle dulu memperlakukan
> kunci yang tidak ada sebagai sesi baru dan langsung menulis cap waktu sekarang —
> `FLUSHALL`, eviction, atau restart Redis tanpa AOF membuat **setiap** token
> mendapat jendela idle baru, sehingga token yang seharusnya sudah logout karena
> idle tetap diterima sampai `exp`. Sekarang skrip menerima usia token (sejak
> `iat`) sebagai argumen dan **menolak** token yang lebih tua dari
> `kantin.auth.idle-timeout-seconds` ketika tidak ada jejak sesi; token yang masih
> muda (baru login, atau instance Redis baru dipakai) tetap diterima. Trade-off
> yang disengaja: setelah Redis kehilangan data, sesi yang aktifnya lebih tua dari
> batas idle harus login ulang — itu perilaku yang diinginkan untuk kontrol
> auto-logout. Token tanpa klaim `iat` diperlakukan sebagai sesi baru agar tidak
> ada jalur yang tiba-tiba menolak token sah karena klaim opsional hilang.
>
> **Shim login dev** (`DevLoginController` + `DevLoginLockout`, hanya `@Profile("local")` dengan `kantin.dev-login.enabled=true`) juga **tidak** termasuk pengecualian di atas. Sejak issue #479, setiap password salah dicatat juga di memori proses, sehingga lockout 5×/30 detik tetap berlaku per instance saat Redis mati dan kunci yang sedang aktif tidak hilang ketika Redis pulih. Yang hilang saat Redis mati hanya sifat lintas instance/restart, bukan batas percobaannya. Kunci memakai `IP + hash(username)`; ganti IP memulai hitungan baru (by design, didokumentasikan di `docs/dev-jwt-dummy.md`).
- ~~**Webhook masuk diamankan (B34)**~~ — **dihapus di skema v2** (issue #489):
  `/api/webhook/{sumber}`, `WebhookSignatureFilter`, `WebhookProperties`,
  `KANTIN_WEBHOOK_*`, dan tabel `webhook_event` tidak ada lagi. Catatan historis
  perbaikannya tetap di `architecture/BUGS-DITEMUKAN.md` B34. Top-up online
  belum punya endpoint pengganti (`INTEGRATIONS.md` §5).
- ✅ **Endpoint internal (mesin-ke-mesin, #29)** — `/api/internal/**` (mis. admin-be
  cek UID Kartu Tamu untuk anti-tabrakan) diamankan `InternalSignatureFilter`
  dengan **rahasia TERPISAH** `KANTIN_INTERNAL_SECRET` (kosong/disabled ⇒ 503,
  gagal-tertutup) + anti-replay + allowlist IP opsional (kosong = allow-all,
  pilihan sadar agar tidak memblokir admin-be). Rotasi memakai
  `KANTIN_INTERNAL_SECRET_PREVIOUS`. Lihat
  `docs/integrasi-anti-tabrakan-uid.md`.
- ✅ **Peran DB least-privilege (SEC-02 / issue #433)** — runtime `kantin_app`
  (hanya DML: `SELECT/INSERT/UPDATE/DELETE` + `USAGE` skema/sequence) dipisah
  dari role migrasi `kantin_owner` (DDL). `PemeriksaPeranDatabase` **menggagalkan
  start** pada profil non-dev bila `DB_USERNAME` superuser (default kini
  `kantin_app`), password kosong, role migrasi sama dengan role runtime, atau
  role runtime ternyata punya `SUPERUSER`/`CREATEROLE`/`CREATEDB`/`BYPASSRLS`/`CREATE`
  pada skema `public`. Bukti: `scripts/cek-peran-db.sh`; panduan
  `docs/database-role.md`. **RLS ditunda** (ADR-0014) — isolasi tenant masih
  sepenuhnya di kode aplikasi sampai prasyaratnya terpenuhi.
- ✅ **Audit lengkap** (B18) — `audit_log` ditulis untuk: top-up (tunai/online), refund transaksi, koreksi saldo,
  barang masuk & pembaliknya, opname, **ubah harga jual** (`UBAH_HARGA_JUAL`), **blokir/buka kartu**
  (`BLOKIR_KARTU`/`BUKA_BLOKIR_KARTU`), **blokir/buka item** (`BLOKIR_ITEM`/`BUKA_BLOKIR_ITEM`),
  **ubah limit harian** (`SET_LIMIT_HARIAN`), perubahan pengaturan/kebijakan/titik kasir, dan
  kartu tamu. Pastikan tiap service baru tetap memanggil `AuditLogger.catat`.

> **Shim login dev** (`DevLoginController` + `DevLoginLockout`, hanya `@Profile("local")` dengan `kantin.dev-login.enabled=true`) juga **tidak** termasuk pengecualian di atas. Sejak issue #479, setiap password salah dicatat juga di memori proses, sehingga lockout 5×/30 detik tetap berlaku per instance saat Redis mati dan kunci yang sedang aktif tidak hilang ketika Redis pulih. Yang hilang saat Redis mati hanya sifat lintas instance/restart, bukan batas percobaannya. Kunci memakai `IP + hash(username)`; ganti IP memulai hitungan baru (by design, didokumentasikan di `docs/dev-jwt-dummy.md`).
- ~~**Webhook masuk diamankan (B34)**~~ — **dihapus di skema v2** (issue #489):
  `/api/webhook/{sumber}`, `WebhookSignatureFilter`, `WebhookProperties`,
  `KANTIN_WEBHOOK_*`, dan tabel `webhook_event` tidak ada lagi. Catatan historis
  perbaikannya tetap di `architecture/BUGS-DITEMUKAN.md` B34. Top-up online
  belum punya endpoint pengganti (`INTEGRATIONS.md` §5).
- ✅ **Endpoint internal (mesin-ke-mesin, #29)** — `/api/internal/**` (mis. admin-be
  cek UID Kartu Tamu untuk anti-tabrakan) diamankan `InternalSignatureFilter`
  dengan **rahasia TERPISAH** `KANTIN_INTERNAL_SECRET` (kosong/disabled ⇒ 503,
  gagal-tertutup) + anti-replay + allowlist IP opsional (kosong = allow-all,
  pilihan sadar agar tidak memblokir admin-be). Rotasi memakai
  `KANTIN_INTERNAL_SECRET_PREVIOUS`. Lihat
  `docs/integrasi-anti-tabrakan-uid.md`.
- ✅ **Peran DB least-privilege (SEC-02 / issue #433)** — runtime `kantin_app`
  (hanya DML: `SELECT/INSERT/UPDATE/DELETE` + `USAGE` skema/sequence) dipisah
  dari role migrasi `kantin_owner` (DDL). `PemeriksaPeranDatabase` **menggagalkan
  start** pada profil non-dev bila `DB_USERNAME` superuser (default kini
  `kantin_app`), password kosong, role migrasi sama dengan role runtime, atau
  role runtime ternyata punya `SUPERUSER`/`CREATEROLE`/`CREATEDB`/`BYPASSRLS`/`CREATE`
  pada skema `public`. Bukti: `scripts/cek-peran-db.sh`; panduan
  `docs/database-role.md`. **RLS ditunda** (ADR-0014) — isolasi tenant masih
  sepenuhnya di kode aplikasi sampai prasyaratnya terpenuhi.
- ✅ **Audit lengkap** (B18) — `audit_log` ditulis untuk: top-up (tunai/online), refund transaksi, koreksi saldo,
  barang masuk & pembaliknya, opname, **ubah harga jual** (`UBAH_HARGA_JUAL`), **blokir/buka kartu**
  (`BLOKIR_KARTU`/`BUKA_BLOKIR_KARTU`), **blokir/buka item** (`BLOKIR_ITEM`/`BUKA_BLOKIR_ITEM`),
  **ubah limit harian** (`SET_LIMIT_HARIAN`), perubahan pengaturan/kebijakan/titik kasir, dan
  kartu tamu. Pastikan tiap service baru tetap memanggil `AuditLogger.catat`.

---

## 8. Cara Menguji Lokal

Lihat `ENVIRONMENT.md` untuk generate keypair & token uji. Ringkas:

```bash
# 1. Generate keypair
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out priv.pem
openssl rsa -pubout -in priv.pem -out pub.pem
# 2. Public key base64 (X.509 DER) → JWT_ADMIN_PUBLIC_KEY
openssl rsa -pubin -in pub.pem -outform DER | base64 -w0
# 3. Jalankan dengan env, lalu uji
curl -H "Authorization: Bearer <token>" http://localhost:8082/api/auth/me
```
