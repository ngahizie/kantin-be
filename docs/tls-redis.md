# TLS & Topologi Redis (issue #502)

Keputusan **opsi B** (syarat topologi) plus penjaga startup, bukan TLS aktif
sekarang. Dokumen ini mencatat alasannya, apa yang ditegakkan kode, dan resep
bila kelak TLS wajib.

Temuan asal: **SEC-R02** audit lapisan Redis 2026-12-07 (OWASP A04:2025
Cryptographic Failures).

---

## 1. Keputusan

**Redis wajib berada di mesin yang sama atau VPC privat yang sama dengan
aplikasi, dan port-nya tidak dipublikasikan.** TLS **wajib** begitu koneksi
melewati jaringan bersama (host lain, managed Redis, VPC bersama, service k8s).

Diperkuat penjaga start `PemeriksaRedis`: host Redis non-loopback tanpa TLS
**menggagalkan start**, kecuali operator menulis opt-out eksplisit
`kantin.redis.izinkan-plaintext-non-lokal=true`.

Alasan tidak mengaktifkan TLS hari ini:

- `docker-compose.yml` mempublikasikan Redis hanya ke `127.0.0.1:6379`; jalur
  data tidak melewati NIC. Penyerang yang bisa menyadap loopback sudah punya
  eksekusi kode di mesin itu — dan saat itu `.env` juga terbaca.
- Biaya TLS nyata: siklus sertifikat (CA, renewal, rotasi), keputusan
  `tls-auth-clients`, healthcheck compose, serta `redis_exporter`/alat backup
  yang ikut harus TLS. Semua itu untuk manfaat nol pada topologi sekarang.

Alasan tetap ada penjaga: dokumen tidak bereaksi. Tanpa penjaga, Redis yang
dipindah ke host lain berjalan plaintext tanpa satu pun sinyal — kelas
kegagalan senyap yang sama dengan issue #501.

**Pemicu tinjau ulang ke TLS wajib:** Redis tidak lagi loopback, atau naik dari
pilot satu sekolah. Saat itu penjaga dibalik menjadi "TLS wajib".

## 2. Yang dipertaruhkan

Tanpa TLS, yang melintas plaintext bukan hanya isi cache, tetapi **password
Redis**. Dengan password itu penyerang dapat:

- menghapus `bl:<sha256>` → token yang sudah dicabut berlaku lagi sampai `exp`;
- menulis `rl:*` → rate limit per identitas mati;
- menulis `idle:*` → auto-logout tidak ditegakkan.

## 3. Perilaku penjaga

| Kondisi | Perilaku |
|---|---|
| Host loopback (`localhost`, `127.0.0.1`, `::1`) | boleh plaintext (DEBUG) |
| Host non-loopback + TLS aktif (`ssl.enabled=true`, `ssl.bundle` diset, atau URL `rediss://`) | lolos (INFO) |
| Host non-loopback + plaintext + opt-out eksplisit | lolos + WARN |
| Host non-loopback + plaintext tanpa opt-out | **start gagal** (`IllegalStateException`) |

Properti terkait (`application.properties`):

```properties
spring.data.redis.ssl.enabled=${REDIS_SSL_ENABLED:false}
kantin.redis.izinkan-plaintext-non-lokal=${KANTIN_REDIS_IZINKAN_PLAINTEXT_NON_LOKAL:false}
```

Bila deployment memakai `spring.data.redis.url`, properti itu **menang** atas
`host`/`port`/`password` (Boot memakai URL apa adanya, dan skema `rediss://`
memicu `useSsl()`). Penjaga membaca host dan skema dari URL: `redis://host-remote`
tetap **ditolak**, `rediss://host-remote` lolos, dan URL yang tidak bisa dibaca
diperlakukan sebagai host non-loopback (fail-closed).

Penjaga **tidak** bisa membedakan "VPC privat satu host" dari "jaringan
bersama"; karena itu default-nya menolak, dan pengecualian harus ditulis
operator di tiket deploy. Ini konsisten dengan opt-in `#501`.

> Catatan operasional: bila aplikasi ikut dijalankan sebagai container di
> jaringan compose yang sama (`REDIS_HOST=redis`), host-nya bukan loopback
> sehingga penjaga menuntut TLS atau opt-out. Jalur itu memang privat, tetapi
> kode tidak bisa membedakannya dari host remote — tulis opt-out di tiket
> deploy, atau arahkan Redis ke loopback (`127.0.0.1`).

