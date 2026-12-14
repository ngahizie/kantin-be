# Observability — Metrik & SLO (issue #146)

Dokumen ini menjelaskan metrik yang diekspos `kantin-be` dan cara memantau
**SLO tap p95 ≤ 1 detik** (PRD §12).

## 1. Ringkas

| Hal | Nilai |
|---|---|
| Endpoint scrape | `GET /actuator/prometheus` |
| Registry | Micrometer + `micrometer-registry-prometheus` |
| Format | Prometheus text exposition |
| Autentikasi | **tertutup** secara default (`kantin.metrics.public=false`); set `KANTIN_METRICS_PUBLIC=true` untuk membuka scrape tanpa JWT |
| Health | `GET /actuator/health` (+ `/liveness`, `/readiness` bila probes aktif) |

## 2. Metrik tap (SLO utama)

Meter: **`kantin_tap_duration_seconds`** (timer + histogram SLO).

Setiap tap kasir direkam di `TapService.tap()` dengan tag `outcome`:

| `outcome` | Arti |
|---|---|
| `sukses` | tap selesai normal |
| `menunggu_konfirmasi` | tap butuh konfirmasi petugas (PRD §6.1) |
| `gagal` | validasi/konflik (saldo kurang, kartu terkunci, dst.) |

SLO bucket yang dipasang: **250 ms, 500 ms, 1 dtk**. Ambang **1 dtk** adalah
batas SLO (PRD §12) — pelanggaran = tap yang durasinya > 1 detik.

### Contoh query PromQL

```promql
# p95 durasi tap (jalur sukses) — harus <= 1 dtk
histogram_quantile(
  0.95,
  sum by (le) (rate(kantin_tap_duration_seconds_bucket{outcome="sukses"}[5m]))
)

# rasio tap sukses yang melewati ambang SLO (bucket +Inf - le=1)
1 - (
  sum(rate(kantin_tap_duration_seconds_bucket{outcome="sukses",le="1.0"}[5m]))
  / sum(rate(kantin_tap_duration_seconds_count{outcome="sukses"}[5m]))
)

# laju tap gagal
sum(rate(kantin_tap_duration_seconds_count{outcome="gagal"}[5m]))
```

### Contoh alert (Prometheus rule)

```yaml
groups:
  - name: kantin-slo
    rules:
      - alert: TapP95MelebihiSLO
        expr: |
          histogram_quantile(
            0.95,
            sum by (le) (rate(kantin_tap_duration_seconds_bucket{outcome="sukses"}[5m]))
          ) > 1
        for: 10m
        labels:
          severity: warning
        annotations:
          summary: "Tap p95 > 1 dtk selama 10 menit (langgar PRD §12)"
```

## 3. Metrik HTTP otomatis

Spring Boot juga mengekspos `http_server_requests_seconds_*`. Histogram
percentile diaktifkan (`management.distributions.percentiles-histogram.http.server.requests=true`)
sehingga latensi endpoint (termasuk `POST /api/kasir/tap`) dapat dihitung p95
tanpa instrumentasi tambahan.

## 4. Metrik Jalur Fail-Open (issue #439)

Beberapa kontrol pengaman beroperasi **fail-open secara sengaja** sesuai keputusan pilot (`docs/checklist-pra-rilis.md` §D & `architecture/SECURITY.md` §7.1) agar gangguan Redis atau integrasi tidak melumpuhkan kasir. Untuk mencegah kondisi bypass berlangsung tanpa diketahui (OWASP A10:2025, NIST DE.CM), kelas `MetrikFailOpen` mengekspos dua counter ber-kardinalitas terbatas (tanpa PII/ID siswa):

| Meter Prometheus | Tag & Nilai Dikenal | Sumber |
|---|---|---|
| `ratelimit_bypass_total` | `reason="redis_error"` \| `reason="disabled"` | `RateLimiterRedis` (Redis gagal saat fail-open) & `RateLimitFilter` (`enabled=false`) |
| `integrasi_fail_open_total` | `adapter="uid_siswa"` \| `adapter="aktivasi_modul"` \| `adapter="aktivasi_cache"` \| `adapter="token_blacklist"` | `UidSiswaRestClient`, `AktivasiModulRestClient`, `AktivasiModulFilter`, `TokenBlacklistRedis` |

Nilai label tak dikenal dinormalisasi menjadi `lainnya` agar kardinalitas tetap terjaga.

### Query PromQL & Aturan Alert (Prometheus Rule)

