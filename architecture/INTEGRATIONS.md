# 🔌 INTEGRATIONS.md — Peta Integrasi `kantin-be` dengan SKOOLIA

> Semua panggilan lintas-sistem **WAJIB** melewati lapisan `service/integrasi/`. Tidak ada kode di modul lain yang boleh memanggil SKOOLIA langsung.
>
> Sumber analisa: pembedahan repo SKOOLIA yang di-clone (`admin-be`). Nomor baris bisa bergeser — verifikasi ulang saat implementasi.

---

## 1. Ikhtisar Arsitektur Integrasi

```
┌─────────────────────── SKOOLIA (sumber kebenaran identitas) ───────────────────────┐
│  admin-be    : user staf, role, sekolah, siswa+rfid_uid, Buku Kas, SekolahBalance   │
│  mobile-be   : user ortu, relasi ortu–anak, push notification                       │
│  callback-be : callback payment gateway (top-up online)                             │
│  internal-be : aktivasi modul & fee platform                                        │
└────────────────────────────────────────────────────────────────────────────────────┘
              ▲  verifikasi JWT (public key RS256)  ▲  REST API internal
              │                                    │
                          ┌───────────────────────┐
                          │      kantin-be        │
                          │  ledger, transaksi,   │
                          │  menu, stok, HPP,     │
                          │  sesi kasir, limit,   │
                          │  blokir, Kartu Tamu   │
                          └───────────────────────┘
```

**Prinsip:** kantin-be **memanggil** SKOOLIA via REST (bukan akses DB bersama). Identitas *dibaca*, data kantin *dimiliki* kantin-be.

---

## 2. Autentikasi (JWT RS256)

- kantin-be **TIDAK punya login sendiri** (PRD §4.1).
- Terima JWT dari dua penerbit:
  | Penerbit | Untuk siapa | Public key |
  |---|---|---|
  | `admin-be` | staf sekolah (petugas, pengelola, TU, bendahara, admin, kepsek) | ⛔ **PERLU KONFIRMASI** (path/endpoint) |
  | `mobile-be` | orang tua | ⛔ **PERLU KONFIRMASI** (repo belum ada di clone) |
- Verifikasi pakai `jjwt` 0.12.6, algoritma **RS256**. **Fallback HS256 DILARANG** di production.
- Klaim yang dipakai: `user_id`, `sekolah_id`, `role` (bentuk persisnya diadaptasi lewat `KlaimResolver`).
- Implementasi: `KantinJwtDecoder` (RS256, gagal-tertutup bila key kosong) + filter JWT.