## 4. Bila kelak TLS diaktifkan (opsi A)

Fakta terverifikasi 2026-12-09 pada `redis:7-alpine` (Redis 7.4.11):

- Image resmi **mendukung TLS**: server start dengan `--tls-port` dan log
  `Ready to accept connections tls`.
- Default `tls-auth-clients` adalah **yes**: klien wajib membawa sertifikat
  klien; tanpa itu koneksi ditutup server.
- Validasi CA bekerja: CA salah → `certificate verify failed`.

Langkah minimum:

1. Sertifikat server dengan SAN sesuai host yang dipakai klien.
2. Redis: `--port 0 --tls-port 6380 --tls-cert-file ... --tls-key-file ...
   --tls-ca-cert-file ...`, plus keputusan sadar `--tls-auth-clients no`
   (server-auth saja) **atau** sediakan sertifikat klien di aplikasi.
3. Aplikasi: `REDIS_SSL_ENABLED=true`, `REDIS_PORT=6380`, dan bundle CA privat
   lewat `spring.data.redis.ssl.bundle` (mis. `spring.ssl.bundle.pem.*`).
4. Healthcheck compose dan alat operasional (`redis-cli`, backup,
   `redis_exporter` untuk alert #503) ikut memakai TLS. Healthcheck tetap
   memakai `REDISCLI_AUTH` (#509) — jangan kembali ke `-a` saat menambahkan
   flag `--tls`/`--cacert`, karena argumen proses bisa dibaca dari `ps`.

> ⚠️ **Verifikasi hostname tidak otomatis.** Bytecode `LettuceConnectionConfiguration`
> Spring Boot 4.0.2 hanya menyetel `keyManager`, `trustManager`, cipher, dan
> protokol — **tidak** menyetel `endpointIdentificationAlgorithm`. Tanpa
> customizer, sertifikat dari CA tepercaya **untuk hostname lain** tetap
> diterima. Bila TLS diaktifkan, tambahkan
> `LettuceClientOptionsBuilderCustomizer` yang menyetel
> `SslOptions.builder().sslParameters(...)` dengan
> `setEndpointIdentificationAlgorithm("HTTPS")`, lalu uji dengan sertifikat
> hostname salah (harus gagal).

## 5. Membuktikan

Penjaga (tanpa Redis):

```bash
# password terisi, host remote, plaintext -> start gagal
SPRING_PROFILES_ACTIVE=prod REDIS_HOST=redis.internal \
  ./mvnw -o surefire:test -Dtest=PemeriksaRedisTest
```

TLS server (bila opsi A diambil), ringkas:

```bash
mkdir -p tmp/tls-redis && cd tmp/tls-redis
openssl req -new -x509 -days 3650 -nodes -out ca.crt -keyout ca.key -subj "/CN=Kantin Redis CA"
openssl req -new -nodes -out server.csr -keyout server.key -subj "/CN=localhost"
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
  -out server.crt -days 3650 \
  -extfile <(printf "subjectAltName=DNS:localhost,IP:127.0.0.1")

docker run --rm -d --name redis-tls -p 127.0.0.1:16380:6380 \
  -v "$PWD:/tls:ro,z" redis:7-alpine redis-server \
  --port 0 --tls-port 6380 --tls-auth-clients no \
  --tls-cert-file /tls/server.crt --tls-key-file /tls/server.key \
  --tls-ca-cert-file /tls/ca.crt

# bukti berhasil
docker run --rm --network host -v "$PWD:/tls:ro,z" redis:7-alpine \
  redis-cli --tls --cacert /tls/ca.crt -h 127.0.0.1 -p 16380 ping
# -> PONG

# bukti gagal (CA salah harus ditolak, bukan trust-all)
docker run --rm --network host -v "$PWD:/tls:ro,z" redis:7-alpine \
  redis-cli --tls --cacert /tls/ca-palsu.crt -h 127.0.0.1 -p 16380 ping
# -> SSL_connect failed: certificate verify failed
```

Catatan: mount `:z` diperlukan di Fedora dengan SELinux enforcing; tanpa label
itu Redis gagal membaca sertifikat (`Permission denied`).
