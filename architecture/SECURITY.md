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
| `config/webhook/WebhookSignatureFilter` + `WebhookSignatureVerifier` | Verifikasi HMAC webhook + anti-replay + allowlist IP (B34) |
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
| `POST /api/webhook/{sumber}` | **HMAC-SHA256 + anti-replay** (bukan token) | — |
| `GET /api/internal/**` | **HMAC-SHA256 + anti-replay** (rahasia terpisah) | — (mesin-ke-mesin) |
| `GET /api/auth/me` | token | apa pun yang valid |
| `POST /api/kasir/tap` | token | PETUGAS/PENGELOLA/ADMIN |

### 5.1 Webhook masuk — verifikasi signature (B34)

`permitAll` di `/api/webhook/**` **bukan** berarti tanpa autentikasi: token user
memang tidak dipakai (SKOOLIA tidak login), tetapi setiap request **wajib**
membawa HMAC sah. `WebhookSignatureFilter` menegakkan, **gagal-tertutup**:

```
POST /api/webhook/{sumber}
  X-Webhook-Timestamp: <epoch detik>
  X-Webhook-Signature: sha256=<hex HMAC-SHA256(rahasia, timestamp + "." + body_mentah)>
  X-Webhook-Id:        <id event unik>            (atau field body "eventId")
```

| Kondisi | HTTP |
|---|---|
| Signature sah & timestamp dalam jendela `±tolerance-seconds` | diteruskan |
| Signature salah / header kurang / timestamp kedaluwarsa (replay) | **401** |
| IP di luar `kantin.webhook.allowed-ips` (bila diisi) | **403** |
| Badan melebihi `kantin.webhook.max-body-bytes` | **413** |
| `kantin.webhook.secret` **dan** `kantin.webhook.secret-previous` kosong (belum dikonfigurasi) | **503** |

- **Rahasia dari environment** (`KANTIN_WEBHOOK_SECRET`), bukan ditulis langsung di kode.
- **Rotasi tanpa downtime** — verifikasi menerima signature yang cocok dengan
  `KANTIN_WEBHOOK_SECRET` **atau** `KANTIN_WEBHOOK_SECRET_PREVIOUS`
  (`WebhookProperties.daftarRahasia()`; nilai kosong dibuang, duplikat dihilangkan).
  Selama rotasi pengirim lama tidak terputus; setelah semua pemanggil pindah,
  `*_SECRET_PREVIOUS` **wajib dikosongkan** agar rahasia lama berhenti berlaku.
  Prosedur 4 langkah: `docs/checklist-pra-rilis.md` §B.2. Pola yang sama berlaku untuk
  endpoint internal (`KANTIN_INTERNAL_SECRET` / `KANTIN_INTERNAL_SECRET_PREVIOUS`).
- **Idempotency** per `(sumber, eventId)` (tabel `webhook_event`, migrasi V12):
  retry event sama ⇒ tidak diproses ulang (respons `replay=true`); event id sama
  dengan isi permintaan berbeda ⇒ **409**.
- Perbandingan signature **konstan-waktu**; timestamp ikut ditandatangani.
- Handler per jenis event lewat `WebhookHandlerPort` (kontrak isi permintaan menunggu
  Q4/Q7) — event yang belum ditangani dicatat `DIABAIKAN`.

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
  (kasir/saldo/stok/katalog/kontrol-kartu) 60/menit, request baca umum (`GET`/`HEAD`,
  termasuk POS) 600/menit, `umum` lainnya
  600/menit. `GET /api/kontrol-kartu/bulk` sengaja tetap `umum` (dipakai layar
  kasir/POS, read-only); biaya kuerinya dibatasi di service — maksimal 100
  `siswaIds` per permintaan. **Gagal-terbuka** default (`kantin.rate-limit.fail-closed=false`):
  Redis mati ⇒ request tetap dilayani agar kantin tidak lumpuh. Balas **429** +
  `Retry-After` + `X-RateLimit-Limit`.
- ✅ **Cabut token (blacklist Redis)** (B28) — `POST /api/auth/cabut` (admin/TU).
  Token disimpan sebagai SHA-256 (bukan mentah) dengan TTL = sisa umur token.
  Filter menolak token tercabut **setelah** signature valid. **Gagal-terbuka**: Redis
  mati ⇒ token dianggap belum dicabut (gangguan infra tidak melumpuhkan kantin).

### 7.1 Keputusan Fail-Open per Jalur (issue #439)

Sesuai keputusan pilot di `docs/checklist-pra-rilis.md §D`, jalur infrastruktur berikut dipertahankan **fail-open** demi ketersediaan layanan kasir, sementara kondisi bypass dipantau lewat metrik `MetrikFailOpen` di `/actuator/prometheus` (aturan alert di `docs/OBSERVABILITY.md §4`):