```promql
# Laju request yang melewati rate limit selama 5 menit terakhir
sum by (reason) (increase(ratelimit_bypass_total[5m]))

# Kejadian fail-open pada adapter integrasi & cache Redis selama 5 menit terakhir
sum by (adapter) (increase(integrasi_fail_open_total[5m]))

# Lookup kartu dikenali tetapi respons admin-be tidak memuat nis (issue #537).
# Naik = kontrak admin-be belum mengirim nis; struk kasir menampilkan "NIS: -".
sum(increase(kantin_integrasi_kartu_lookup_tanpa_nis_total[15m]))
```

```yaml
groups:
  - name: kantin-fail-open
    rules:
      - alert: RateLimitBypassAktif
        expr: sum(increase(ratelimit_bypass_total{reason="redis_error"}[5m])) > 0
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "Rate limit berjalan fail-open (Redis error) > 5 menit (issue #439)"
          description: "Redis tidak terjangkau atau timeout sehingga request masuk ke PostgreSQL tanpa pembatas laju. Periksa kesehatan Redis & pool DB."

      - alert: RateLimitDinonaktifkan
        expr: sum(increase(ratelimit_bypass_total{reason="disabled"}[5m])) > 0
        for: 5m
        labels:
          severity: critical
        annotations:
          summary: "KANTIN_RATE_LIMIT_ENABLED=false terdeteksi di traffic API"
          description: "Rate limit HTTP nonaktif; di lingkungan produksi hal ini melanggar checklist pra-rilis §D."

      - alert: IntegrasiFailOpenAktif
        expr: sum by (adapter) (increase(integrasi_fail_open_total[5m])) > 0
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "Adapter/cache {{ $labels.adapter }} mengalami fail-open > 5 menit"
          description: "Kegagalan koneksi ke layanan eksternal atau Redis memicu fallback fail-open. Periksa konektivitas adapter terkait."

      # Issue #537: hanya relevan bila mode integrasi lookup kartu menyala.
      # Mode lokal/demo tidak pernah menaikkan counter ini (NIS dibaca dari tabel
      # siswa), jadi alert ini sekaligus penanda "integrasi aktif tapi kontrak
      # admin-be belum lengkap".
      - alert: KartuLookupTanpaNis
        expr: sum(increase(kantin_integrasi_kartu_lookup_tanpa_nis_total[15m])) > 0
        for: 15m
        labels:
          severity: warning
        annotations:
          summary: "Respons cek-kartu admin-be tidak memuat nis — struk menampilkan '-'"
          description: "kantin-be membaca nis dari /api/siswa/cek-kartu/{rfidUid}. Bila admin-be tidak mengirimnya, identitas siswa di struk hilang tanpa error. Lihat issue #537 / INTEGRATIONS.md §4.7."
```

### Status verifikasi alert (issue #505)

Yang **sudah** terbukti (2026-12-08, instance dev):

- `GET /actuator/prometheus` (Bearer token) → `200`, dan series berikut ada:

  ```
  integrasi_fail_open_total{adapter="token_blacklist"} 0.0
  integrasi_fail_open_total{adapter="aktivasi_cache"} 0.0
  ratelimit_bypass_total{reason="disabled"} 0.0
  ```

  Artinya nama metrik & label yang dipakai aturan alert di atas **benar**.

Yang **belum** terbukti: aturan alert belum pernah benar-benar menyala. Untuk
mengujinya, di staging:

1. Matikan Redis (`docker compose stop redis`) selama > 5 menit dengan traffic
   berjalan, lalu periksa di Prometheus:

   ```promql
   sum by (reason) (increase(ratelimit_bypass_total[5m]))
   sum by (adapter) (increase(integrasi_fail_open_total[5m]))
   ```

2. Pastikan alert `RateLimitBypassAktif` / `IntegrasiFailOpenAktif` berstatus
   **firing** dan notifikasinya sampai ke kanal yang dituju.

Catat hasilnya di checklist pra-rilis §F. Selama langkah ini belum dijalankan,
statusnya **belum diverifikasi** — jangan dianggap alert sudah berfungsi.

Catatan: `reason="redis_error"` baru muncul setelah kejadian pertama, jadi pada
instance yang sehat series itu memang tidak ada. Aturan `increase(...) > 0` tetap
benar (tidak ada data = tidak ada bypass), tetapi jangan menganggap "series tidak
ada" sebagai tanda scrape gagal — periksa `up{job="kantin-be"}` untuk itu.

## 4a. Auto-logout idle (semua peran)

