# 🗄️ Panduan Dev — Database & Integration (kantin-be)

Bagian ini milik **Database & Integration** dalam pembagian kerja tim.
Mencakup: PostgreSQL, Entity & Relationship, Redis, MinIO/S3, Midtrans, dan
integrasi REST ke SKOOLIA (admin-be / mobile-be).

> **Status Fase 4 (Ledger): SELESAI & TERVERIFIKASI.**
> Migrasi `V2`–`V4` + 8 tabel domain. Lihat detail di
> [`docs/spesifikasi-fase4-ledger.md`](docs/spesifikasi-fase4-ledger.md).

---

## 1. Menyalakan Infrastruktur Dev

```bash
cp .env.example .env       # WAJIB sekali di awal
# isi DB_PASSWORD, SPRING_FLYWAY_PASSWORD & REDIS_PASSWORD di .env
# — tanpa itu `up` akan gagal
bash scripts/siapkan-secret-redis.sh   # buat .secrets/redis_password (0600)
docker compose up -d
docker compose ps          # pastikan postgres & redis "healthy"
```

Yang jalan: **PostgreSQL 18** (`127.0.0.1:5432`, db `kantin_db`) dan **Redis 7**
(`127.0.0.1:6379`, memakai `requirepass` dari berkas secret
`.secrets/redis_password`).

> **Sejak issue #522:** password Redis tidak lagi menjadi argumen proses.
> Sebelumnya compose menjalankan `redis-server ... --requirepass <password>`,
> sehingga nilainya terbaca di `docker inspect kantin-redis` dan di `ps` dalam
> container. Sekarang entrypoint `docker/redis/mulai-redis.sh` membaca berkas
> secret, menulis `redis.conf` di dalam container (mode 0600), lalu menjalankan
> `redis-server <path-conf>` — yang terlihat hanya path. Kalau berkas secret
> tidak ada atau kosong, container **menolak start** dengan pesan yang menyuruh
> menjalankan `scripts/siapkan-secret-redis.sh`. Berkas secret itu gitignored;
> jangan pernah menulis password langsung ke `docker-compose.yml`.
>
> **Rotasi password:** jalankan ulang `bash scripts/siapkan-secret-redis.sh`
> setiap kali `REDIS_PASSWORD` di `.env` diganti, lalu
> `docker compose up -d --force-recreate redis`. Berkas secret tidak ikut
> berubah sendiri; tanpa langkah ini Redis memakai password lama dan aplikasi
> gagal dengan `NOAUTH`.

> **Sejak issue #434:** tidak ada password default dan port hanya di-bind ke
> `127.0.0.1` (tidak terekspos ke LAN). Tanpa `DB_PASSWORD` / `REDIS_PASSWORD`,
> `docker compose up` berhenti dengan pesan jelas — ini **disengaja**
> (fail-closed), jangan ditambahkan fallback. Aplikasi lokal juga wajib memakai
> password Redis yang sama di `application-local.properties`
> (`spring.data.redis.password`).

