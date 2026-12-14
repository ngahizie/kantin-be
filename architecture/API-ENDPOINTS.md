# 🌐 API-ENDPOINTS.md — Daftar Endpoint HTTP

> **Single source of truth endpoint kantin-be.** Semua path berprefix `/api`.
> Respons selalu dibungkus `Response<T>` (`{ responseCode, message, data, ... }`).
>
> **Sinkron terakhir:** 2026-12-07 · **Total: 95 endpoint** (94 di `controller/` + 1 shim dev)
> di **14 controller**. Dijaga otomatis oleh `ApiEndpointsDocTest` — uji ini
> **gagal** bila daftar di bawah tidak lagi sama persis dengan anotasi
> `@…Mapping` di kode. Bila menambah/mengubah endpoint, perbarui dokumen ini.
>
> **Aturan wajib (AGENTS.md §10):** controller tipis; tenant dari `TenantContext`
> (bukan body); aktor dari token (`identitas.aktorIdWajib()`); RBAC `@PerluPeran`.
>
> **Legenda peran:** `petugas`=PETUGAS_KANTIN · `pengelola`=PENGELOLA_KANTIN ·
> `TU`=TU_SEKOLAH · `admin`=ADMIN_SEKOLAH · `kepsek`=KEPSEK (read-only) ·
> `orang tua`=ORANG_TUA (mobile).

---