Sesi idle diukur dari aktivitas terakhir yang tercatat di Redis. Nilai kunci
`idle:<issuer>:<jti>` adalah cap waktu epoch ms; TTL kunci tidak melebihi umur JWT.
Bila selisih waktu melewati `kantin.auth.idle-timeout-seconds`, filter JWT
menolak request dengan **401** berisi pesan "Sesi berakhir karena tidak ada
aktivitas ... detik". Endpoint `GET /api/auth/me` mengembalikan nilai batas itu
ke frontend sebagai `data.idleTimeoutSeconds`; frontend memakainya untuk
peringatan 60 detik sebelum logout dan mengirim heartbeat saat ada aktivitas.

Request yang bukan aktivitas pengguna — polling latar belakang dan cek sesi saat
tab kembali terlihat — **tidak** menyegarkan cap waktu. Klien menandainya dengan
header `X-Background-Poll: true`; filter JWT tetap menolak **401** bila sesi sudah
melewati batas, tetapi tidak memperbarui `idle:<issuer>:<jti>`. Tanpa penanda itu,
semua request ber-JWT dianggap aktivitas. Header ini tidak mengubah otorisasi:
klien yang salah mengirimnya paling jauh memperpendek sesinya sendiri.

| Konfigurasi | Default | Arti |
|---|---|---|
| `KANTIN_AUTH_IDLE_TIMEOUT_SECONDS` | `900` | 15 menit, dihitung sejak sesi terautentikasi pertama setelah login |

Redis mati bersifat fail-open, mengikuti keputusan pilot yang sama dengan
blacklist token. Konsekuensinya, saat Redis mati pengecekan idle tidak
ditegakkan di server; timer frontend tetap berjalan.

