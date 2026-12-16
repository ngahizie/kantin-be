# ADR-0002 — JWT RS256, kantin-be Tanpa Login Sendiri

- **Status:** Diterima (2026-10-02) — diimplementasi: decoder 2-issuer `KantinJwtDecoder`, `KlaimResolver` toleran, tanpa endpoint login/refresh. Sisa: public key produksi (Q1/Q2)
- **Tanggal:** 2026-10-02
- **Pengusul:** BE-1
- **Terkait:** PRD §4.1, §11.10, Q1, Q2, issue #554 (idle 15 menit vs TTL token platform)

## Konteks

kantin-be melayani dua jenis pengguna: **staf sekolah** (petugas/pengelola/TU/bendahara/admin/kepsek) dan **orang tua**. Keduanya sudah punya identitas di SKOOLIA (admin-be & mobile-be). Membangun sistem login terpisah akan menduplikasi otentikasi & memperbesar permukaan serangan.

## Keputusan

kantin-be **tidak memiliki sistem login sendiri**. kantin-be memverifikasi **JWT RS256** yang diterbitkan:
- `admin-be` → untuk staf (klaim sekolah & role),
- `mobile-be` → untuk orang tua.

Verifikasi memakai **public key** masing-masing penerbit via `jjwt 0.12.6`. **Fallback HS256 dilarang** di production.

## Alasan

- PRD §4.1 & §11.10 eksplisit.
- RS256 memungkinkan verifikasi cukup dengan public key tanpa berbagi secret.
- Hak akses tetap terpusat di role management SKOOLIA → RBAC konsisten lintas modul.

## Alternatif yang Dipertimbangkan

| Alternatif | Kenapa tidak dipilih |
|---|---|
| Session/login sendiri di kantin-be | Duplikasi identitas, sinkronisasi role rumit, permukaan serangan lebih besar |
| HS256 dengan secret bersama | PRD melarang; secret bocor = semua token bisa dipalsukan |
| OAuth2 introspection tiap request | Menambah latency, tak sesuai target tap p95<1dtk |

## Konsekuensi

**Positif:** identitas tunggal, RBAC terpusat, aman.

**Negatif / risiko:** bergantung pada ketersediaan public key kedua penerbit (blocking Q1/Q2); perlu mekanisme rotasi key.

## Idle 15 menit vs TTL token platform (issue #554, D.9)

Auto-logout idle sudah berjalan di BE + FE, dan **tidak bertentangan** dengan keputusan "tanpa login sendiri": yang berhenti di kantin-be bukan penerbitan token, melainkan **pemakaian** token yang sudah ada. Dua lapis ini berbeda pemilik dan berbeda tujuan.

| Lapis | Pemilik | Apa yang diatur | Efek |
|---|---|---|---|
| **TTL token (`exp`)** | `admin-be` / `mobile-be` (penerbit JWT) | Umur absolut token sejak diterbitkan | Setelah `exp` lewat, token ditolak verifikasi RS256 — berlaku di semua layanan SKOOLIA |
| **Batas idle** | `kantin-be` (`IdleSesiRedis`) | Jarak maksimum antar-aktivitas **di kantin-be** | Sesi yang didiamkan 15 menit ditolak `401` walau `exp` belum lewat |

**Cara kerja lapisan idle.**

- `kantin.auth.idle-timeout-seconds` (env `KANTIN_AUTH_IDLE_TIMEOUT_SECONDS`), default **900 dtk = 15 menit** (`application.properties:204`). Nilai di `IdleSesiRedis` juga berfallback 900 dtk bila properti tidak terbaca (PR #476) — jadi konfigurasi kosong tidak pernah berarti "tanpa batas".
- Setiap token terautentikasi punya kunci Redis sendiri (per `jti`), disegarkan atomik lewat skrip Lua pada tiap request. Tidak ada sesi baru yang dibuat dan tidak ada token yang diterbitkan kantin-be.
- Nilai batas dikirim ke FE lewat `idleTimeoutSeconds` pada `GET /api/auth/me` (`AuthController:63`) agar hitungan mundur di layar kasir sama dengan yang ditegakkan server.

**Perilaku saat Redis bermasalah** (rinci di `architecture/SECURITY.md` §7.1):

- **Redis error / timeout ⇒ fail-open.** Pengecekan idle dilewati agar kasir tidak lumpuh saat Redis gangguan (keputusan pilot, checklist pra-rilis §D). Selama kondisi ini auto-logout **tidak** ditegakkan.
- **Kunci hilang (`FLUSHALL`, eviction, restart tanpa AOF) ⇒ fail-closed untuk token tua.** Token yang usianya sejak `iat` melewati batas idle **ditolak** dan kuncinya tidak dibuat ulang (issue #506). Tanpa aturan ini, hilangnya data Redis menghidupkan kembali sesi yang seharusnya sudah logout.

Kedua kondisi dipantau lewat metrik `kantin_auth_idle_fail_open_total` dan `kantin_auth_idle_ditolak_total` (query + aturan alert di `docs/OBSERVABILITY.md` §4/§4b) — auto-logout yang mati tidak boleh senyap.

**Pencabutan token.** `POST /api/auth/cabut` adalah self-revoke: terbuka untuk semua peran terautentikasi dan hanya bisa mencabut token pemanggil sendiri (issue #469, PR #482). Pencabutan menambah token ke blacklist **dan** menghapus kunci idle-nya, sehingga token itu tidak bisa dipakai lagi walau `exp` belum lewat. Pencabutan hanya berlaku di kantin-be — layanan SKOOLIA lain tetap memakai token sampai `exp`.

**Bukan login/logout sendiri.** Tidak ada endpoint login, refresh, atau logout global di kantin-be; identitas, role, dan umur token tetap milik platform. Idle-logout adalah kontrol tambahan khusus untuk perangkat kasir bersama (layar ditinggal tanpa logout), bukan sistem sesi kedua.

## Tindak Lanjut

- [ ] Konfirmasi format klaim & lokasi public key (Q1, Q2)
- [ ] Implementasi `AdminJwtAuthTokenFilter` & `MobileJwtAuthTokenFilter`
- [ ] Uji: token invalid/expired/sekolah berbeda → 401/404