> 🟡 **DIIMPLEMENTASI (adaptasi Q1/Q2).** Fondasi auth **sudah jalan** — decoder
> toleran terhadap klaim yang tersedia & memanggil `GET /api/auth/me` admin-be untuk
> melengkapi identitas bila klaim absen. Yang **masih perlu**: **public key RS256
> produksi** admin-be & mobile-be (dev memakai keypair temporary). Lihat
> [`OPEN-QUESTIONS.md`](./OPEN-QUESTIONS.md) Q1/Q2 & [#164](https://github.com/ngahizie/kantin-be/issues/164).

---

## 3. Buku Kas (`admin-be`)

### 3.1 API yang dipanggil
```
BukuKasService.catatTransaksi(
    Sekolah sekolah, LocalDateTime tanggal, TipeTransaksi tipe,
    String kategori, BigDecimal jumlah, MetodePembayaran metode,
    String keterangan, [String sumberDana,] String refId, String refModul
)
```

### 3.2 Enum yang WAJIB sama (`com.asqi.scholia_admin_be.helper`)
| Enum | Nilai |
|---|---|
| `TipeTransaksi` | `MASUK`, `KELUAR` |
| `MetodePembayaran` | `TUNAI("1")`, `NON_TUNAI("2")`, `DANA_BOS("3")` |
| `SumberDana` | `KAS_SEKOLAH("KAS SEKOLAH")`, `DANA_BOS("DANA BOS")` |

### 3.3 Pemetaan posting kantin
| Event | tipe | kategori | metode | refModul (usulan) |
|---|---|---|---|---|
| Tutup kasir (total bersih sesi) | `MASUK` | `"Pendapatan Kantin"` | `NON_TUNAI` | `KANTIN_SESI` ⚠️ |
| Barang masuk (belanja stok) | `KELUAR` | `"Belanja Stok Kantin"` | `NON_TUNAI`/`TUNAI` | `KANTIN_BARANG_MASUK` ⚠️ |
| Koreksi sesi tertutup | `MASUK`/`KELUAR` | `"Penyesuaian Kantin"` | sesuai | `KANTIN_KOREKSI` ⚠️ |
| **Top-up** | ❌ **TIDAK diposting** | — | — | — |

> **Arah koreksi saldo (dijaga invariant PRD §5).** Karena `Σ top-up − Σ refund
> = Σ saldo + Σ penjualan kantin (bersih setelah refund & koreksi)`, koreksi
> **KREDIT** (menambah saldo siswa) menurunkan pendapatan kantin → `KELUAR`;
> koreksi **DEBIT** (mengurangi saldo) → `MASUK`. Metode `NON_TUNAI` (jalur
> saldo/dana titipan, bukan uang fisik). refId deterministik
> `KANTIN-KOR-<berita acara>` → idempoten; gagal-terbuka (kegagalan posting tidak
> membatalkan koreksi saldo). Diimplementasikan di
> `BukuKasPostingService.postingKoreksiSaldo()` (issue #32).

### 3.4 ⚠️ Temuan kritis
1. **`refModul` baru belum dikenal `migrateBukuKas()`** (switch di baris ~396). Entri kantin berisiko dianggap orphan/duplikat saat migrasi. **Mitigasi sementara:** set `refModul = null` → masuk `remainingBks`, tidak dihapus (baris ~390). **Jangka panjang:** minta tim admin-be menambah case kantin.
2. **Buku Kas tidak idempoten** — `catatTransaksi()` selalu `save`. **kantin-be wajib** cek `existsByReferensiIdAndReferensiModul` atau simpan flag "sudah diposting" di tabel sesi kantin.
3. **Tipe `jumlah` di Buku Kas = `BigDecimal(15,2)`**, sedangkan kantin-be pakai integer rupiah. Kirim `BigDecimal.valueOf(rupiahLong)`.

### 3.5 Endpoint admin-be yang sudah ada (referensi konsumsi)
- `GET api/buku-kas/saldo` → `SaldoSekolahDTO{saldoTunai, saldoNonTunai, saldoDanaBos, saldoOnline}`
- `GET api/buku-kas/laporan-grafik`
- `GET api/buku-kas/metode-pembayaran`, `GET api/buku-kas/sumber-dana`

### 3.6 Retry posting tertunggak (issue #33)

Karena posting bersifat **gagal-terbuka** (poin §3.4-2): bila admin-be sempat
gangguan, sesi tetap `DITUTUP` dengan `posting_buku_kas=false` sehingga entri
Buku Kas tertunggak. `RetryPostingBukuKasScheduler` (cron `0 */15 * * * *`,
dapat dimatikan lewat `kantin.scheduler.retry-posting.enabled=false`) menyapu
semua sesi `DITUTUP` dengan `posting_buku_kas=false` dan `total_bersih > 0`,
lalu memposting ulang lewat `RetryPostingBukuKasService` →
`BukuKasPostingService.postingUlangSistem()`:

- **Idempoten** — sesi yang sudah terposting dilewati; refId tetap
  `KANTIN-SESI-<id>` sehingga admin-be dapat mengenali entri ganda.
- **Tenant-safe** — tiap sesi diposting memakai `sekolah_id` dari baris sesi
  (bukan konteks global); `kunciUntukUpdate` tetap tenant-scoped.
- **Tahan sebagian** — tiap sesi diposting pada transaksinya sendiri
  (panggilan lintas-bean), sehingga kegagalan satu sesi tidak me-rollback
  sesi lain; dicoba lagi pada sweep berikutnya.
- Sesi `total_bersih = 0` **bukan** tertunggak (memang tak ada yang diposting).

---

## 4. Lookup Kartu RFID & Siswa (`admin-be`)

### 4.1 Sumber data
```sql
-- migrasi V250__AddRfidUidToSiswa.sql
ALTER TABLE siswa ADD COLUMN IF NOT EXISTS rfid_uid VARCHAR(64);
CREATE UNIQUE INDEX idx_siswa_rfid_uid ON siswa (rfid_uid) WHERE rfid_uid IS NOT NULL;
```
```java
// SiswaRepository
Optional<Siswa> findByRfidUid(String rfidUid);
```

### 4.2 ⚠️ Temuan kritis
- `findByRfidUid` **tidak** memfilter sekolah & **tidak** memfilter status aktif. kantin-be **WAJIB** menambah:
  - cek `siswa.sekolah_id == jwt.sekolah_id` → jika beda, jawab **404** (PRD §11.4);
  - cek siswa aktif;
  - kartu sekolah lain = "Kartu tidak dikenal" (§6.1).
- **Anti-tabrakan UID:** saat bind UID siswa, admin-be (`SiswaService` ~baris 296) sudah tolak UID milik siswa lain — tapi **tidak** tahu tentang `kartu_tamu` (milik kantin-be). Tabrakan UID↔Kartu Tamu harus dicegah **di sisi kantin-be**.

### 4.3 Sinkronisasi kartu (PRD §4.3)
- Perubahan di admin-be (lepas/ganti kartu, siswa nonaktif) **harus dikirim ke kantin-be saat itu juga** (notifikasi + retry).
- **Status (issue #489):** jalur webhook masuk sudah **dihapus di skema v2**, jadi belum ada kanal notifikasi masuk yang aktif. Selama itu, data kartu/siswa tidak boleh di-cache tanpa invalidasi yang andal.
- Bila kanal notifikasi dibangun lagi, wajib memakai autentikasi mesin-ke-mesin (`InternalSignatureFilter` + `KANTIN_INTERNAL_SECRET` atau filter HMAC baru dengan rahasia sendiri) — bukan `KANTIN_WEBHOOK_*` yang sudah dihapus.
- Bila kantin-be meng-cache data kartu/siswa, cache **WAJIB di-invalidate** oleh notifikasi — **dilarang** mengandalkan TTL.
- Status **blokir** kartu **tidak boleh** di-cache sama sekali (§11.11).

### 4.4 Port status siswa &amp; blokir kartu (`StatusSiswaPort`, issue #38)
- Refund/pindah saldo siswa keluar (PRD §9.3) butuh dua hal dari admin-be: **(a)** status keaktifan siswa (lulus/pindah/keluar) untuk daftar kandidat & validasi tujuan, dan **(b)** **pemblokiran kartu** siswa setelah saldo 0.
- Kontraknya belum final (Q7), jadi dipisah sebagai port `service/integrasi/StatusSiswaPort` dengan implementasi sementara `StatusSiswaFallback`:
  - `tidakAktif(sekolahId, siswaId)` → `null` ("tidak diketahui") — daftar kandidat tetap tampil (tanpa filter), pemindahan tidak diblokir keliru;
  - `blokirKartu(...)` → **sebisanya** (hanya log) — perpindahan uang di ledger tetap sah &amp; idempoten, tidak dibatalkan kegagalan integrasi.
- Saat Q7 terjawab: tambahkan implementasi nyata (mis. `SiswaKartuClient`) &amp; tandai `@Primary`. Status blokir **tidak boleh** di-cache (§11.11).

### 4.5 Port pencarian siswa (`CariSiswaPort`, issue #214)
- Layar TU butuh **mencari siswa berdasarkan nama/NIS** (PRD §9.2 top-up tunai, §9.6 kontrol siswa, §9.3 kandidat refund). Master siswa **milik admin-be** — kantin-be tidak menyimpannya.
- Dipisah sebagai port `service/integrasi/CariSiswaPort` (kontrak Q7 belum final):
  - `CariSiswaFallback` → daftar **kosong** (gagal-terbuka, bukan error) saat integrasi belum dikonfigurasi;
  - `CariSiswaDemo` → data siswa tiruan saat profil `demo` aktif, agar FE/alur TU bisa diuji tanpa data SKOOLIA.
- Saldo tiap hasil diambil dari **ledger lokal** kantin-be (`LedgerSaldoService`), bukan dari admin-be — sehingga angka konsisten dengan data tap/top-up.
- Endpoint: `GET /api/siswa` (`q`, `hanyaTidakAktif`, `batas`).
- Saat Q7 terjawab: tambahkan implementasi REST nyata (mis. `CariSiswaRestClient`) &amp; tandai `@Primary`, lalu daftarkan di `PemeriksaIntegrasiProduksi` bila perlu.

### 4.6 UID kartu siswa (`CariSiswaPort#cariUidSiswa`, issue #301)
- **Keputusan kontrak (Q7 lanjutan).** UID kartu **tidak** disertakan pada daftar siswa (`GET /api/siswa` / `InfoSiswa`) karena UID dapat dipakai memalsukan tap. UID hanya diberikan lewat **lookup khusus per siswa**.
- **Sumber data.** admin-be: `GET /api/siswa/{id}` → field `rfidUid` (toleran `rfid_uid`); path sama dengan lookup identitas #297 dan dapat ditimpa lewat `kantin.integrasi.cari-siswa.path-by-id`.
- **Peran yang boleh akses.** Hanya `ADMIN_SEKOLAH` dan `TU_SEKOLAH` — `GET /api/siswa/{siswaId}/rfid`. Peran lain tidak memerlukan UID.
- **Gagal-terbuka (PRD §8.4).** 404, field tidak ada, atau integrasi gagal → `rfidUid=null` &amp; `ditemukan=false` (HTTP 200). UID **tidak dikarang**.
- **Demo.** `CariSiswaDemo` membaca fixture seed lokal `dev_siswa_rfid` (bukan identitas produksi), sehingga perilaku kontrak sama tanpa data palsu.
- **Sisa koordinasi admin-be.** Pastikan field `rfidUid` benar-benar ada pada isi permintaan `/api/siswa/{id}` untuk peran mesin kantin-be; bila belum, endpoint tetap berjalan dengan `ditemukan=false`.

### 4.7 Kontrak respons lookup kartu — termasuk `nis` (issue #537, lanjutan #534)

Endpoint: `GET {base-url}{path}`, `path` default `/api/siswa/cek-kartu/{rfidUid}` (`kantin.integrasi.kartu-lookup.path`). Adapter: `KartuLookupRestClient` (`@ConditionalOnProperty kantin.integrasi.kartu-lookup.enabled=true`).

**Field yang dibaca kantin-be** (bentuk `data` boleh di root atau di dalam `{"data": …}` — `IntegrasiRestSupport.data()` menangani keduanya):

| Field | Wajib | Tipe | Dipakai untuk |
|---|---|---|---|
| `id` | **ya** | number | `InfoKartu.siswaId`; tanpa `id` kartu dianggap **tidak dikenal** |
| `namaLengkap` | ya | string | nama pembeli di dialog kasir & struk |
| `kelas.namaKelas` | tidak | string | baris kelas di struk |
| `fotoAnakUrl` | tidak | string | verifikasi visual kasir |
| `nis` | **ya** (sejak #534) | string (number ditoleransi) | baris **NIS** di struk kasir |

Contoh respons yang diharapkan:

```json
{
  "status": "success",
  "data": {
    "id": 107,
    "nis": "24250012",
    "namaLengkap": "Alya Rahmawati",
    "kelas": { "namaKelas": "7C" },
    "fotoAnakUrl": "https://…/foto.jpg"
  }
}
```

**Perilaku bila `nis` tidak dikirim (status saat ini, #537).** kantin-be tetap menerima kartunya dan mengisi `nis=null`, sehingga struk menampilkan `NIS: -` — sama seperti sebelum #534, tanpa error. Kondisi itu **tidak lagi senyap**: setiap lookup dikenali tanpa `nis` menaikkan counter `kantin_integrasi_kartu_lookup_tanpa_nis_total` (`MetrikKartuLookup`, alert di `docs/OBSERVABILITY.md` §4). String kosong/spasi dinormalkan ke `null` agar tidak tampil sebagai baris NIS kosong.

**Bukti parsing (fixture, bukan asumsi).** `KartuLookupRestClientParseTest` mengunci lima bentuk payload: `nis` string, `nis` number, `nis` tidak ada (counter naik), `nis` kosong (counter naik), dan payload tanpa `id` (tidak dikenal, counter **tidak** naik — lookup gagal bukan bukti kontrak kurang). Bila admin-be mengubah bentuk respons, uji itu yang gagal lebih dulu, bukan struk di sekolah.

**Yang masih harus dilakukan admin-be:** pastikan `nis` ada pada respons `cek-kartu` (atau kirim satu contoh respons nyata untuk dijadikan fixture) — dilacak di #537.

---

## 5. Top-up Online (callback-be) — `POST /api/internal/topup-online`

> **Status (issue #496, lanjutan #489):** endpoint pengganti sudah terpasang.
> Jalur webhook lama (`/api/webhook/**`, `KANTIN_WEBHOOK_*`, tabel
> `webhook_event`) **tetap** dihapus; yang dipakai sekarang jalur internal yang
> sudah ada.

### Kontrak (usulan kantin-be — menunggu konfirmasi tim callback-be, Q4)

Permintaan `POST /api/internal/topup-online`, `Content-Type: application/json`:

```json
{
  "sekolahId": 10,
  "siswaId": 1001,
  "nominal": 50000,
  "refId": "PG-2026-0001",
  "penyetor": "Ibu Sinta",
  "kanal": "QRIS"
}
```

| Field | Wajib | Aturan |
|---|---|---|
| `sekolahId` | ya | tenant pemilik siswa; divalidasi ke data saldo |
| `siswaId` | ya | subjek top-up |
| `nominal` | ya | > 0, tunduk batas min/maks top-up sekolah (PRD §8.2) |
| `refId` | ya | identitas transaksi PG, ≤ 51 karakter (kunci `TOPUP-ONLINE-<refId>` ≤ 64) |
| `penyetor` | tidak | ≤ 120 karakter, hanya keterangan |
| `kanal` | tidak | ≤ 40 karakter, hanya keterangan |

Respons `200`:

```json
{
  "code": 200,
  "data": {
    "refId": "PG-2026-0001",
    "mutasiId": 987,
    "saldoSebelum": 15000,
    "saldoSetelah": 65000,
    "idempotentReplay": false,
    "waktu": "2026-12-07T09:00:00+07:00"
  }
}
```

`idempotentReplay=true` berarti `refId` itu sudah pernah diproses: **sukses tanpa
mutasi baru** (bukan error) — pemanggil berhenti retry. Status lain: `400`
badan tidak valid (termasuk `nominal` melebihi plafon kewarasan integrasi Rp50
juta), `401` HMAC/anti-replay gagal, `404` siswa bukan milik `sekolahId` itu,
`409` `refId` itu sudah dipakai dengan **nominal/siswa/jenis berbeda** (jangan
retry — perbaiki datanya), `503` rahasia internal belum dikonfigurasi.

### Autentikasi

Mesin-ke-mesin memakai `InternalSignatureFilter` yang sudah ada: header
`X-Internal-Timestamp` (epoch detik) + `X-Internal-Signature`
(`HMAC-SHA256(rahasia, timestamp + "." + body)`), rahasia
`KANTIN_INTERNAL_SECRET` (boleh dirotasi dengan `..._PREVIOUS`). Tidak ada token
pengguna dan tidak ada `@PerluPeran`; `KANTIN_WEBHOOK_*` tidak dihidupkan lagi.

### Jaminan

- Saldo bertambah **hanya** lewat `SaldoTopUpService.topUpOnline(...)`, idempoten
  per `refId` PG dan tenant-scoped (PRD §11.3/§11.4). Callback duplikat ≠ saldo
  dua kali; `refId` sama di sekolah berbeda = mutasi berbeda.
- Dana top-up online dicatat sebagai dana titipan, bukan pendapatan (PRD §5).
- Aksi `TOPUP_ONLINE` diaudit hanya untuk mutasi baru (replay tidak menulis audit
  ganda, PRD §11.7); log tidak memuat nama siswa.
- Notifikasi ke ortu dikirim best-effort setelah mutasi baru (PRD §8.4).

### Verifikasi

`TopUpOnlineInternalIT` (HTTP sungguhan + PostgreSQL Testcontainers):
tanpa signature → 401, signature salah → 401, timestamp kedaluwarsa → 401,
callback sah → saldo + audit sekali, duplikat → 200 replay tanpa tambahan,
`refId` sama di tenant lain → mutasi terpisah, siswa tenant lain → 404,
`nominal` 0 → 400.

---

## 6. Notifikasi (mobile-be)

- Push ke ortu untuk: belanja, refund transaksi, top-up online berhasil, top-up tunai TU, refund saldo/pindah saldo.
- Contoh: `"Budi belanja Rp8.000 di Kantin: Nasi Uduk, Es Jeruk"`.
- Implementasi: `NotifikasiPort` (fallback gagal-terbuka + adapter REST `NotifikasiRestClient` + demo `NotifikasiDemo`).

> 🟡 **ADAPTER SIAP; TINGGAL AKTIVASI.** Kontrak ditetapkan (`POST /api/internal/notifikasi`
> ke mobile-be, lihat Q5) — adapter REST + uji kontrak WireMock sudah ada, **default nonaktif**.
> Untuk demo tanpa kredensial, profil `demo` memakai `NotifikasiDemo`. Aktivasi produksi
> menunggu endpoint/kredensial ([#164](https://github.com/ngahizie/kantin-be/issues/164)).

---

## 7. Aktivasi Modul & Fee Platform (internal-be)

- Toggle aktivasi modul kantin **per sekolah**. Nonaktif → kantin-be **menolak seluruh request** sekolah tersebut.
- Konfigurasi fee platform per sekolah (per top-up nominal/persentase &/atau langganan).
- Laporan fee per sekolah per periode.

> 🟡 **ADAPTER SIAP; TINGGAL AKTIVASI.** Kontrak ditetapkan (Q6) — `AktivasiModulFilter`
> menegakkan toggle (sekolah nonaktif → 409, gagal-terbuka bila status tak diketahui),
> adapter REST + demo tersedia. Toggle tetap **milik internal-be** (bukan tugas
> kantin-be). Aktivasi produksi menunggu endpoint/kredensial
> ([#164](https://github.com/ngahizie/kantin-be/issues/164)).

---

## 8. Checklist Koordinasi dengan Tim SKOOLIA

Sebelum mulai Fase 3 (auth) & Fase 6 (fitur yang posting/notif):

- [ ] **Q1** Format klaim JWT staf + public key RS256 admin-be
- [ ] **Q2** Public key RS256 mobile-be + format klaim ortu
- [ ] **Q3** Tambah `refModul` kantin ke `migrateBukuKas()` admin-be (atau konfirmasi pakai `null`)
- [ ] **Q4** Kontrak isi permintaan callback top-up (refId PG)
- [ ] **Q5** Endpoint & format push notification mobile-be
- [ ] **Q6** Kontrak API aktivasi modul & fee (internal-be)
- [ ] **Q7** Mekanisme lookup kartu: API internal vs akses langsung; SLA latency
- [ ] **Q8** Pos Buku Kas "Pendapatan Kantin" & "Belanja Stok Kantin" dibuat otomatis saat aktivasi?