> **Override compose: port tetap wajib `127.0.0.1` (issue #504).** Beberapa mesin
> dev memakai berkas override (`docker-compose.override.yml`,
> `docker-compose.apps.yml`, biasanya di `_local-run/` yang berada **di luar
> repo**). Ingat: `ports: !override` **mengganti** mapping, bukan menambah.
> Menulis `"6379:6379"` di sana membuka Redis ke semua antarmuka dan membatalkan
> pengamanan #434 — `requirepass` lalu menjadi satu-satunya penghalang bagi
> perangkat lain di LAN/VPN. Tulis ulang dengan host loopback:
>
> ```yaml
> services:
>   redis:
>     ports: !override
>       - "127.0.0.1:6379:6379"
>   postgres:
>     ports: !override
>       - "127.0.0.1:55432:5432"
> ```
>
> Verifikasi di mesin itu — hasilnya harus `127.0.0.1`, bukan `0.0.0.0`:
>
> ```bash
> docker port kantin-redis      # 6379/tcp -> 127.0.0.1:6379
> docker port kantin-postgres   # 5432/tcp -> 127.0.0.1:55432
> ```
>
> `ComposePortLoopbackTest` menjaga berkas compose yang **di-track** tetap
> loopback (uji ini gagal bila ada `"6379:6379"` di repo). Sejak **#539** uji
> yang sama juga memeriksa `_local-run/*.yml` **bila direktori itu ada**, jadi
> mesin dev ikut terjaga — termasuk service `kantin-minio` yang menambahkan
> port 9000 (S3 API) dan 9001 (console admin). Di CI direktori itu tidak ada,
> sehingga bagian tersebut di-skip; pemeriksaan `docker port` di atas tetap
> perlu dijalankan per mesin — atau jalankan `bash scripts/cek-port-loopback.sh`,
> yang memeriksa `kantin-redis`, `kantin-postgres`, **dan `kantin-minio`**
> sekaligus dan keluar dengan status 1 bila ada port terbuka ke `0.0.0.0`.

> **Sejak issue #433 (peran DB least-privilege):** container membuat **dua role**
> lewat `scripts/peran-db/buat-peran.sql` — `kantin_owner` (DDL, dipakai Flyway)
> dan `kantin_app` (DML saja, dipakai aplikasi). User `kantin` hanyalah role
> bootstrap/superuser container dan **tidak** dipakai aplikasi. Script init hanya
> berjalan saat volume data **kosong**, jadi setelah menarik perubahan ini pada
> mesin yang sudah punya data:
>
> ```bash
> docker compose down -v && docker compose up -d   # dev: reset total (data hilang)
> # atau, pertahankan data: jalankan buat-peran.sql manual — docs/database-role.md §4b
> ```
>
> Config lokal: `spring.datasource.username=kantin_app`,
> `spring.flyway.user=kantin_owner` (lihat `application-local.properties.example`).

```bash
docker compose down        # stop (data tetap)
docker compose down -v     # stop + hapus data
```

---

## 2. Konfigurasi Lokal

```bash
cp src/main/resources/application-local.properties.example \
   src/main/resources/application-local.properties
```

Lalu isi nilai `<GANTI_...>` di `application-local.properties`.
File ini **sudah di-`.gitignore`** — jangan pernah commit kredensial.

Profil **tidak** lagi ber-default ke `local` (issue #560) — aplikasi wajib
disetel profilnya secara eksplisit, agar deployment yang lupa env var tidak
diam-diam berjalan sebagai profil dev:

```bash
SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run
```

Port aplikasi: **8082** (admin-be 8081, agar tidak bentrok).

### Data seed dev (untuk FE)

`application-local.properties.example` **tidak** lagi mendaftarkan folder seed:

```properties
spring.flyway.locations=classpath:db/migration
spring.flyway.ignore-migration-patterns=*:missing
```

Artinya `./mvnw spring-boot:run` hanya menerapkan migrasi skema; data dummy
**tidak** ikut dimuat. Seeder `db/seed/R__seed_dev.sql` dijalankan manual saat
kamu memang butuh dataset demo:

```bash
psql -h localhost -U kantin -d kantin_db -f src/main/resources/db/seed/R__seed_dev.sql
```

Kenapa tidak otomatis lagi: file itu Flyway *repeatable migration*, jadi
dijalankan ulang setiap isinya berubah — dan hampir setiap PR menyentuhnya
(menu, foto, istilah, alamat). Isi seeder sendiri meng-`TRUNCATE` semua tabel
lalu menulis ulang 36 transaksi bertanggal `current_date - n`. Akibatnya data
dev terhapus dan transaksi dummy "baru" muncul lagi setiap hari, termasuk jam
yang belum terjadi. Sekarang seeder hanya jalan saat diminta.

Isi dataset (dummy deterministik, supaya FE **tidak perlu mock**): 2 sekolah,
24 menu, 19 siswa, 6 sesi kasir (2 terbuka), 36 transaksi (1 void),
saldo/HPP/stok, setoran TU, pengaturan kantin. Tenant `sekolah_id = 10` ikut
diisi karena form login `kantin-fe` mengirim angka itu langsung di kode — tanpa
data di tenant tersebut semua layar FE tampak kosong walau endpoint sudah
membalas 200.

`spring.flyway.ignore-migration-patterns=*:missing` wajib ada karena DB dev yang
pernah memuat seeder sudah mencatat `R__seed_dev.sql` di `flyway_schema_history`;
tanpa baris itu Flyway menolak start dengan *"Detected applied migration not
resolved locally"*. CI dan seluruh `@SpringBootTest` tidak terpengaruh —
`SeedDevIT` mendaftarkan lokasi seed sendiri.

Ingin mulai bersih? Drop database lokal lalu start ulang (hanya migrasi), dan
jalankan seeder manual bila perlu.

Seed juga membuat tabel **`dev_pengguna`** (hanya ada di lokal, bukan migrasi)
berisi 8 akun login dev dengan password `Kantin#2026`: `kepsek1`, `tu1`,
`bendahara1`, `pengelola1`, `kasir1` (sekolah 1), `tu2` (sekolah 2), serta
`kasir10` & `bendahara10` (sekolah 10 — tenant default form login FE).
`sekolah_id` di body login **diabaikan**: tenant selalu diambil dari akun, jadi
memakai tenant lain butuh akun di tenant tersebut.
Login dengan username/password asal-asalan ditolak `401` — lihat
`docs/demo-e2e-kasir.md` §4.

---

## 3. Skema Database — Aturan Wajib

| Aturan | Keterangan |
|---|---|
| **Flyway, bukan Hibernate** | `spring.jpa.hibernate.ddl-auto=none`. Semua perubahan skema lewat file migrasi baru di `src/main/resources/db/migration/` |
| **Nama file** | `V<n>__<Deskripsi>.sql` (contoh: `V2__TabelLedger.sql`) |
| **Jangan edit migrasi lama** | Migrasi yang sudah di-commit bersifat *immutable* — buat file baru |
| **DB terpisah** | Kantin punya DB sendiri, **tidak** menyatu dengan admin-be (ADR-0001) |

Saat ini baru ada `V1__Baseline.sql` (ext `pgcrypto`). Tabel domain dimulai di **Fase 4** (lihat `architecture/MODULE-MAP.md`).

---

## 4. Redis — Satu Larangan Keras

Redis dipakai untuk: cache umum, blacklist token, rate limit.

> ⛔ **DILARANG** meng-cache **status blokir kartu** (PRD §11.11, AGENTS.md §10).
> Blokir kartu wajib diperiksa langsung ke server pada **setiap tap**.
> Cache status blokir = siswa bisa tetap belanja walau kartunya sudah diblokir.

---

## 5. MinIO / S3

Dipakai untuk nota barang masuk & foto stok. Helper: `helper/S3Storage.java`.

MinIO lokal — **port wajib `127.0.0.1`** dan kredensial **lewat berkas secret**
(issue #539 + #541, lanjutan #434/#504):

```bash
# Port: console admin (9001) tidak punya rate-limit/fail2ban. Membuka ke
# 0.0.0.0 membuat siapa pun di LAN/VPN bisa mencoba kredensial.
# Kredensial: JANGAN pakai `-e MINIO_ROOT_PASSWORD=...` maupun default
# minioadmin — keduanya terbaca lewat `docker inspect`. Pakai berkas secret:
bash scripts/siapkan-secret-minio.sh   # .secrets/minio_root_user + minio_root_password (0600)
# Mount HANYA dua berkas itu, jangan seluruh .secrets/: direktori yang sama
# menyimpan password Redis (#522), dan container MinIO tidak perlu membacanya.
docker run -d --name kantin-minio \
  -p 127.0.0.1:9000:9000 -p 127.0.0.1:9001:9001 \
  -v "$PWD/.secrets/minio_root_user:/run/secrets/minio_root_user:ro" \
  -v "$PWD/.secrets/minio_root_password:/run/secrets/minio_root_password:ro" \
  -e MINIO_ROOT_USER_FILE=/run/secrets/minio_root_user \
  -e MINIO_ROOT_PASSWORD_FILE=/run/secrets/minio_root_password \
  chainguard/minio@sha256:f6ecf956e424c4c2e1fc441a1066a49bf6fc941712572799185bc9670a595990 \
  server /data --console-address ":9001"
```

> **Image dipatok digest (issue #542).** `image:` wajib `@sha256:...`, bukan tag:
>
> 1. MinIO Community Edition sejak Okt 2025 **source-only** dan repo-nya
>    diarsipkan (Apr 2026); image resmi `minio/minio` sudah dihapus dari Docker
>    Hub, jadi tag apa pun tidak bisa diandalkan.
> 2. Image sebelumnya (`cleanstart/minio`) tidak punya metadata OS maupun
>    buildinfo modul Go → Trivy melaporkan *"Not scanned"*, sehingga gate CI
>    hijau **tanpa data**. `chainguard/minio` = build ulang dari sumber (versi +
>    commit terbaca di `minio --version`) di atas Wolfi, jadi paket OS-nya
>    benar-benar dipindai.
>
> Digest yang sama dipakai di `.github/workflows/ci.yml` (`MINIO_IMAGE`) dan
> `_local-run/docker-compose.apps.yml`; `ComposeImageDigestTest` gagal bila
> ketiganya berbeda. **Menaikkan versi:** `docker pull chainguard/minio:latest`
> → `docker image inspect --format '{{index .RepoDigests 0}}' chainguard/minio:latest`
> → perbarui `MINIO_IMAGE`, compose, dan blok ini → jalankan ulang
> `docker compose up -d --force-recreate kantin-minio` → buktikan dengan
> `docker inspect kantin-minio --format '{{.Image}}'`.
>
> Image ini hanya membawa coreutils + bash (tanpa `wget`/`curl`/`grep`), jadi
> healthcheck compose memakai `bash /dev/tcp` + HTTP GET ke
> `/minio/health/live`. Bila menulis healthcheck sendiri: `$var` di dalam
> perintah harus di-escape `$$var`, kalau tidak Compose menggantinya jadi
> string kosong.

> **Jangan tambahkan `user: root`.** `chainguard/minio` sudah berjalan non-root
> (uid `65532`); menimpanya menjadi root hanya memperlebar dampak bila terjadi
> RCE. Bila volume lama bermasalah permission, perbaiki sekali dengan
> `docker run --rm -v <volume>:/data alpine chown -R 65532:65532 /data`.
> `ComposePortLoopbackTest` dan `scripts/cek-port-loopback.sh` menegakkan dua
> aturan ini untuk service MinIO.

**Provisioning bucket + user aplikasi (issue #540).** Aplikasi **tidak** lagi
membuat bucket otomatis (`minio.buat-bucket-otomatis` default `false`) agar
kredensial aplikasi bisa least-privilege. Buat bucket dan user aplikasi sekali
dengan kredensial admin MinIO (console `http://localhost:9001` atau `mc`):

```bash
# Nilai root dibaca dari berkas secret, jangan ditulis di sini.
mc alias set lokal http://127.0.0.1:9000 "$(cat .secrets/minio_root_user)" "$(cat .secrets/minio_root_password)"
mc mb --ignore-existing lokal/kantin

cat > /tmp/kantin-app.json <<'JSON'
{
  "Version": "2012-10-17",
  "Statement": [
    { "Effect": "Allow",
      "Action": ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"],
      "Resource": ["arn:aws:s3:::kantin/sekolah-*"] }
  ]
}
JSON
mc admin policy create lokal kantin-app /tmp/kantin-app.json
mc admin user add lokal "$MINIO_ACCESS_KEY" "$MINIO_SECRET_KEY"
mc admin policy attach lokal kantin-app --user "$MINIO_ACCESS_KEY"
```

Isi `MINIO_ACCESS_KEY`/`MINIO_SECRET_KEY` aplikasi dengan user di atas (bukan
root MinIO; `.secrets/minio_root_*` hanya untuk container). Policy sengaja hanya
`GetObject`/`PutObject`/`DeleteObject` pada objek `sekolah-*` — tanpa hak bucket
(`CreateBucket`, `ListAllMyBuckets`), sehingga aplikasi tidak bisa membuat/menghapus
bucket. `DeleteObject` diperlukan agar foto lama benar-benar terhapus saat diganti
(issue #546). Untuk lokal tanpa user terpisah, `MINIO_AUTO_CREATE_BUCKET=true` boleh
dipakai sebagai jalan pintas (membuat bucket `kantin` saat unggah pertama).

**Retensi objek (issue #546).** Semua foto menu/siswa memakai nama UUID, sehingga
tanpa penghapusan objek lama kuota bucket tumbuh monoton. Sejak #546:

- `StorageService.hapus(sekolahId, path)` menghapus satu objek dengan validasi tenant
  yang sama seperti `buka()` (tenant lain ⇒ 404). Saat `fotoUrl` menu/siswa diganti
  atau dikosongkan, service memanggil `hapusFotoLama()` **setelah** perubahan
  tersimpan (best-effort: kegagalan storage dicatat WARNING, update tetap berhasil).
- Pasang lifecycle rule bucket sebagai jaring pengaman untuk objek yatim (mis. hasil
  unggahan sebelum #546 atau unggahan yang gagal disimpan ke DB). Jalankan sekali
  dengan kredensial admin MinIO:

```bash
mc ilm add lokal/kantin --expiry-days 365 --prefix "sekolah-"
```

  `--prefix` adalah **prefix literal, bukan glob**: `sekolah-` cocok dengan kunci
  `sekolah-<id>/...` semua tenant, sedangkan `sekolah-/` tidak akan mengenai satu
  objek pun (rule tampak terpasang tetapi tidak meng-expire apa pun). Rule ini
  mengenai **semua** objek berawalan `sekolah-`, termasuk folder `nota`, dan tidak
  tahu apakah objek masih dirujuk DB — foto yang tidak pernah diganti dan lebih tua
  dari `--expiry-days` juga ikut terhapus. Sesuaikan batas dengan kebijakan retensi
  sekolah. Menambah aturan kedua tanpa prefix tidak memperpanjang retensi `nota`
  karena objeknya tetap cocok dengan aturan `sekolah-`; bila `nota` wajib lebih
  lama, pisahkan dengan filter yang tidak tumpang tindih (mis. filter tag atau
  bucket/prefix terpisah) dan verifikasi daftar aturan lewat `mc ilm ls lokal/kantin`.
  Rule ini hanya berlaku di MinIO lokal yang diprovisioning — di luar repo, pastikan
  bucket produksi memiliki lifecycle rule setara dan buktikan lewat
  `mc ilm ls lokal/kantin`.

**`MINIO_URL_FINAL` — biarkan kosong (issue #545).** Bila diisi, `StorageService`
mengembalikan URL absolut dan FE memakainya langsung, sehingga gambar diambil dari
MinIO dan **melewati** `/api/storage/file` — satu-satunya penegak isolasi tenant.
URL itu hanya berfungsi bila bucket public-read: seluruh objek (termasuk `nota` dan
foto siswa) bisa dibaca siapa pun yang tahu path-nya, tanpa kedaluwarsa. Biarkan
kosong (default `.env.example`) agar gambar tetap dirender lewat
`/api/storage/file?path=…`.

**Rotasi password.** Jalankan ulang `bash scripts/siapkan-secret-minio.sh`
setelah mengganti `MINIO_ACCESS_KEY`/`MINIO_SECRET_KEY`, lalu buat ulang
container-nya: `docker compose up -d --force-recreate kantin-minio` (atau
`docker rm -f kantin-minio` bila memakai `docker run`). Berkas secret tidak ikut
berubah sendiri; tanpa langkah ini MinIO tetap memakai kredensial lama dan unggah
gagal `403`.

Verifikasi — perintah ini **tidak boleh** menampilkan password:

```bash
docker inspect kantin-minio --format '{{json .Config.Env}}'
# ["MINIO_ROOT_USER_FILE=/run/secrets/minio_root_user","MINIO_ROOT_PASSWORD_FILE=...", ...]
```

Di profil non-dev (semua profil di luar `local,test,demo,loadtest`),
`PemeriksaKredensialStorage` menolak start bila `minio.access-key`/
`minio.secret-key` kosong atau masih placeholder — tanpa itu aplikasi diam-diam
memakai `LocalStorage` dan nota hilang saat container dibuat ulang (issue #541).

**Fallback `LocalStorage` tidak persisten (issue #547).** Bila MinIO tidak
dikonfigurasi, unggahan ditulis ke `minio.upload-dir` (default
`./tmp/kantin-uploads`, env `MINIO_UPLOAD_DIR`). Di container direktori itu ada di
dalam container dan **hilang saat container dibuat ulang**. Karena itu:

- di profil non-dev, `LocalStorage` mencatat **WARNING** yang menyebut path
  absolutnya dan bahwa berkas tidak persisten;
- untuk deployment container, arahkan `MINIO_UPLOAD_DIR` ke volume yang di-mount
  (mis. `MINIO_UPLOAD_DIR=/data/uploads` + volume di `/data/uploads`), atau
  konfigurasikan MinIO supaya fallback tidak dipakai sama sekali.

---

## 6. Integrasi SKOOLIA (REST internal)

Aturan: **semua panggilan lintas-sistem wajib lewat `service/integrasi/`** —
tidak boleh dipanggil langsung dari controller atau service domain
(AGENTS.md §6, CONVENTIONS.md).

Syarat transport: `base-url` adapter **wajib `https://`** untuk host
non-loopback (issue #561) — token Bearer/HMAC dan data siswa tidak boleh lewat
plaintext. `PemeriksaIntegrasiProduksi` menolak start bila ada adapter aktif
dengan `http://` ke host selain `localhost`/`127.0.0.1`/`[::1]`.

| Target | Kegunaan | Status |
|---|---|---|
| `admin-be` | Buku Kas (posting penjualan/belanja), data siswa | ⛔ tergantung Q1, Q3 |
| `mobile-be` | Identitas ortu, push notification | ⛔ tergantung Q2, Q5 |
| callback-be | Callback top-up online | ⛔ tergantung Q4 |

### ⚠️ Dua temuan penting (hasil verifikasi ke repo admin-be)

**1. Klaim JWT ≠ seperti tertulis di `INTEGRATIONS.md`.**
Token yang diterbitkan admin-be **hanya** berisi `sub` (username), `typ`, `jti`,
`iat`, `exp` — **tidak ada** `sekolah_id` maupun `role`.
➡️ kantin-be belum bisa mengambil tenant/role dari JWT. Perlu endpoint API
internal **atau** minta admin-be menambah klaim. Ini memperkuat urgensi **Q1 & Q7**.

**2. Idempotency Buku Kas.**
`BukuKasService.catatTransaksi()` memang selalu `save` tanpa cek duplikat,
**tetapi** `BukuKasSekolahRepository` sudah punya
`existsByReferensiIdAndReferensiModul(...)`. Jadi kantin-be tetap harus menjaga
idempotency sendiri, dan bisa memakai pola pengecekan itu tanpa menunggu
perubahan di admin-be.

---

## 7. Membangun & Menjalankan

```bash
./mvnw clean package          # build + test
./mvnw clean package -DskipTests
./mvnw spring-boot:run
```

Docker:

```bash
docker build -t kantin-be:local .
```

### Catatan Git Bash (MSYS) di Windows

Pembungkus `./mvnw` versi shell bisa gagal dengan
`ClassNotFoundException: org.codehaus.plexus.classworlds.launcher.Launcher`
karena MSYS mengubah path. Pakai salah satu:

```bash
# Opsi A — PowerShell / CMD
.\mvnw.cmd clean compile

# Opsi B — Git Bash: jalankan Maven langsung dengan path Windows
MVN_DIR="C:/Users/<user>/.m2/wrapper/dists/apache-maven-3.9.12/<hash>"
PROJ="D:/path/ke/kantin-be"
java -classpath "$MVN_DIR/boot/plexus-classworlds-2.9.0.jar" \
  "-Dclassworlds.conf=$MVN_DIR/bin/m2.conf" \
  "-Dmaven.home=$MVN_DIR" \
  "-Dmaven.multiModuleProjectDirectory=$PROJ" \
  org.codehaus.plexus.classworlds.launcher.Launcher clean compile
```

---

## 8. Checklist Sebelum Push

- [ ] Tidak ada kredensial di file yang di-commit
- [ ] Perubahan skema = file migrasi baru (bukan edit file lama)
- [ ] Panggilan lintas-sistem lewat `service/integrasi/`
- [ ] Status blokir kartu **tidak** di-cache
- [ ] `./mvnw clean package` hijau

## 9. Aturan Integration Test (IT) — Wajib Mandiri

CI pernah merah padahal kode tidak berubah (PR #327): `StokMinimumSinkronIT` menulis
`menu` untuk sekolah 2 sementara `@BeforeEach`-nya hanya membuat sekolah 1, dan
`IsolasiTenantLockIT` memakai `aktor_id = 1` pada `riwayat_stok` tanpa membuat baris
`pengguna`. Keduanya hanya lolos bila kelas lain kebetulan jalan lebih dulu, sehingga
hasil CI bergantung pada urutan `filesystem` yang bisa berbeda tiap run.

Aturan yang berlaku sekarang:

1. **Setiap IT menyiapkan sendiri semua baris induk yang dipakai** (`sekolah`,
   `pengguna`, `siswa`, `menu`, `kategori_menu`) lewat `FixtureInduk`. Jangan
   mengandalkan sisa data kelas IT lain. Insert-nya memakai `ON CONFLICT DO NOTHING`
   sehingga aman dipanggil berulang.
2. **Jangan mengandalkan urutan kelas.** `runOrder` Failsafe diset `alphabetical`
   (deterministik): kalau ada ketergantungan urutan, kegagalan selalu muncul dan bisa
   direproduksi, bukan gagal-acak.
3. **Uji kelas yang tersentuh satu per satu** sebelum push:
   `./mvnw -o verify -Dit.test='NamaIT' -DfailIfNoTests=false`.
4. **Workflow `it-urutan-acak-nightly.yml`** menjalankan seluruh suite dengan urutan
   acak setiap malam untuk menangkap ketergantungan urutan baru lebih awal.

Kalau CI gagal di kelas yang tidak ada hubungannya dengan perubahanmu, curigai dulu
ketergantungan urutan seperti di atas sebelum menuduh kode.

## 10. Aturan Arsitektur (ArchUnit)

`ArsitekturTenantArchTest` menegakkan aturan isolasi tenant (OWASP A01): setiap
`@RestController` — kecuali `AuthController` dan `DevLoginController` yang berjalan
sebelum token ada — **wajib** menyentuh `TenantContext`. `sekolahId` tidak boleh
berasal dari klien.

Menambah controller baru tanpa `TenantContext.sekolahIdWajib()` akan menggagalkan
build dengan pesan `Architecture Violation`. Kalau perlu pengecualian baru, tambahkan
alasannya di test tersebut — jangan mematikan aturannya.