## 1. Autentikasi (AuthController) — `/api/auth`

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `GET` | `/api/auth/me` | semua (terautentikasi) | Identitas + tenant + peran + sumber dari token (diagnostik sesi FE). Respons memuat `idleTimeoutSeconds` (batas auto-logout idle) supaya FE tidak hardcode angkanya (#463) dan `laporanDiizinkan` — daftar `JenisLaporan` yang boleh dibaca peran ini, dihitung dari `AksesLaporan` (#466). FE **wajib** memakai `laporanDiizinkan` untuk menyembunyikan menu & menjaga route laporan, bukan menebak dari `peran`; array kosong (bukan `null`) bila tidak berhak (mis. `PETUGAS_KANTIN`) |
| `POST` | `/api/auth/cabut` | semua (terautentikasi) | Cabut token pemanggil: blacklist Redis (TTL = sisa umur token) **dan** hapus kunci sesi idle token itu agar tidak menumpuk (#469). Berlaku di kantin-be saja — layanan SKOOLIA lain menerima token sampai `exp` |

> kantin-be **tanpa login sendiri** (ADR-0002) — token RS256 dari SKOOLIA.
> Endpoint `cabut` mencabut token yang dikelola platform (akun nonaktif, token bocor).

## 2. Kasir (KasirController) — `/api/kasir`

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/kasir/tap` | kasir | Proses tap: validasi 6 tahap, kurangi stok, catat transaksi (atomik, idempoten). Body `TapRequest`: `rfidUid` (**opsional** untuk TUNAI, wajib untuk SALDO), `items[]`, `idempotencyKey`, `titikKasirId`, plus `metodeBayar` (`SALDO`\|`TUNAI`, default `SALDO`), `uangDiterima` (wajib TUNAI), `namaPembeli` (opsional, tunai tanpa kartu). Saldo **hanya** dipotong untuk SALDO; TUNAI mencatat `metode_bayar`+`uang_diterima`+`nama_pembeli` tanpa menyentuh ledger saldo. Respons `TapResponse` memuat `metodeBayar`, `uangDiterima`, `kembalian`, `namaPembeli` (C.2a), serta `nis` (identitas siswa untuk struk; `null` untuk tunai tanpa kartu atau kartu tamu) (#534). **Jual melebihi catatan stok (ADR-0013):** `izinkanStokMinus` (`true` = kasir sadar stok sistem habis tapi barang masih ada di gudang) + `alasanStokMinus` (opsional, maks 200) — mutasi dicatat `PENJUALAN_MINUS`, stok boleh negatif sampai opname, dan audit `PENJUALAN_STOK_MINUS` ditulis |
| `POST` | `/api/kasir/tap/{pendingId}/konfirmasi` | kasir | Konfirmasi tap "menunggu konfirmasi" (PRD §6.1) — di sini saldo/stok dipotong. Idempoten |
| `POST` | `/api/kasir/tap/{pendingId}/batal` | kasir | Batalkan tap yang menunggu konfirmasi. Idempoten |
| `GET` | `/api/kasir/tap/menunggu` | kasir | Daftar tap yang masih menunggu konfirmasi (tenant-scoped) |
| `GET` | `/api/kasir/kartu/{rfidUid}` | kasir | **Cek identitas kartu** (tanpa memotong saldo): `{nomorKartu, subjekTipe, subjekId, nama, kelas, fotoUrl, saldo, belanjaHariIni, limitHarian, sisaLimit, diblokir, bisaBelanja, waktuCek}` — untuk menampilkan identitas sebelum pembayaran |
| `POST` | `/api/kasir/transaksi/{transaksiId}/refund` | kasir | **Refund transaksi** (PRD §6.3): kembalikan saldo & stok; wajib `alasan` **dan** `kodeStruk` yang cocok dengan transaksi; hanya sesi belum ditutup. Respons `TransaksiRefundResponse` (`id`, `nomorStruk`, `waktu`, `subjekTipe`, `subjekId`, `kartuUid`, `total`, `status`, `voidAlasan`, `voidAt`, `voidOleh`) — bukan entity, agar tidak ada siklus `items`↔`transaksi` di JSON |
| `POST` | `/api/kasir/transaksi/{transaksiId}/void` | kasir | *Usang* — alias lama dari `/refund`, aturan & bentuk respons sama (wajib `alasan` + `kodeStruk`) |
| `POST` | `/api/kasir/transaksi/{transaksiId}/koreksi` | TU | Koreksi transaksi pada **sesi tertutup** (PRD §6.3/§9.2) — mutasi pembalik beralasan + audit; wajib `alasan`. Respons `TransaksiRefundResponse` (sama dengan refund) |
| `GET` | `/api/kasir/transaksi` | TU, admin, pengelola | Daftar transaksi untuk **koreksi bendahara** (PRD §6.3/§9.2, issue #212) — terbaru dulu, berhalaman; filter opsional `sesiId`, `tanggal` (`yyyy-MM-dd`, zona sekolah), `status` (`SUKSES`/`VOID`), `halaman` (0-based), `ukuran`. Setiap baris memuat `items[]` rincian belanja (`menuId`, `nama`, `qty`, `harga`, `subtotal`) + `ringkasanItem` ringkas. Tenant dari token |
| `GET` | `/api/kasir/transaksi/sesi-tutup` | TU, admin, pengelola | Daftar transaksi **sesi tertutup** — kandidat koreksi bendahara (issue #230): hanya transaksi pada sesi `DITUTUP` milik tenant; filter & paginasi sama dengan `/api/kasir/transaksi` (termasuk `items[]` + `ringkasanItem`); `sesiId` bila diberikan wajib sesi tenant yang sudah ditutup (selain itu 404/invalid). Tenant dari token |
| `GET` | `/api/kasir/transaksi/sesi` | TU, admin, pengelola, kasir | Riwayat **satu sesi kasir** untuk panel POS (issue #229): `sesiId` wajib, tanpa paginasi, terbaru dulu, memuat `items[]` rincian belanja + status VOID & alasannya. Sesi sekolah lain → 404 |
| `POST` | `/api/kasir/sesi/buka` | kasir | Ambil sesi terbuka hari ini atau buka baru (idempoten per sekolah+titik+hari). Body `BukaSesiRequest` (`titikKasirId`). Respons `SesiKasirData` (sejak #345: menyertakan `titikKasirNama`, `totalTransaksi`, dan `dibukaOleh`) — sama dengan `sesi/aktif`, jadi klien tidak perlu memanggil endpoint kedua. Pembuka sesi dicatat di `sesi_kasir.dibuka_oleh` |
| `GET` | `/api/kasir/sesi/aktif` | kasir | Sesi **TERBUKA hari ini** per titik kasir (issue #222): data `SesiKasirData` untuk layar POS (`titikKasirNama`, `totalTransaksi` terisi). `titikKasirId` wajib. Belum ada sesi terbuka → **200 + `data: null`** (bukan 404) — FE lanjut ke `sesi/buka`. Titik kasir sekolah lain → 404. Tenant dari token |
| `GET` | `/api/kasir/sesi/{sesiId}/rekap` | kasir | Pratinjau rekap sebelum tutup kasir (PRD §6.4): `totalBruto`/`totalVoid`/`totalBersih`, ditambah pecahan per **metode bayar** (C.2d) — `jumlahTunai`/`totalTunai`/`jumlahSaldo`/`totalSaldo` untuk transaksi SUKSES (pembanding uang fisik laci = `totalTunai`), dan `jumlahVoidTunai`/`totalVoidTunai`/`jumlahVoidSaldo`/`totalVoidSaldo` untuk transaksi VOID. Invarian: `totalTunai + totalSaldo = totalBersih`; VOID tidak dikurangkan lagi dari `totalTunai` |
| `POST` | `/api/kasir/sesi/{sesiId}/tutup` | kasir | Tutup sesi: hitung rekap, simpan hitungan kas fisik (C.3), tandai DITUTUP, kunci transaksi. Body `{uangFisik, catatan}`: `uangFisik` wajib (≥0), `catatan` wajib bila selisih ≠ 0 (maks 500). `selisih` dihitung **server** = `uangFisik − totalTunai`, nilai kiriman klien diabaikan; auto-tutup menyimpan `null` |
| `GET` | `/api/kasir/sesi/{sesiId}` | kasir | Detail sesi kasir |
| `POST` | `/api/kasir/sesi/{sesiId}/posting-buku-kas` | TU, admin, pengelola | Posting ulang rekap sesi DITUTUP ke Buku Kas (idempoten; untuk integrasi yang tertunda) |

## 3. Saldo (SaldoController) — `/api/saldo`

> **Idempotensi (issue #392):** nomor bukti/referensi dipakai ulang untuk `siswaId`,
> `jenis`, `arah`, atau `nominal` (mode nominal tetap) yang berbeda → **409** dengan
> pesan sesuai field yang beda, tanpa mutasi baru. Aturan ini berlaku baik saat
> baris lama sudah ada maupun saat INSERT kalah balapan UNIQUE. Replay hanya
> mengembalikan baris lama bila konteksnya identik.

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/saldo/topup` | TU | Top-up tunai (PRD §9.1); `referensiId` = kunci idempotensi |
| `POST` | `/api/saldo/koreksi` | TU | Koreksi saldo (arah KREDIT/DEBIT, alasan + berita acara wajib) |
| `GET` | `/api/saldo/koreksi` | TU, kepsek | **Daftar mutasi koreksi saldo** (PRD §9.2, issue #213) — terbaru dulu, berhalaman; filter opsional `tanggal` (`yyyy-MM-dd`, zona sekolah), `subjekTipe`, `subjekId`, `halaman` (0-based), `ukuran`. Data koreksi tak pernah diedit/dihapus |
| `GET` | `/api/saldo` | petugas, TU, pengelola, admin | Saldo berjalan + belanja hari ini + mutasi terbaru. Query: `subjekTipe`, `subjekId`, `batasMutasi` |
| `GET` | `/api/saldo/rekonsiliasi` | TU, admin, pengelola | Hitung ulang saldo dari ledger. Query: `subjekTipe`, `subjekId` |
| `GET` | `/api/saldo/refund/kandidat` | TU, kepsek | Daftar siswa bersisa saldo (kandidat refund/pindah). Query: `hanyaTidakAktif`. Kepsek **hanya baca** (§9.6) |
| `POST` | `/api/saldo/refund` | TU | Refund **seluruh** sisa saldo siswa keluar ke ortu; saldo → 0 & kartu diblokir |
| `POST` | `/api/saldo/pindah-saldo` | TU | Pindah **seluruh** sisa saldo ke saudara kandung (aktif, sekolah sama); saldo sumber → 0. Siswa tujuan **wajib terdaftar pada sekolah pemanggil** — dicek ke tabel `siswa` lokal, bila tidak ada di tenant ini → `404` `Siswa tujuan tidak ditemukan di sekolah ini` (REF-05, #386), tanpa mutasi apa pun |
| `GET` | `/api/saldo/setoran-tu/rekap` | TU | Rekap top-up tunai per petugas per hari + selisih. Query: `tanggal` (kosong = hari ini) |
| `POST` | `/api/saldo/setoran-tu` | TU | Konfirmasi setoran kas TU (selisih dicatat, tidak dihapus; `referensiId` = idempotensi; `petugasId` wajib staf **aktif** di sekolah pemanggil — tenant lain/nonaktif → 404) |

## 4. Stok (StokController) — `/api/stok`

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/stok/barang-masuk` | pengelola | Barang masuk/stok awal (PRD §7.2); perbarui HPP rata-rata tertimbang. `referensiId` = idempotensi |
| `POST` | `/api/stok/barang-masuk-pembalik` | pengelola | **Koreksi barang masuk salah input** (PRD §7.2) — catat mutasi pembalik baru (wajib alasan). Body `{ mutasiId, qty?, alasan, referensiId }` |
| `POST` | `/api/stok/opname` | pengelola | Penyesuaian stok hasil opname fisik (PRD §7.3); alasan wajib |
| `POST` | `/api/stok/opname-batch` | pengelola | **Opname batch** (PRD §7.3) — banyak menu dalam **satu** transaksi (all-or-nothing). Body `{ referensiId, items: [{ menuId, qtyFisik, alasan, rusak? }] }` |
| `GET` | `/api/stok/riwayat` | TU, admin, pengelola, kasir | **Riwayat mutasi stok** (PRD §9.5). Query: `menuId?`, `jenis?`, `dari?`, `sampai?`, `halaman=0`, `ukuran=20` |
| `GET` | `/api/stok/{menuId}` | TU, admin, pengelola, kasir | Stok + HPP + nilai persediaan satu menu |
| `GET` | `/api/stok/menipis` | TU, admin, pengelola, kasir | Daftar menu dengan stok ≤ minimum |
| `GET` | `/api/stok/{menuId}/rekonsiliasi` | TU, admin, pengelola | Hitung ulang stok dari ledger |

> **Barang masuk pembalik (PRD §7.2).** Ledger stok **append-only** — koreksi
> **tidak** mengedit/menghapus baris asal, melainkan mencatat mutasi baru
> ber-`jenis=BARANG_MASUK_PEMBALIK` (arah `KELUAR`) yang menunjuk baris asal
> lewat `mutasiAsalId`. Stok berkurang & **HPP rata-rata dihitung ulang** memakai
> harga beli asli (`harga_beli_satuan` disimpan saat barang masuk). Wajib
> `alasan`; `referensiId` = nomor bukti pembalik (idempotency). `qty` opsional:
> kosong = batalkan seluruh sisa; diisi = koreksi sebagian. Bila stok saat ini <
> qty yang dibalik (sebagian sudah terjual) ⇒ **409**, arahkan ke opname.

> **Riwayat stok (`GET /api/stok/riwayat`).** Terbaru dulu, berhalaman
> (`items`, `total`, `halaman`, `ukuran`, `totalHalaman`). Tiap item memuat
> `id` (dipakai sebagai `mutasiId` saat membalik), `menuId`, `menuNama`, `jenis`,
> `qty`, `hargaBeliSatuan`, `totalNilai`, `stokSetelah`, `referensiId`, `waktu`,
> `aktorId`, **`aktorNama`**, serta untuk `BARANG_MASUK`: `sudahDibalik`,
> `sisaDapatDibalik`, `dapatDibalik`. Tenant-scoped.

> **Opname batch (`POST /api/stok/opname-batch`).** Satu `referensiId` untuk
> seluruh `items`. Selisih kurang ber-`rusak=true` dicatat **`BARANG_RUSAK`**,
> sisanya **`OPNAME_KELUAR`**. **Atomik all-or-nothing**; **idempoten** per
> (sekolah, `referensiId`, `menuId`).

## 5. Katalog (KatalogController) — `/api/katalog`

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `GET` | `/api/katalog/kategori` | TU, admin, pengelola, kasir | Daftar kategori yang belum dihapus (+ `jumlahItem`). Query: `hanyaAktif` |
| `POST` | `/api/katalog/kategori` | pengelola | Buat kategori |
| `PUT` | `/api/katalog/kategori/{kategoriId}` | pengelola | Ubah kategori (termasuk toggle aktif/nonaktif) |
| `DELETE` | `/api/katalog/kategori/{kategoriId}` | pengelola | Hapus kategori (`deleted_at`) — hilang dari daftar, nama boleh dipakai ulang; gagal bila masih ada menu terkait |
| `GET` | `/api/katalog/menu` | TU, admin, pengelola, kasir | Daftar item (+ `stokBerjalan`, satu query batch anti-N+1). Query: `kategoriId?`, `hanyaAktif` |
| `GET` | `/api/katalog/menu/{menuId}` | TU, admin, pengelola, kasir | Detail item (+ `stokBerjalan`) |
| `POST` | `/api/katalog/menu` | pengelola | Buat item |
| `PUT` | `/api/katalog/menu/{menuId}` | pengelola | Ubah item (perubahan harga jual → audit `UBAH_HARGA_JUAL`) |
| `DELETE` | `/api/katalog/menu/{menuId}` | pengelola | Nonaktifkan item (soft delete) |

> **`stokBerjalan`.** `MenuResponse` memuat `stokBerjalan` (integer) sehingga FE
> menampilkan total stok per menu **tanpa** memanggil `GET /api/stok/{menuId}`
> per item. Diambil dari `stok_cache` via satu query batch, tenant-scoped; menu
> tanpa baris stok ⇒ `0`.

## 6. ~~Kartu Tamu (KartuTamuController) — `/api/kartu-tamu`~~ — DIHAPUS

> **Dihapus di skema v2.** `KartuTamuController`, `KartuTamuRepository`, dan
> seluruh alur saldo/refund per kartu tamu sudah tidak ada; subjek saldo &
> transaksi kini **siswa** (`Transaksi.siswaId`). Konstanta `SubjekTipe.KARTU_TAMU`
> masih ada di enum untuk kompatibilitas kolom lama, tetapi tidak lagi punya
> endpoint. Kartu RFID tetap dipakai sebagai media tap dan selalu dipetakan ke
> siswa lewat `KartuLookupPort`.
> Baris-baris endpoint kartu tamu (`/api/kartu-tamu/**`, `/api/laporan/kartu-tamu`,
> `/api/laporan/saldo-mengendap/kartu-tamu`, `/api/internal/kartu-tamu/cek-uid`)
> dihapus dari dokumen ini agar `ApiEndpointsDocTest` tetap sinkron.

## 7. Kontrol Kartu — Blokir & Limit (KontrolKartuController) — `/api/kontrol-kartu`

> **#40** — blokir kartu **instan**, limit harian, dan blokir item/kategori.
> Kontrol dibaca **tanpa cache** saat tap (PRD §11.11). RBAC: admin mengatur
> atas nama ortu (§9.6); ortu (mobile) mengatur anaknya sendiri.

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/kontrol-kartu/blokir` | TU, admin, ortu | Blokir / buka blokir kartu (flag `diblokir`); berlaku instan di tap berikutnya |
| `PUT` | `/api/kontrol-kartu/limit-harian` | admin, ortu | Set/ubah limit belanja harian (nominal null = tanpa limit) |
| `POST` | `/api/kontrol-kartu/blokir-item` | admin, ortu | Blokir / buka blokir item atau kategori untuk satu kartu |
| `GET` | `/api/kontrol-kartu/{siswaId}` | TU, admin, pengelola, kasir, ortu | Ringkasan kontrol satu subjek (blokir, limit, item diblokir) |
| `GET` | `/api/kontrol-kartu/bulk` | TU, admin, pengelola, kasir, ortu | Ringkasan kontrol bulk siswa (query param: `siswaIds`, maks 100 id — lebih → 400) — hindari N+1 |

> **Q7** (anti-tabrakan `rfid_uid` dengan admin-be) tidak menghalangi penegakan
> kontrol: penegakan dilakukan kantin-be atas data kartu yang sudah dikenali
> (`TapService` → `KontrolKartuService.terapkan`). Kontrak lookup eksternal
> masuk lewat `KartuLookupPort`.

## 8. Laporan & Ekspor Excel (LaporanController) — `/api/laporan`

> Semua laporan **tenant-scoped** dari token. Periode: kirim `tanggal`
> (YYYY-MM-DD, default hari ini zona kantin) **atau** rentang `dari`/`sampai`
> (ISO date-time). Keduanya kosong ⇒ hari ini. Peran: TU, admin, pengelola,
> **kepsek** (PRD §9.5 — kepsek **read-only**, hanya laporan yang menyebutnya;
> lihat ADR-0012 & issue #123).
>
> **Batas periode (SEC-03, #388):** `dari` harus **sebelum** `sampai`, dan satu
> permintaan maksimal **366 hari** — pelanggaran dijawab `400`. Ini berlaku untuk
> semua laporan dan ekspor.
>
> **Masking laba (SEC-02, #388):** field `modal`/`hpp`/`laba`/`labaKotor`/
> `marginPersen` hanya diisi untuk **Bendahara (TU), Pengelola, dan Kepsek**
> (PRD §9.5 baris "Laba kotor"). Peran **Admin Sekolah** tetap boleh membaca
> angka penjualan, tetapi field finansial itu dijawab `null` — termasuk pada
> berkas Excel hasil ekspor.
>
> **Audit ekspor (SEC-06, #388):** setiap `GET /api/laporan/ekspor` menulis baris
> `catatan_audit` dengan `aksi=EXPORT_LAPORAN`, `entitas_id=<jenis laporan>`, dan
> nilai lama berisi rentang periode; log terstruktur
> `[AUDIT_EXPORT_LAPORAN] user=… sekolahId=… jenis=… rentang=[…]` juga dicetak.
>
> **Formula injection (SEC-01, #388):** teks pada berkas Excel yang diawali
> `=`, `+`, `-`, `@`, tab, atau CR/LF diberi prefix `'` agar dieksekusi sebagai
> teks, bukan rumus (CWE-1236).

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `GET` | `/api/laporan/penjualan` | TU, admin, pengelola, kepsek | Ringkasan: jumlah transaksi, bruto, refund, modal, **laba**, margin — field `jumlahRefund`, `nilaiRefund`, `totalModal`, `laba`, `marginPersen` |
| `GET` | `/api/laporan/penjualan/item` | TU, admin, pengelola, kepsek | Penjualan per item (terlaris dulu): qty & nilai |
| `GET` | `/api/laporan/penjualan/kategori` | TU, admin, pengelola, kepsek | Penjualan per kategori |
| `GET` | `/api/laporan/saldo-mengendap` | TU, admin, kepsek | Dana titipan: Σ saldo siswa + Kartu Tamu (kewajiban sekolah) |
| `GET` | `/api/laporan/saldo-mengendap/siswa` | TU, admin | **Rincian saldo per siswa** (#224): identitas dari integrasi siswa + saldo/kontrol tenant-lokal. Query: `search?`, `batas?` (default 20, max 50) |
| `GET` | `/api/laporan/rekonsiliasi` | TU, admin, kepsek | Arus kas per jenis + cek invariant `seimbang`/`selisih` (PRD §5) |
| `GET` | `/api/laporan/stok` | TU, pengelola | Stok + nilai persediaan; `menipis` dari `menu.stok_minimum`. Query: `hanyaMenipis`, `halaman` (0-based, default 0), `ukuran` (default 200, **maks 200**; di luar rentang → 400). Respons berhalaman: `data` tetap array + metadata `total`/`showing`/`totalPages`/`currentPage` (#375). **Tanpa kepsek** (§9.5) |
| `GET` | `/api/laporan/kerugian-stok` | TU, pengelola, kepsek | Opname keluar & barang rusak: qty + nilai kerugian. Query: `tanggal?`/`dari?`/`sampai?`, `halaman` (0-based, default 0), `ukuran` (default 200, **maks 200**; di luar rentang → 400). Respons berhalaman: `data` tetap array + metadata `total`/`showing`/`totalPages`/`currentPage` (SEC-03, #391) |
| `GET` | `/api/laporan/kerugian-stok/ringkasan` | TU, pengelola, kepsek | **Agregat kerugian stok** (#226): total kerugian/qty/kejadian dan pemisahan opname vs barang rusak; periode sama dengan daftar. Dihitung lewat **agregasi SQL** (`SUM(qty)`, `SUM(qty × hpp_snapshot)`, `COUNT`) — tidak lagi memuat daftar penuh ke memori (SEC-03, #391) |
| `GET` | `/api/laporan/pembatalan` | TU, admin | **Pembatalan kasir** (#114): daftar transaksi di-refund per subjek pada periode. Periode memakai **`void_at`** (waktu pembatalan), bukan waktu transaksi; maksimal **500** baris terbaru (#395). Baris memuat `siswaNama`/`siswaNis`/`siswaKelas`/`titikKasirNama`, dan `kartuUid` **tersamar** (hanya 4 karakter terakhir). `subjekTipe` = `SISWA` bila transaksi terikat siswa, dan **`null`** untuk transaksi tunai tanpa kartu (klien tidak boleh menganggapnya `SISWA` secara default) |
| `GET` | `/api/laporan/penjualan/titik` | TU, admin, pengelola, kepsek | **Penjualan per titik kasir** (#116): transaksi, nilai, HPP, laba kotor per titik |
| `GET` | `/api/laporan/penjualan/petugas` | TU, admin, pengelola, kepsek | **Penjualan per petugas** (#116): transaksi, nilai, HPP, laba kotor per petugas |
| `GET` | `/api/laporan/penjualan/kasir` | TU, admin, pengelola, kepsek | **Penjualan per kasir** (#227): grouping per titik kasir + petugas — `{titikKasirId, namaTitikKasir, petugasId, petugas, jumlahTransaksi, penjualanBruto, nilaiVoid, penjualanBersih}`. Bruto/refund/bersih konsisten rekap sesi: bruto = Σ SUKSES + Σ VOID, bersih = bruto − refund = Σ SUKSES; `petugas` = id petugas (nama hanya di admin-be) |
| `GET` | `/api/laporan/per-siswa` | TU, admin | **Per siswa** (#117): riwayat lengkap satu subjek. Query: `subjekTipe=SISWA`, `subjekId`, periode. `totalHpp` pada ringkasan & tiap transaksi hanya untuk Bendahara/Pengelola/Kepsek; Admin menerima `null` (issue #402). Ekspor `PER_SISWA` untuk Admin tidak memuat baris/kolom HPP |
| `GET` | `/api/laporan/siswa/{siswaId}/riwayat` | TU, admin | **Riwayat satu siswa** (issue #223) untuk komplain orang tua: `{profil, riwayat}` — profil (saldo, belanjaHariIni, limitHarian, isBlocked) + mutasi saldo terbaru dulu dengan `items[]` belanja. Query opsional `dari`/`sampai` (ISO date-time), default 30 hari; rentang >366 hari atau `dari` ≥ `sampai` → 400 (#388/#403). Siswa sekolah lain → 404 |
| `GET` | `/api/laporan/transaksi-keseluruhan` | TU, admin, pengelola, kepsek | **Riwayat transaksi/mutasi saldo keseluruhan** (FE LaporanRiwayatKeseluruhanPage): daftar mutasi saldo seluruh subjek untuk periode tertentu. Identitas siswa (`siswaNama`/`siswaNis`/`siswaKelas`) diambil per ID yang muncul di mutasi, bukan dari 50 hasil pencarian pertama. Query: `tanggal?` (`yyyy-MM-dd`), `dari?`/`sampai?` (ISO date-time; `dari ≥ sampai` → 400), `batas?` (default 100, maks 500). Kepsek read-only (#398) |
| `GET` | `/api/laporan/setoran-tu` | TU | **Setoran kas TU** (#143): rekap top-up tunai per petugas per hari + disetor + **selisih**. Query: `tanggal?`. **Tanpa kepsek** (§9.5: hanya Bendahara) |
| `GET` | `/api/laporan/kartu-stok/{menuId}` | TU, pengelola | **Kartu stok per item** (#118): riwayat mutasi satu menu + saldo berjalan. Query: `batas?` |
| `GET` | `/api/laporan/ekspor` | TU, admin, pengelola, kepsek | Unduh **Excel `.xlsx`** (bukan JSON). Query: `jenis` ∈ `JenisLaporan`, `tanggal`/`dari`/`sampai`, `menuId` (wajib untuk KARTU_STOK; kosong → 400; opsional untuk MUTASI_STOK), `subjekTipe?`/`subjekId` (PER_SISWA). **Hak akses per `jenis` ditegakkan lewat `AksesLaporan` — sama dengan endpoint data JSON** (SEC-04, #391): di luar peran laporan asal → **403**, mis. `ADMIN_SEKOLAH` pada `KERUGIAN_STOK`/`STOK`/`KARTU_STOK`/`MUTASI_STOK`/`BARANG_MASUK`/`SETORAN_TU`, atau `KEPSEK` pada `STOK`/`BARANG_MASUK`/`SETORAN_TU`/`KARTU_STOK`/`MUTASI_STOK`/`PEMBATALAN`/`PER_SISWA`. **Isi sel memakai label bahasa manusia**, bukan nama enum/kode sistem — mis. `Barang Masuk`, `Sukses`, `Cocok`, `Debit (Keluar)` — diterjemahkan `LabelLaporan` di lapis ekspor saja; JSON API tidak berubah (#486) |

> **`JenisLaporan` (18 jenis ekspor):** `PENJUALAN`, `PENJUALAN_ITEM`,
> `PENJUALAN_KATEGORI`, `SALDO_MENGENDAP`, `REKONSILIASI`, `STOK`,
> `KERUGIAN_STOK`, `BARANG_MASUK`, `PEMBATALAN`,
> `PENJUALAN_TITIK`, `PENJUALAN_PETUGAS`, `PENJUALAN_KASIR`, `KARTU_STOK`,
> `MUTASI_STOK`, `SETORAN_TU`, `PER_SISWA`, `RIWAYAT_TRANSAKSI`, `KOREKSI_SALDO`.
> `KOREKSI_SALDO` = penyesuaian/koreksi saldo bendahara, filter `tanggal`/`siswaId`
> sama seperti `GET /api/saldo/koreksi`; `tanggal` kosong = semua periode (#494).
> `MUTASI_STOK` = riwayat mutasi stok **lintas menu** (pasangan
> `GET /api/stok/riwayat`, #498): `menuId` opsional (kosong = semua menu),
> `tanggal`/`dari`/`sampai` kosong = **seluruh periode** (label "Semua Periode"),
> kolom tambahan `Menu` dibanding `KARTU_STOK`, dan ditulis mengalir per halaman
> 500 baris (batas `kantin.laporan.ekspor-baris-maks` tetap berlaku).
> Kepsek hanya boleh mengekspor: `PENJUALAN`, `PENJUALAN_ITEM`,
> `PENJUALAN_KATEGORI`, `PENJUALAN_TITIK`, `PENJUALAN_PETUGAS`,
> `PENJUALAN_KASIR`, `SALDO_MENGENDAP`, `REKONSILIASI`, `KERUGIAN_STOK`,
> `RIWAYAT_TRANSAKSI`, `KOREKSI_SALDO`.

> **Batas baris ekspor `RIWAYAT_TRANSAKSI` (issue #488).** Ekspor ini mengalir
> (`SXSSFWorkbook`, halaman query 200 baris) dan tidak lagi menahan seluruh baris
> di heap, tetapi melebihi `kantin.laporan.ekspor-baris-maks`
> (`KANTIN_LAPORAN_EKSPOR_BARIS_MAKS`, default `100000`) ditolak **400**
> "Persempit periode ekspor" — bukan berkas terpotong atau `OutOfMemoryError`.

> **Invariant rekonsiliasi (PRD §5).** `selisih = (Σ KREDIT − Σ DEBIT) − saldo
> mengendap` **harus 0**; `seimbang=false` menandakan ledger & cache tidak
> sinkron. Perhitungan ini **all-time** untuk tenant, tidak mengikuti filter
> `tanggal`/`dari`/`sampai` — filter hanya membatasi field arus per jenis.
> Periode tanpa mutasi mengosongkan arus, tetapi tidak mengubah `selisih`/
> `seimbang`/`totalKreditSemua`/`totalDebitSemua`/`saldoMengendap` (SEC-06, #396).
> Laba kotor = penjualan bersih − Σ HPP snapshot item terjual;
> transaksi **refund dipisah** (tidak masuk bruto).

## 9. Konfigurasi Kantin & Solusi Demo (KonfigurasiKantinController) — `/api/konfigurasi`

> Solusi "seadanya" untuk pertanyaan terblokir tim lain (#21–#25) selama
> kantin-be belum rilis penuh. Semua **tenant-scoped** dari token. Lihat
> `OPEN-QUESTIONS.md` Q8/Q14–Q17.
>
> **Audit #401 (2026-11-23) — keputusan per endpoint.** Endpoint demo yang
> **duplikat** dihapus: `GET /api/konfigurasi/pos-buku-kas` (respons
> `POST .../aktivasi` sudah memuat daftar pos yang sama) dan
> `GET`/`PUT /api/konfigurasi/kebijakan` (kebijakan saldo mengendap dilayani
> `GET`/`PUT /api/pengaturan-kantin`; validasi enum ikut dipindah ke sana).
> Endpoint yang **dipertahankan** beserta alasannya:
>
> - `POST /api/konfigurasi/pos-buku-kas/aktivasi` — satu-satunya jalur seeding
>   pos Buku Kas standar (Q8) selama admin-be belum menyediakan; idempoten.
> - `POST`/`GET /api/konfigurasi/insiden-offline` — satu-satunya pencatatan
>   insiden offline (Q14/ADR-0006); pertanyaan masih terbuka (#197).
> - `GET /api/konfigurasi/profil` — kanal asumsi reader RFID & postur regulasi
>   (Q15/Q17) yang dirujuk ADR-0008 & ADR-0009; pertanyaan masih terbuka (#197).
>
> Endpoint lain di daftar audit **tidak dihapus**: `GET /api/laporan/ekspor`
> (kewajiban PRD §9.5 "semua laporan dapat diekspor", UAT U25, ADR-0012),
> `GET /api/stok/menipis` & `GET /api/stok/{menuId}/rekonsiliasi` (keputusan
> #196 + verifikasi ledger PRD §11.1), `GET /api/pengaturan-kantin/titik-kasir/{titikId}`
> (simetri CRUD), dan `GET /api/pengaturan-kantin/aktivasi-modul` (diagnostik
> `AktivasiModulFilter`). Telemetry audit klien (`POST /api/*/audit`) tidak
> dibuat: jejak audit sudah ditulis server-side oleh `AuditLogger`.

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/konfigurasi/pos-buku-kas/aktivasi` | TU, admin, pengelola | **#21/Q8** — buat pos Buku Kas standar (Pendapatan/Belanja Stok/Penyesuaian), **idempoten**; respons memuat daftar pos |
| `POST` | `/api/konfigurasi/insiden-offline` | TU, admin, pengelola, kasir | **#23/Q14** — catat insiden offline (prosedur darurat ADR-0006), append-only |
| `GET` | `/api/konfigurasi/insiden-offline` | TU, admin, pengelola | Daftar insiden offline, terbaru dulu |
| `GET` | `/api/konfigurasi/profil` | TU, admin, pengelola, kasir | **#22/Q17 & #24/Q15** — profil reader RFID & postur regulasi (asumsi demo) |

## 10. Pengaturan Kantin & Titik Kasir + Aktivasi Modul (PengaturanKantinController) — `/api/pengaturan-kantin`

> **#42** — pengaturan kantin per sekolah, CRUD titik kasir, dan status
> aktivasi modul/fee. Semua **tenant-scoped** dari token.

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `GET` | `/api/pengaturan-kantin` | petugas, pengelola, TU, admin | Ambil pengaturan (default aman bila belum diatur). Kasir POS membaca `jamTutupOtomatis` & `durasiFotoDetik` dari sini. Respons memuat jejak pengubah: `diperbaruiOleh` (ID pengguna) & `updatedBy` (nama tampilan, `null` bila aktor tidak ada di sekolah itu) — #416 |
| `PUT` | `/api/pengaturan-kantin` | admin | Ubah nama, jam tutup otomatis, konfirmasi manual, durasi foto, min/maks top-up, batas saldo siswa/Kartu Tamu. Rentang: `durasiFotoDetik` 1–60, `minTopup`/`maksTopup` 1.000–100.000.000, `batasSaldoSiswa` 10.000–500.000.000, `ambangHari` 0–3.650 — di luar itu **400** (#415) |
| `GET` | `/api/pengaturan-kantin/titik-kasir` | TU, admin, pengelola, kasir | Daftar titik kasir. Query: `hanyaAktif` |
| `GET` | `/api/pengaturan-kantin/titik-kasir/{titikId}` | TU, admin, pengelola, kasir | Detail titik kasir |
| `POST` | `/api/pengaturan-kantin/titik-kasir` | admin | Buat titik kasir (kode unik per sekolah) |
| `PUT` | `/api/pengaturan-kantin/titik-kasir/{titikId}` | admin | Ubah titik kasir (nama, kode, aktif) |
| `DELETE` | `/api/pengaturan-kantin/titik-kasir/{titikId}` | admin | Nonaktifkan titik kasir (soft delete; tolak bila ada sesi terbuka) |
| `PATCH` | `/api/pengaturan-kantin/titik-kasir/{titikId}/toggle` | admin | Balik status aktif titik kasir (issue #228). Body opsional `{"aktif": true\|false}`; body kosong membalik status sekarang. Idempoten; tolak 409 bila masih ada sesi terbuka |
| `GET` | `/api/pengaturan-kantin/aktivasi-modul` | TU, admin, pengelola | **#42/Q6** — status aktivasi modul & fee (gagal-terbuka via `AktivasiModulPort`) |

> **Jam tutup otomatis** dipakai penjadwal `JamTutupKasirScheduler` yang menutup
> sesi **hari ini** begitu jam tutup sekolah terlewati. **Aktivasi/fee platform
> (§10)** dimiliki internal-be (Q6) — kantin-be hanya menanyakan statusnya.

## 11. Storage — Unggah/Tampil Berkas (StorageController) — `/api/storage`

| Method | Path | Peran | Keterangan |
|---|---|---|---|
| `POST` | `/api/storage/upload` | TU, admin, pengelola | Unggah berkas `multipart/form-data` (field `file`), `folder` opsional (`menu`/`nota`/`kartu-tamu`/`lain`). Mengembalikan `{ path, url, namaAsli, ukuran }` |
| `GET` | `/api/storage/file` | TU, admin, pengelola, kasir | Tampilkan berkas milik tenant (bila URL publik belum dikonfigurasi). Query: `path` |

> **Isolasi tenant wajib (B19, PRD §11.4).** Prefix `sekolah-<id>/` dibentuk
> **server-side** dari tenant token — bukan input klien. Berkas sekolah lain ⇒
> **404**. `folder` dibatasi allowlist.

## 12. ~~Webhook Masuk (WebhookController) — `/api/webhook`~~ — DIHAPUS

> **Dihapus di skema v2.** `WebhookController` (`POST /api/webhook/{sumber}`)
> beserta `WebhookSignatureFilter` dan konfigurasi `kantin.webhook.*` sudah
> tidak ada; notifikasi keluar kini lewat `NotifikasiPort` (`service/integrasi`).
> Baris endpoint webhook dihapus dari dokumen ini agar `ApiEndpointsDocTest` tetap sinkron.
> Endpoint pengganti untuk top-up online dilacak terpisah di **#496**.

## 13. Endpoint Internal (mesin-ke-mesin) — `/api/internal`

> Dipanggil SKOOLIA (mis. admin-be) **bukan** oleh user. Autentikasi:
> **HMAC-SHA256 + anti-replay** (`InternalSignatureFilter`), rahasia **terpisah**
> `KANTIN_INTERNAL_SECRET`. Kosong/disabled ⇒ **503** (gagal-tertutup). Lihat
> `docs/integrasi-anti-tabrakan-uid.md`.

| Method | Path | Keterangan |
|---|---|---|
| `POST` | `/api/internal/topup-online` | Callback top-up online dari PG/callback-be (#496). Body `{sekolahId, siswaId, nominal, refId, penyetor?, kanal?}`; idempoten per `refId` (`TOPUP-ONLINE-<refId>`, tenant-scoped). Balasan `200` memuat `idempotentReplay` — duplikat = sukses tanpa mutasi baru. `400` badan tidak valid (termasuk nominal di atas plafon kewarasan Rp50 juta), `401` HMAC gagal, `404` siswa bukan milik `sekolahId`, `409` `refId` sama dengan nominal/siswa berbeda |

> **Header:** `X-Internal-Timestamp` (epoch detik) + `X-Internal-Signature`
> (`sha256=<hex HMAC-SHA256(rahasia, timestamp + "." + body)>`). GET tanpa body.

## 14. Shim Dev — Login (DevLoginController) — `/api/v1/auth`

> **Hanya untuk dev/demo.** Hidup bila profil `local` **dan**
> `kantin.dev-login.enabled=true`. Meniru `POST /api/v1/auth/login` admin-be agar
> FE dapat token RS256 nyata yang diterima kantin-be. Password **tidak**
> diverifikasi. **Tidak boleh aktif di staging/produksi.**

| Method | Path | Auth | Keterangan |
|---|---|---|---|
| `POST` | `/api/v1/auth/login` | — (profil `local`) | Terbitkan token RS256 dummy untuk FE dev. Body `{ username/email, password }` — **wajib cocok** dengan tabel `dev_pengguna` hasil seed dev; salah → `401`. Role/sekolah/userId diambil dari akun |

---

## 15. Siswa — Cari siswa (SiswaController) — `/api/siswa`

> Data siswa **milik `admin-be`** (kantin-be tidak menyimpan master siswa). Endpoint
> ini menjembatani lewat port `CariSiswaPort`; saat kontrak Q7 admin-be belum
> tersedia, profil `demo` mengaktifkan `CariSiswaDemo` (data tiruan) — lihat #214.
> Dipakai untuk top-up tunai (§9.2), kontrol siswa (§9.6), dan kandidat refund
> siswa keluar (§9.3).

| Method | Path | Auth | Keterangan |
|---|---|---|---|
| `GET` | `/api/siswa` | TU, admin, pengelola, kepsek (read) | Cari siswa (nama/NIS) + saldo dari ledger lokal. Query: `q` (nama/NIS), `hanyaTidakAktif` (refund §9.3), `batas` (default 20, maks 50) |
| `GET` | `/api/siswa/{siswaId}/rfid` | TU, admin | UID kartu RFID satu siswa (lookup khusus, #301). UID **tidak** disertakan pada daftar siswa; bila tidak tersedia → `rfidUid=null`, `ditemukan=false` (200) |

---

## 16. Manajemen Siswa & RFID Sementara (SiswaManajemenController) — `/api/admin/siswa`

> Endpoint sementara khusus `ADMIN_SEKOLAH` sebelum integrasi penuh ke `admin-be`.
> Siswa baru otomatis mulai dengan saldo `Rp 0` tanpa mutasi ledger.

| Method | Path | Auth | Keterangan |
|---|---|---|---|
| `GET` | `/api/admin/siswa` | admin | Daftar lengkap siswa sementara beserta wali & UID RFID aktif (query opsional `q`, `aktif`, `punyaKartu`, `limit`) |
| `GET` | `/api/admin/siswa/{siswaId}` | admin | Detail satu siswa beserta wali, saldo, dan kartu RFID aktif |
| `POST` | `/api/admin/siswa` | admin | Tambah siswa baru (opsional data wali & kartu RFID; saldo awal tetap `Rp 0`) |
| `PUT` | `/api/admin/siswa/{siswaId}` | admin | Perbarui profil siswa, data wali, atau foto. Field ortu yang tidak dikirim **tidak** menghapus wali; hapus wali hanya lewat `hapusWali: true`, dan menggabungkannya dengan field ortu ditolak `400` (#520) |
| `PUT` | `/api/admin/siswa/{siswaId}/kartu` | admin | Pasang/ganti kartu RFID aktif (menonaktifkan kartu lama secara atomik) atau lepas kartu (`nonaktifkanKartu=true`) |
| `PATCH` | `/api/admin/siswa/{siswaId}/status` | admin | Aktifkan atau nonaktifkan status siswa |

> **Semantik `PUT` (sejak #520).** `nisn`, `kelas`, dan `fotoUrl` masih **ganti
> penuh**: field yang tidak dikirim menjadi `null`, jadi klien non-FE yang hanya
> ingin mengubah satu field harus mengirim ulang field lain. Wali **tidak** lagi
> mengikuti aturan itu — wali hanya berubah bila `namaOrangTua`/`teleponOrangTua`/
> `hubunganOrangTua` dikirim, dan hanya dinonaktifkan bila `hapusWali: true`.
> Alasan: sebelumnya body minimal menghapus wali tanpa peringatan dan tidak bisa
> dipulihkan lewat request yang sama (#520).

---

## Hal yang perlu diperhatikan tim

1. **Tenant dari token, bukan query/body.** Sekolah lain → **404** (bukan 403) agar tidak membocorkan keberadaan data (PRD §11.4).
2. **Semua mutasi wajib idempotency key** (`referensiId`), agar retry jaringan tidak menggandakan efek (Aturan Emas §3.3).
3. **Operasi tulis stok** harus lewat `StokOperasiService` (pembuka transaksi), karena `LedgerStokService` `propagation = MANDATORY`.
4. **Endpoint file upload/view** (`/api/storage/*`) — prefix tenant `sekolah-<id>/` dipaksa di `StorageService` (B19).
5. **Rate limit & cabut token** (Redis) **sudah aktif** (B27 & B28, `SECURITY.md` §7). Rate limit **gagal-terbuka**: Redis mati ⇒ request tetap dilayani.
6. **Menjaga dokumen ini tetap segar:** `ApiEndpointsDocTest` membandingkan daftar di sini dengan anotasi `@…Mapping` di kode. Jalankan `./mvnw test -Dtest=ApiEndpointsDocTest` setelah mengubah controller.

---

## Endpoint yang BELUM dibuat (menunggu modul/fase)

| Modul | Endpoint (rencana) | Blocker |
|---|---|---|
| ~~Laporan ekspor PDF~~ | **Tidak diperlukan** — PRD §9.5 hanya meminta ekspor **Excel `.xlsx`**, dan itu sudah ada (`GET /api/laporan/ekspor`, 18 jenis `JenisLaporan`). Q3 & Q5 sudah terjawab (tidak terkait PDF) | — |
| Aktivasi & fee | toggle modul, fee platform | status dibaca (#42); **toggle tetap milik internal-be** (Q6) — bukan tugas kantin-be |
| Top-up online | **Belum ada endpoint** — jalur webhook masuk dihapus di skema v2 (#489/#497). Aturan saldo `SaldoTopUpService.topUpOnline(...)` sudah final & teruji tetapi hanya dipanggil tes; endpoint pengganti + kontrak Q4 dilacak di **#496** | Q4 — kontrak isi permintaan (OPEN-QUESTIONS) |

> Lihat `MODULE-MAP.md` §1 untuk urutan fase & `OPEN-QUESTIONS.md` untuk Q1–Q7.
> **Catatan (2026-10-12):** 6 adapter REST integrasi nyata sudah ada di
> `config/integrasi/*RestClient` (#160); yang tersisa adalah menyambungkannya ke
> endpoint/kredensial produksi (#164). Untuk demo tanpa kredensial, profil `demo`
> mengaktifkan adapter demo (`dev/*Demo`).

---

## Dokumentasi OpenAPI (tergenerasi)

Sejak **#149**, dokumen API juga **tergenerasi dari kode** (springdoc-openapi),
sehingga daftar di atas tidak lagi satu-satunya sumber yang bisa basi:

| Endpoint | Isi |
|---|---|
| `GET /v3/api-docs` | Spesifikasi OpenAPI 3 (JSON) |
| `GET /swagger-ui.html` | Swagger UI interaktif (tombol *Authorize* untuk Bearer JWT) |

- Tertutup secara default (fail-closed); set `KANTIN_OPENAPI_PUBLIC=true` untuk
  membukanya tanpa JWT (lihat `WebSecurityConfig` & `OpenApiConfig`).
- Uji: `OpenApiDocIT` memverifikasi `/v3/api-docs` & Swagger UI dapat diakses.
- Dokumen ini tetap dijaga `ApiEndpointsDocTest` (paritas endpoint kode ↔ tabel).
