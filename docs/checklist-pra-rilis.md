# ✅ Checklist Pra-Rilis Produksi — kantin-be

> Issue: **#173** · Referensi: PRD §8.2 & §11.10 · `architecture/SECURITY.md` §5 & §7
>
> **Tujuan:** memastikan **tidak ada rahasia / konfigurasi / env yang terlewat**
> saat rilis produksi — item-item ini konfigurasi, bukan kode, jadi mudah
> terlewat. Salin checklist ini ke PR rilis / tiket deploy, isi nilainya, lalu
> centang tiap item.

**Cara pakai:**

```bash
cp .env.example .env    # lalu isi nilai <GANTI_...>
# Jalankan daftar periksa di bawah, centang satu per satu.
```

Keterangan penanda:

- 🔴 **Gagal-tertutup** — bila kosong, fitur mati / endpoint balas **503**. **Wajib** diisi.
- 🟡 **Keputusan** — perlu ditetapkan tim (tidak ada nilai default yang benar).
- 🟠 **Terblokir pihak lain** — menunggu kredensial/endpoint tim lain (lihat #164).
- ✅ **Diputuskan** (tinjauan 2026-10-30) — keputusan sudah diambil & didokumentasikan;
  nilai literal tetap diisi di tiket deploy. Rincian: issue #274.

---

## A. Profil & flag dev — WAJIB nonaktif di produksi

- [ ] `SPRING_PROFILES_ACTIVE` **bukan** `local` / `demo` / `loadtest`
- [ ] `KANTIN_DEV_LOGIN_ENABLED=false` (shim login dev)
- [ ] `KANTIN_DEV_LOGIN_PRIVATE_KEY` **kosong**
- [ ] `KANTIN_DEMO_ENABLED=false` (jalur demo E2E)
- [ ] `KANTIN_LOADTEST_ENABLED=false`
- [ ] `KANTIN_OPENAPI_PUBLIC` **tidak** `true` (default fail-closed; atau dibatasi di balik JWT/gateway)
- [ ] `KANTIN_METRICS_PUBLIC` **tidak** `true` (default fail-closed; atau allowlist scraper Prometheus)
- [ ] Semua `KANTIN_INTEGRASI_*_ENABLED=false` kecuali endpoint nyatanya **sudah siap** (lihat #164)
- [ ] `KANTIN_INTEGRASI_WAJIB_AKTIF=true` (default sejak #562) — nilai `false`
      hanya diterima di profil dev; di staging/produksi aplikasi menolak start
      bila masih ada `*Fallback` (Buku Kas dilewati, Aktivasi fail-open)

## B. Rahasia & kunci 🔴

**Membuat nilai acak** (satu nilai per rahasia — jangan pakai ulang antar rahasia):

```bash
openssl rand -base64 48    # ≥ 32 byte entropi, cukup untuk HMAC-SHA256
```

- [ ] `KANTIN_INTERNAL_SECRET` terisi — acak ≥ 32 byte, **BEDA** dari rahasia layanan lain. Kosong ⇒ `/api/internal/**` **503**
      (`KANTIN_WEBHOOK_*` sudah dihapus bersama endpoint webhook, issue #489 — tidak perlu diisi.)
- [ ] `KANTIN_INTERNAL_ENABLED=true` bila admin-be memakai endpoint internal
- [ ] `KANTIN_INTERNAL_SECRET_PREVIOUS` **kosong** pada deploy normal ✅
      Diisi **hanya** selama rotasi (prosedur §B.2), lalu dikosongkan lagi.
      Selama minimal satu rahasia (utama **atau** previous) terisi, verifikasi tetap berjalan;
      endpoint balas **503** hanya bila **keduanya** kosong.
- [ ] `JWT_ADMIN_PUBLIC_KEY` = kunci **RS256 produksi** admin-be 🟠 (#164)
- [ ] `JWT_MOBILE_PUBLIC_KEY` = kunci **RS256 produksi** mobile-be 🟠 (#164)
- [ ] Password **PostgreSQL / Redis / MinIO** terisi & kuat (bukan default dev)

### Retensi object storage (#546)

- [ ] Policy user aplikasi (`kantin-app`) memuat `s3:DeleteObject` pada
      `arn:aws:s3:::kantin/sekolah-*` (tetap tanpa aksi bucket), agar foto lama
      benar-benar terhapus saat `fotoUrl` menu/siswa diganti atau dikosongkan.
      Prosedur: `README-DEV.md` §5.
- [ ] Lifecycle rule bucket `kantin` terpasang dan terbukti dengan
      `mc ilm ls lokal/kantin` (contoh aturan: `--expiry-days 365 --prefix "sekolah-"`;
      prefix literal, bukan glob — `sekolah-/` tidak mengenai objek apa pun).
      Rule ini mengenai semua objek `sekolah-<id>/...` termasuk `nota` dan objek
      yang masih dirujuk DB; aturan kedua tanpa prefix tidak memperpanjang retensi
      `nota` karena objeknya tetap cocok dengan `sekolah-`. Bila `nota` wajib lebih
      lama, pisahkan dengan filter yang tidak tumpang tindih (mis. tag/filter atau
      bucket terpisah). Ini jaring pengaman objek yatim; penghapusan saat update
      berjalan di kode.

### B.1 Pemilik & jadwal rotasi ✅

- Pemilik rahasia: peran **BE-1 (Fondasi)**; nama orang → `__________` (isi di tiket deploy)
- Jadwal: **setiap 6 bulan**, atau **segera** bila ada indikasi bocor / anggota tim keluar
- Tanggal rotasi terakhir: `__________`

### B.2 Prosedur rotasi tanpa downtime ✅

Kode mendukung **dua rahasia sekaligus** — verifikasi menerima signature yang cocok dengan
rahasia utama **atau** rahasia sebelumnya. Urutan langkah **tidak boleh dibalik**:

1. Isi `*_SECRET_PREVIOUS` dengan **rahasia lama**; rahasia **utama tetap** nilai lama. Deploy.
   (Belum ada perubahan perilaku — hanya menyiapkan slot.)
2. Ganti rahasia **utama** dengan nilai baru (`openssl rand -base64 48`); `*_SECRET_PREVIOUS`
   tetap berisi nilai lama. Deploy. → Pengirim lama **masih diterima**, pengirim baru juga.
3. Perbarui semua pemanggil (admin-be untuk endpoint internal) ke
   rahasia baru; pastikan tidak ada lagi signature yang hanya cocok lewat rahasia lama
   (pantau tidak ada 401 / semua event masuk normal).
4. **Kosongkan `*_SECRET_PREVIOUS`**, lalu deploy. → Hanya rahasia baru yang diterima.

> ⚠️ Langkah 4 **wajib**. Membiarkan `*_SECRET_PREVIOUS` terisi berarti rahasia lama tetap
> berlaku selamanya dan rotasi tidak menutup kebocoran lama.
>
> Rahasia dipakai **apa adanya** (tanpa `trim`). Jangan menambah spasi/baris baru saat menyalin —
> signature ikut berubah dan semua request ditolak **401**.

## C. CORS & akses jaringan ✅

**Perilaku kode yang diverifikasi langsung (2026-10-30):**

| Hal | Perilaku nyata |
|---|---|
| `kantin.cors.allowed-origins` | Daftar origin **eksplisit** dipisah koma. Default dev `http://localhost:5173,http://localhost:3000` — **wajib diganti** di produksi. |
| Allowlist IP internal | **Kosong = allow-all** — `IpAllowlist.kosong()` membuat pemeriksaan **dilewati sepenuhnya**. Mengosongkan adalah **pilihan sadar**, bukan lupa mengisi. |
| `X-Forwarded-For` | **Hanya** dipercaya bila koneksi datang dari IP di `*-trusted-proxies`; selain itu `remoteAddr` dipakai apa adanya (anti-spoof). |

- [ ] `KANTIN_CORS_ORIGINS` = origin FE produksi, **eksplisit**, **HTTPS**, **TANPA `*`**
      dan tanpa `localhost` ✅ → nilai: `______________________`
      (bila lebih dari satu, pisah koma; wildcard tidak diizinkan saat kredensial aktif)
- [x] `KANTIN_INTERNAL_ALLOWED_IPS` — **keputusan: kosong (allow-all)** ✅
      Signature internal tetap kontrol utama; allowlist bersifat
      defense-in-depth **opsional**.
- [x] `KANTIN_INTERNAL_TRUSTED_PROXIES` /
      `KANTIN_RATE_LIMIT_TRUSTED_PROXIES` — **wajib diisi bila** ada reverse proxy/LB;
      bila **tidak ada** proxy, **biarkan kosong** (jangan isi `*`) ✅
      Alasan: bila ada proxy tetapi daftar ini kosong, seluruh request terlihat berasal dari
      IP proxy → allowlist IP tidak berfungsi dan rate limit memukul semua klien sekaligus.
- [ ] Konfirmasi arsitektur: **ada / tidak ada** reverse proxy di depan app → `__________`

> ℹ️ Dua baris di atas (`KANTIN_CORS_ORIGINS` dan konfirmasi reverse proxy) **sengaja belum
> dicentang**: keduanya butuh nilai literal lingkungan produksi yang belum ditetapkan
> (domain FE & topologi jaringan). Diisi & dicentang di **tiket deploy**, bukan di repo —
> tidak ada nilai rahasia yang ditulis di sini.

## D. Rate limit — keputusan produksi ✅

**Keputusan tim kantin-be (2026-10-30): `fail-open` untuk pilot.**

Alasan: Redis outage **tidak boleh melumpuhkan kasir**. Saat Redis mati, proteksi
rate-limit hilang sementara, tetapi **JWT + RBAC + validasi bisnis tetap berjalan** — jadi
postur ini tidak membuka akses tanpa autentikasi. `fail-closed` hanya dipakai bila kebijakan
keamanan sekolah mensyaratkannya, dan konsekuensinya harus diterima: Redis mati ⇒ semua
request **429** ⇒ kantin berhenti melayani.

- [x] `KANTIN_RATE_LIMIT_FAIL_CLOSED=false` (**gagal-terbuka**) ✅ — nilai default kode
      (`kantin.rate-limit.fail-closed=${KANTIN_RATE_LIMIT_FAIL_CLOSED:false}`)
- [x] `KANTIN_RATE_LIMIT_ENABLED=true` ✅
- [x] Ambang ditinjau & disetujui ✅:
      `KANTIN_RATE_LIMIT_AUTH` = 20/mnt · `KANTIN_RATE_LIMIT_SENSITIVE` = 60/mnt ·
      `KANTIN_RATE_LIMIT_DEFAULT` = 600/mnt · `KANTIN_RATE_LIMIT_WINDOW` = 60 dtk
- [x] `KANTIN_RATE_LIMIT_TRUSTED_PROXIES` diisi **hanya bila** ada reverse proxy
      (lihat §C; kosong bila tanpa proxy) ✅
- [x] Catat postur final di tiket deploy: `fail-open` ✅ → `fail-open` (pilot)
- [ ] `KANTIN_AUTH_IDLE_TIMEOUT_SECONDS` sudah diset. Default `900` detik
      (15 menit), dihitung sejak pengguna masuk dan sesi terautentikasi pertama.
      Auto-logout berlaku untuk semua peran, termasuk kasir. Uji dengan diam
      selama batas tersebut lalu pastikan request berikutnya kembali 401.
- [ ] `REDIS_PASSWORD` terisi di staging/produksi. Aplikasi **menolak start**
      bila kosong — `PemeriksaRedis` (#501). Satu-satunya cara lolos tanpa
      password adalah opt-in `KANTIN_REDIS_IZINKAN_TANPA_PASSWORD=true`, yang
      **tidak boleh** diset di staging/produksi.
- [ ] **Topologi Redis (#502, WAJIB).** Redis berada di mesin/VPC privat yang
      sama dengan aplikasi dan port-nya tidak dipublikasikan ke LAN/internet.
      Redis di host lain **wajib TLS** (`REDIS_SSL_ENABLED=true` + CA). Plaintext
      ke host non-loopback hanya boleh lewat opt-out eksplisit
      `KANTIN_REDIS_IZINKAN_PLAINTEXT_NON_LOKAL=true` yang **dicatat di tiket
      deploy**. `PemeriksaRedis` menolak start bila syarat ini tidak dipenuhi;
      resep TLS ada di `docs/tls-redis.md`.
- [ ] **Batas memori Redis (#503).** `--maxmemory 256mb` +
      `--maxmemory-policy noeviction` terpasang (sudah ada di compose) dan
      dibuktikan dengan `CONFIG GET maxmemory` ≠ 0. Alert
      `RedisMemoriHampirPenuh` (`docs/OBSERVABILITY.md` §4b) aktif — **butuh
      `redis_exporter`**; tanpa alert, Redis penuh membuat jalur fail-open
      berjalan tanpa terlihat.
- [ ] **Kredensial healthcheck Redis (#509).** Healthcheck memakai
      `REDISCLI_AUTH` dari environment container, **bukan** `redis-cli -a`, agar
      password tidak tampil sebagai argumen proses (`ps`, crash dump). Bukti:
      `docker inspect kantin-redis --format '{{json .Config.Healthcheck.Test}}'`
      tidak memuat `-a`, dan
      `docker inspect kantin-redis --format '{{.State.Health.Status}}'` bernilai
      `healthy`.
- [ ] **Alert kapasitas Redis benar-benar aktif (#525).** Service
      `redis-exporter` jalan dan ter-scrape, metrik terbaca, dan aturan alert
      **terbukti menyala** (bukan hanya terpasang). Bukti:
      `curl -s 127.0.0.1:9121/metrics | grep '^redis_memory_max_bytes'` = `2.68435456e+08`
      (bukan `0`), lalu `curl -s :9090/api/v1/alerts` menampilkan
      `RedisMemoriHampirPenuh` dengan `state=firing` saat pemakaian > 80%.


> ⚠️ **Jangan menyalin `KANTIN_RATE_LIMIT_ENABLED=false`.** Nilai itu hanya dipakai
> `.github/workflows/uji-beban-nightly.yml` untuk uji beban; di produksi rate limit
> **wajib aktif**.
>
> Perubahan postur dari default **wajib** dicatat di `architecture/SECURITY.md` §7.

## E. Database & migrasi

- [ ] Seluruh migrasi Flyway **V1 … V24** diterapkan (**24 migrasi**). Terakhir
      diverifikasi 2026-10-30 lewat `src/main/resources/db/migration/`; tambah angka ini
      bila ada migrasi baru sebelum rilis.
- [ ] `DB_URL` menunjuk **`kantin_db`** (DB terpisah) & `DB_USERNAME` **bukan** `postgres`
      di produksi — lihat ADR-0010 §Tinjauan Pra-Rilis
- [ ] **Peran DB least-privilege** (issue #433): `DB_USERNAME=kantin_app` (DML-only),
      `SPRING_FLYWAY_USER=kantin_owner` (DDL), keduanya **berbeda** & password terisi.
      Aplikasi **menolak start** bila role runtime superuser/punya hak DDL atau role
      migrasi sama dengan role runtime — verifikasi log
      `Peran database terverifikasi: runtime='kantin_app' … migrasi='kantin_owner'`,
      lalu jalankan `scripts/cek-peran-db.sh`. Prosedur: `docs/database-role.md`
- [ ] Keputusan **RLS** sudah dibaca: ditunda, prasyaratnya di
      [ADR-0014](../architecture/adr/0014-rls-ditunda-peran-db-least-privilege.md)
- [ ] `DB_URL` memakai **`sslmode=verify-full`** + `sslrootcert` menunjuk CA
      PostgreSQL (issue #432). Aplikasi **menolak start** bila profil non-dev
      masih memakai `prefer`/`disable`/`require`/`verify-ca` — verifikasi lewat
      log `TLS database terverifikasi: sslmode=verify-full`. Prosedur uji:
      `docs/tls-database.md`
- [ ] **Backup** database sebelum deploy
- [ ] Ukuran pool Hikari sesuai kapasitas host — default `KANTIN_DB_POOL_MAX=30`.
      Bukti uji beban 100 tap/dtk: kolam 10 ⇒ antrean koneksi, p95 1,2 dtk;
      kolam 30 ⇒ p95 0,69 dtk (`docs/uji-beban-tap.md` §5.3, issue #180)
- [ ] `KANTIN_DB_STATEMENT_TIMEOUT` / `KANTIN_DB_LOCK_TIMEOUT` sudah diset
      sesuai beban produksi (default `10s` / `3s`, issue #435). Nilai ini
      menentukan berapa lama query dan tunggu `FOR UPDATE` diizinkan sebelum
      dihentikan — jangan memakai default tanpa uji beban.
- [ ] `KANTIN_DB_IDLE_TX_TIMEOUT` (default `60s`, issue #452) diset. Transaksi
      yang ditinggal idle memegang lock **dan** slot kolam tanpa batas, dan
      `statement_timeout` tidak menolong karena tidak ada statement berjalan.
- [ ] `KANTIN_DB_CONNECTION_TIMEOUT_MS` (default `5000`) lebih besar dari
      acquire maksimum hasil uji beban. Cold-start pernah mencatat 2,3 dtk;
      3 dtk terlalu ketat dan mengubah request sukses menjadi 500.
- [ ] Ekspor laporan berat diuji dengan `KANTIN_DB_STATEMENT_TIMEOUT_LAPORAN`
      (default `30s`, format durasi). Nilai ini dipasang sebagai `SET LOCAL`
      hanya untuk transaksi ekspor, bukan untuk seluruh aplikasi.
- [ ] `KANTIN_LAPORAN_EKSPOR_KONKUREN_MAKS` (default `2`, issue #452) diset.
      Ekspor membangun workbook di dalam transaksi; tanpa batas, beberapa
      ekspor besar sekaligus menghabiskan kolam dan memacetkan tap.
- [ ] `KANTIN_LAPORAN_EKSPOR_BARIS_MAKS` (default `100000`, issue #488) diset.
      Ekspor `RIWAYAT_TRANSAKSI` mengalir per halaman (SXSSF); periode dengan
      baris di atas batas ditolak 400 "persempit periode", bukan OOM.
- [ ] **WAJIB**: `KANTIN_FLYWAY_URL` / `KANTIN_FLYWAY_USERNAME` /
      `KANTIN_FLYWAY_PASSWORD` diisi (bukan opsional) — role runtime
      `kantin_app` hanya DML, jadi tanpa role migrasi Flyway gagal saat DDL.
      Role migrasi juga butuh `GRANT` ke `public.flyway_schema_history`
      (schema sudah dipatok lewat `spring.flyway.default-schema`, issue #452).
      Jangan memakai `spring.flyway.init-sqls` untuk mematikan timeout — GUC
      sesi bisa terbawa ke kolam.
- [ ] Tidak ada variabel `KANTIN_DB_*` / `KANTIN_FLYWAY_*` yang **diisi kosong**
      (hapus barisnya bila tidak dipakai). Aplikasi menolak start dengan pesan
      jelas bila ada (PemeriksaKonfigurasiDatabase, issue #452).
- [ ] Timeout query/lock, deadlock, serialization failure, dan kolam penuh
      dijawab **503** + header `Retry-After`, bukan 500 generik. Uji dengan
      `SET LOCAL statement_timeout` pendek dan `pg_advisory_xact_lock`.
- [ ] Alert `AntreanKoneksiDBPenuh` **dan** `DatabaseSibukMeningkat`
      (`db_busy_total`) aktif — lihat `docs/OBSERVABILITY.md` §4b.
- [ ] `KANTIN_TOMCAT_MIN_SPARE` (default 100) sesuai kapasitas host

## F. Observability

- [ ] `/actuator/health` hijau
- [ ] Metrik Prometheus terekspos & ter-scrape (`docs/OBSERVABILITY.md`)
- [ ] **WAJIB staging/produksi:** `REDIS_HEALTH_ENABLED=true` (dev: biarkan `false`).
      Tanpa ini Redis mati **tidak** mengubah status instance, sehingga orchestrator
      tidak me-restart/menggeser trafik dan gangguan Redis hanya terlihat dari alert
      Prometheus (#505). Nilai default `false` hanya untuk dev tanpa Redis.
- [ ] **WAJIB staging/produksi:** alert terpasang **dan teruji menyala**:
      `ratelimit_bypass_total{reason="redis_error"} > 0` dan
      `integrasi_fail_open_total{adapter="token_blacklist"} > 0`
      (`docs/OBSERVABILITY.md` §4). Status repo ini: metrik sudah terverifikasi
      terekspos, tetapi **alert belum pernah diuji menyala** — lihat
      `docs/OBSERVABILITY.md` §4 "Status verifikasi alert".
- [ ] Log **tidak** memuat rahasia (token, secret, PII)

## G. Verifikasi pasca-deploy

- [ ] Login admin/TU berhasil
- [ ] Tap kartu kasir berhasil (SLO p95 ≤ 1 dtk — `docs/uji-beban-tap.md`)
- [ ] `POST /api/internal/topup-online` berhasil dengan signature sah (top-up online naik sekali), dan callback duplikat (`refId` sama) dibalas `200` dengan `idempotentReplay=true` tanpa menambah saldo (#496)
- [ ] ~~Webhook top-up online terverifikasi E2E~~ — **N/A**: endpoint webhook dihapus di skema v2 (issue #489); digantikan endpoint internal di atas
- [ ] Endpoint internal (admin-be cek UID Kartu Tamu) berhasil dengan signature sah
- [ ] **Uji Redis mati di staging** (`REDIS_HEALTH_ENABLED=true`): `/actuator/health`
      berubah **DOWN**/`503`, instance di-restart atau trafik digeser, lalu Redis
      dinyalakan kembali dan health pulih (#505)

## H. Sign-off

- [ ] Tanggal rilis: `____`
- [ ] Penanggung jawab: `____`
- [ ] Catatan / pengecualian: `____`

---

> **Status item terblokir (🟠)** menunggu #164 (kunci RS256 produksi & endpoint
> tim lain). Checklist ini **dapat dipakai sekarang** untuk item non-blokir;
> lengkapi item 🟠 saat kredensial tersedia.
>
> **Keputusan lingkungan (🟡 → ✅, tinjauan 2026-10-30)** — CORS origin eksplisit,
> allowlist internal kosong (allow-all), `trusted-proxies` hanya bila ada
> reverse proxy, dan postur rate limit **gagal-terbuka** untuk pilot — dirinci beserta
> alasannya di **issue #274**. Nilai literal (domain FE, IP, daftar proxy) tetap
> diisi di tiket deploy.
>
> **Catatan cakupan:** checklist ini menguji **konfigurasi**, bukan perilaku
> fungsional. Bukti DoD tingkat rilis (test hijau, cakupan, UAT, SLO) ada di
> [`uat-dan-dod-rilis.md`](uat-dan-dod-rilis.md) §4.