**Metrik (tindak lanjut review #463):**

| Metrik Prometheus | Arti | Ambang yang disarankan |
|---|---|---|
| `kantin_auth_idle_ditolak_total` | request dihentikan 401 karena idle | lonjakan tiba-tiba = batas terlalu pendek atau jam server bergeser |
| `kantin_auth_idle_fail_open_total` | pengecekan idle dilewati karena Redis gagal | **> 0 selama 5 menit** = auto-logout tidak sedang ditegakkan |

```yaml
      - alert: IdleFailOpenAktif
        expr: increase(kantin_auth_idle_fail_open_total[5m]) > 0
        labels:
          severity: warning
        annotations:
          summary: "Pengecekan idle dilewati (Redis gagal) — auto-logout tidak aktif"
```

**Batasan yang perlu diketahui (belum diperbaiki di PR ini):** idle dihitung dari
*request*, bukan dari interaksi pengguna. Selama FE masih mengirim request
berkala (polling status sesi, heartbeat, atau refresh data berkala) lebih rapat
dari batas idle, sesi tidak akan pernah kedaluwarsa. Sebelum menurunkan batas,
pastikan tidak ada polling ber-JWT dengan interval di bawah batas tersebut, atau
kecualikan endpoint polling dari penyegaran idle.

**Kunci sesi hilang (issue #506):** bila Redis di-`FLUSHALL`, kena eviction, atau
restart tanpa AOF, jejak sesi hilang. Sejak #506 skrip menolak token yang lebih
tua dari batas idle ketika kunci tidak ada (fail-closed), jadi kejadian ini
terlihat sebagai lonjakan `kantin_auth_idle_ditolak_total` bersamaan dengan
`redis_keyspace_evicted_keys`/restart Redis — bukan sebagai sesi yang diam-diam
diperpanjang.

**Pencabutan sesi (issue #469):** `POST /api/auth/cabut` menghapus kunci
`idle:<issuer>:<jti>` milik token yang dicabut, sehingga kunci tidak menumpuk
sampai JWT kedaluwarsa. Endpoint ini terbuka untuk semua peran terautentikasi —
kasir juga harus bisa mengakhiri sesinya sendiri, bukan hanya admin/TU.

Pencabutan **tidak** berlaku lintas aplikasi: token yang sama tetap sah di
layanan SKOOLIA lain sampai `exp`. Ini batasan yang disetujui untuk pilot;
pencabutan lintas aplikasi harus dikerjakan di penerbit token (`admin-be`), di
luar repo ini.

## 4b. Kapasitas memori Redis (issue #503)

Redis berjalan dengan `--maxmemory 256mb --maxmemory-policy noeviction`
(service `redis` di `docker-compose.yml`). Policy `noeviction` dipilih sadar:
eviction kunci `bl:*` akan menghidupkan token yang sudah dicabut. Konsekuensinya,
saat batas tercapai Redis **menolak tulis**, dan ketiga kontrol yang bergantung
padanya berjalan fail-open (§4). Alert ini adalah peringatan dini satu-satunya.

| Meter | Sumber | Arti |
|---|---|---|
| `redis_memory_used_bytes` | `redis_exporter` (`INFO memory`) | pemakaian saat ini |
| `redis_memory_max_bytes` | `redis_exporter` | batas `maxmemory` |

```promql
# Rasio pemakaian terhadap batas
redis_memory_used_bytes / redis_memory_max_bytes
```

```yaml
      - alert: RedisMemoriHampirPenuh
        expr: redis_memory_used_bytes / redis_memory_max_bytes > 0.8
        for: 10m
        labels:
          severity: warning
        annotations:
          summary: "Redis > 80% dari maxmemory selama 10 menit (issue #503)"
          description: "Dengan noeviction, Redis menolak tulis saat penuh sehingga rate limit, blacklist token, dan sesi idle fail-open. Periksa pertumbuhan kunci rl:* (satu kunci per identitas/IP) atau naikkan batas setelah memastikan RAM host cukup."
```

**Prasyarat — sekarang sudah ada di repo (#525):** metrik ini **tidak** diekspos
oleh `/actuator/prometheus`, jadi service `redis-exporter`
(`oliver006/redis_exporter`, port `127.0.0.1:9121`) ditambahkan ke
`docker-compose.yml` dan job scrape di §7 sudah diaktifkan. Password dikirim
lewat env `REDIS_PASSWORD`, bukan argumen proses (#509).

Verifikasi cepat:

```bash
docker compose up -d redis-exporter
curl -s 127.0.0.1:9121/metrics | grep -E '^redis_memory_(used|max)_bytes'
# redis_memory_max_bytes 2.68435456e+08  (= 256 MB; 0 berarti maxmemory tidak terbaca)
```

Bila exporter tidak berjalan, anggap alert ini **belum aktif** dan pantau
`INFO memory` dari luar Prometheus.

## 5. Konfigurasi

| Properti | Default | Fungsi |
|---|---|---|
| `management.endpoints.web.exposure.include` | `health,info,prometheus` | endpoint yang diekspos |
| `management.endpoint.health.probes.enabled` | `true` | `/liveness`, `/readiness` |
| `management.metrics.tags.application` | nama aplikasi | tag global tiap deret |
| `management.distributions.percentiles-histogram.http.server.requests` | `true` | histogram latensi HTTP |
| `kantin.metrics.public` (`KANTIN_METRICS_PUBLIC`) | `false` | `/actuator/prometheus` butuh token; set `true` untuk scrape tanpa JWT |

## 6. Kolam koneksi database (issue #435)
Micrometer otomatis mengekspos metrik Hikari. Yang relevan untuk mendeteksi
koneksi habis:

| Metrik | Arti |
|---|---|
| `hikaricp_connections_pending` | jumlah thread yang menunggu koneksi |
| `hikaricp_connections_active` | koneksi yang sedang dipakai |
| `hikaricp_connections_timeout_total` | percobaan ambil koneksi yang gagal |
Contoh alert:
```yaml
- alert: AntreanKoneksiDBPenuh
  expr: hikaricp_connections_pending{application="scholia-kantin"} > 5
  for: 2m
  labels:
    severity: warning
  annotations:
    summary: "Banyak request menunggu koneksi DB — cek query lambat / lock"
```
Bila alert ini bunyi, periksa query yang berjalan lama dan transaksi yang
menunggu `FOR UPDATE`. Batas waktunya diatur lewat `KANTIN_DB_STATEMENT_TIMEOUT`,
`KANTIN_DB_LOCK_TIMEOUT`, dan `KANTIN_DB_IDLE_TX_TIMEOUT` (transaksi yang
ditinggal idle diputus, issue #452).

### 6b. Metrik database sibuk (issue #452)

`hikaricp_connections_pending` hanya menunjukkan **antrean**; ia tidak bisa
membedakan "lambat" dari "gagal". Karena itu setiap respons 503 dari jalur
database juga dicatat sebagai counter:

| Metrik | Label `jenis` | Arti |
|---|---|---|
| `db_busy_total` | `query_timeout` | statement melewati `statement_timeout` (SQLState 57014) |
| `db_busy_total` | `lock` | menunggu kunci melewati `lock_timeout` (55P03) |
| `db_busy_total` | `deadlock` | deadlock PostgreSQL (40P01) |
| `db_busy_total` | `serialisasi` | serialization failure (40001) |
| `db_busy_total` | `koneksi` | kolam penuh **atau** DB tidak bisa dihubungi |
| `db_busy_total` | `lainnya` | kondisi transien lain (termasuk kapasitas ekspor penuh) |

Nilai label tak dikenal dinormalisasi ke `lainnya` agar kardinalitas terjaga.

```promql
# Laju 503 per jenis selama 5 menit terakhir
sum by (jenis) (increase(db_busy_total[5m]))
```

```yaml
- alert: DatabaseSibukMeningkat
  expr: sum(increase(db_busy_total[5m])) > 5
  for: 5m
  labels:
    severity: warning
  annotations:
    summary: "Request dijawab 503 karena database sibuk (issue #452)"
    description: "Lihat label jenis: query_timeout/lock = lambat atau kontensi; deadlock/serialisasi = logika transaksi; koneksi = kolam atau DB bermasalah."

- alert: DatabaseKoneksiBermasalah
  expr: sum(increase(db_busy_total{jenis="koneksi"}[5m])) > 0
  for: 2m
  labels:
    severity: critical
  annotations:
    summary: "Kolam koneksi habis atau DB tidak terjangkau"
    description: "Cek hikaricp_connections_pending, kesehatan DB, dan kredensial/TLS."
```

Setelah batas waktu aktif, kondisi berikut dijawab **503 + header `Retry-After`**
(bukan 500 generik). Semuanya aman diulang karena tap bersifat idempoten:

| Kondisi | Exception | Label `db_busy_total` |
|---|---|---|
| Query terlalu lama | `QueryTimeoutException` | `query_timeout` |
| Query dibatalkan `statement_timeout` (SQLState 57014) tapi tiba mentah dari driver | `UncategorizedSQLException` / `PSQLException` | `query_timeout` |
| Menunggu kunci terlalu lama | `CannotAcquireLockException` (55P03) | `lock` |
| Deadlock | `DeadlockLoserDataAccessException` (40P01) | `deadlock` |
| Serialization failure | `CannotSerializeTransactionException` (40001) | `serialisasi` |
| Kolam penuh / DB tidak terjangkau | `CannotGetJdbcConnectionException` (08006, 53300) | `koneksi` |
| Kapasitas ekspor penuh | `ServerBusyException` | `lainnya` |

Sejak issue #484, `GlobalExceptionHandler` juga memeriksa **SQLState** pada rantai
`cause` (`MetrikDatabaseSibuk.sqlState`), bukan hanya tipe exception Spring. Alasannya:
query yang dibatalkan `SET LOCAL statement_timeout` kadang tidak diterjemahkan Spring
menjadi `QueryTimeoutException`, melainkan tetap `UncategorizedSQLException` — dulu itu
jatuh ke 500 "Terjadi kesalahan pada server" (keluhan ekspor Excel laporan). SQLState
yang dianggap "coba lagi nanti": `57014`, `55P03`, `40P01`, `40001`, `53300`,
`08000`, `08001`, `08003`, `08006`. `DataAccessException` lain tetap 500 generik agar
detail SQL tidak bocor ke klien.

Log server menulis `Database sibuk (<NamaException>): permintaan dikembalikan 503`
tanpa detail SQL. Ekspor laporan memakai `SET LOCAL statement_timeout` sendiri
(`KANTIN_DB_STATEMENT_TIMEOUT_LAPORAN_MS`, default 30 dtk) agar laporan berat
tidak ikut batas 10 dtk milik jalur tap. Migrasi Flyway memakai koneksi
terpisah (`KANTIN_FLYWAY_URL/_USERNAME/_PASSWORD`) agar tidak terpotong batas
aplikasi.

## 7. Scrape config Prometheus

```yaml
scrape_configs:
  - job_name: kantin-be
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['kantin-be:8082']
  # Metrik kapasitas Redis (§4b, issue #503/#525). Service `redis-exporter`
  # ada di docker-compose.yml; tanpa job ini alert RedisMemoriHampirPenuh
  # tidak punya data.
  - job_name: redis
    static_configs:
      - targets: ['redis-exporter:9121']
```

Karena default-nya `KANTIN_METRICS_PUBLIC=false`, tambahkan `authorization`
bearer token pada scrape config. Set `KANTIN_METRICS_PUBLIC=true` hanya bila
endpoint memang boleh di-scrape tanpa autentikasi.