| Jalur & Komponen | Perilaku Saat Gangguan | Alasan Keputusan | Kontrol Keamanan yang Tetap Aktif | Metrik Observability |
|---|---|---|---|---|
| **Rate limit HTTP** (`RateLimiterRedis`, `RateLimitFilter`) | `fail-closed=false` (default): Redis error / timeout ⇒ permintaan tetap diteruskan | Redis down tidak boleh memblokir seluruh transaksi kasir (checklist §D) | Autentikasi JWT RS256, RBAC `@PerluPeran`, isolasi tenant `SekolahGuard`, validasi bisnis & batasan Hikari pool | `ratelimit_bypass_total{reason="redis_error" \| "disabled"}` |
| **Blacklist token JWT** (`TokenBlacklistRedis`) | Redis error saat `cabut()` / `tercabut()` ⇒ dianggap belum dicabut | Token pendek + gangguan cache blacklist tidak boleh memutus sesi kasir aktif | Verifikasi signature RS256, `exp` TTL token, `typ!=refresh`, RBAC | `integrasi_fail_open_total{adapter="token_blacklist"}` |
| **Cache aktivasi modul** (`AktivasiModulFilter`) | Redis error saat baca/tulis cache `akt:modul:*` ⇒ lanjut cek `AktivasiModulService` | Gangguan cache tidak boleh menghentikan penegakan aktivasi | Fallback ke adapter `AktivasiModulPort`, JWT, RBAC, isolasi tenant | `integrasi_fail_open_total{adapter="aktivasi_cache"}` |
| **Adapter aktivasi modul** (`AktivasiModulRestClient`) | Endpoint internal-be gagal / 4xx / 5xx ⇒ `diketahui=false` (modul dianggap aktif) | Kontrak/layanan internal-be tak tersedia tidak boleh melumpuhkan kantin (PRD §10) | Autentikasi endpoint internal HMAC + seluruh kontrol inti `kantin-be` | `integrasi_fail_open_total{adapter="aktivasi_modul"}` |
| **Adapter cek UID siswa** (`UidSiswaRestClient`) | Endpoint admin-be gagal / 4xx / 5xx ⇒ kembalikan `null` ("tidak diketahui") | Integrasi tak siap tidak boleh menolak registrasi Kartu Tamu yang sah (Q7) | Keunikan UID lokal antar Kartu Tamu di DB `kantin_db`, RBAC admin, audit log | `integrasi_fail_open_total{adapter="uid_siswa"}` |

> Jalur autentikasi & verifikasi mesin-ke-mesin (`/api/webhook/**`, `/api/internal/**`, dan `KantinJwtDecoder`) tetap **gagal-tertutup (*fail-closed*)** (§1, §5.1, §7) dan **tidak** tercakup pengecualian di atas.

> **Shim login dev** (`DevLoginController` + `DevLoginLockout`, hanya `@Profile("local")` dengan `kantin.dev-login.enabled=true`) juga **tidak** termasuk pengecualian di atas. Sejak issue #479, setiap password salah dicatat juga di memori proses, sehingga lockout 5×/30 detik tetap berlaku per instance saat Redis mati dan kunci yang sedang aktif tidak hilang ketika Redis pulih. Yang hilang saat Redis mati hanya sifat lintas instance/restart, bukan batas percobaannya. Kunci memakai `IP + hash(username)`; ganti IP memulai hitungan baru (by design, didokumentasikan di `docs/dev-jwt-dummy.md`).
- ✅ **Webhook masuk diamankan (B34)** — `/api/webhook/{sumber}` wajib HMAC-SHA256
  sah + anti-replay (timestamp) + allowlist IP opsional; rahasia dari
  `KANTIN_WEBHOOK_SECRET` (kosong ⇒ 503, gagal-tertutup). Idempotency per event id
  (tabel `webhook_event`, V12). **Isi `KANTIN_WEBHOOK_SECRET` sebelum endpoint
  webhook dipakai di produksi.**
  Allowlist IP **kosong = allow-all** — keputusan pilot: kontrol utama adalah
  HMAC, bukan allowlist; mengisi allowlist yang salah justru memblokir top-up.
  Rotasi rahasia memakai `KANTIN_WEBHOOK_SECRET_PREVIOUS` (§5.1).
- ✅ **Endpoint internal (mesin-ke-mesin, #29)** — `/api/internal/**` (mis. admin-be
  cek UID Kartu Tamu untuk anti-tabrakan) diamankan `InternalSignatureFilter`
  dengan **rahasia TERPISAH** `KANTIN_INTERNAL_SECRET` (kosong/disabled ⇒ 503,
  gagal-tertutup) + anti-replay + allowlist IP opsional (kosong = allow-all, alasan
  sama seperti webhook). Rotasi memakai `KANTIN_INTERNAL_SECRET_PREVIOUS`. Lihat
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
