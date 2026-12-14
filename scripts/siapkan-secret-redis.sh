#!/usr/bin/env bash
# Buat berkas secret password Redis untuk compose (issue #522).
#
# Compose tidak lagi menerima password lewat `command:`/`--requirepass` (tampil
# di `docker inspect` dan `ps`), tetapi dari berkas secret yang dibaca entrypoint
# `docker/redis/mulai-redis.sh`. Skrip ini menyalin nilai REDIS_PASSWORD dari
# .env ke berkas itu dengan izin 0600, dan menolak bila nilainya kosong.
#
# Pemakaian:
#   bash scripts/siapkan-secret-redis.sh
#   REDIS_PASSWORD_FILE=/jalur/lain bash scripts/siapkan-secret-redis.sh
#
# Berkas tujuan ada di .secrets/ (gitignored). Jangan pernah commit isinya.

set -euo pipefail

akar=$(cd "$(dirname "$0")/.." && pwd)
berkas_env="${ENV_FILE:-$akar/.env}"
tujuan="${REDIS_PASSWORD_FILE:-$akar/.secrets/redis_password}"

if [ ! -f "$berkas_env" ]; then
    echo "GAGAL: $berkas_env tidak ada. Salin dulu: cp .env.example .env" >&2
    exit 1
fi

password=$(grep -E '^REDIS_PASSWORD=' "$berkas_env" | tail -1 | cut -d= -f2- | tr -d '\r' || true)

if [ -z "${password}" ]; then
    echo "GAGAL: REDIS_PASSWORD kosong atau tidak ada di $berkas_env." >&2
    echo "Isi dulu nilainya, lalu jalankan skrip ini lagi." >&2
    exit 1
fi

# Sama dengan penjagaan di docker/redis/mulai-redis.sh: spasi/tab memotong
# nilai di redis.conf, tanda kutip menutup string lebih awal, dan backslash
# dibaca Redis sebagai escape sehingga password yang dipakai berbeda dari isi
# berkas secret (gejala: NOAUTH yang membingungkan).
case "$password" in
    *[[:space:]]* | *'"'* | *\*)
        echo "GAGAL: REDIS_PASSWORD mengandung spasi, tab, tanda kutip (\"), atau backslash (\)" >&2
        echo "redis.conf tidak bisa memuat nilai seperti itu; ganti passwordnya." >&2
        exit 1
        ;;
esac

mkdir -p "$(dirname "$tujuan")"
umask 077
printf '%s' "$password" > "$tujuan"
chmod 600 "$tujuan" 2>/dev/null || true

mode=$(stat -c '%a' "$tujuan" 2>/dev/null || stat -f '%Lp' "$tujuan" 2>/dev/null || echo "?")
echo "ok: $tujuan dibuat ($(wc -c < "$tujuan" | tr -d ' ') byte, izin $mode)"
if [ "$mode" != "600" ]; then
    echo "    PERINGATAN: filesystem ini tidak menegakkan mode 0600 (izin aktual $mode)." >&2
    echo "    Berkas tetap aman selama .secrets/ gitignored dan tidak disalin keluar repo." >&2
fi
echo "Isinya sama dengan REDIS_PASSWORD di $berkas_env. Berkas ini gitignored."
echo ""
echo "WAJIB dijalankan ULANG setiap kali REDIS_PASSWORD diganti: berkas ini tidak"
echo "ikut berubah sendiri, dan Redis akan tetap memakai password lama (aplikasi"
echo "lalu kena NOAUTH) sampai container dibuat ulang."
