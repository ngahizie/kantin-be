#!/usr/bin/env bash
# Buat berkas secret kredensial MinIO (issue #541).
#
# Kredensial MinIO tidak boleh ditulis harfiah di berkas compose atau skrip:
# siapa pun yang bisa membaca berkas atau menjalankan `docker inspect` akan
# melihat password root. Pola yang dipakai sama dengan Redis (#522): nilai
# disimpan di .secrets/ (gitignored, 0600), container membacanya lewat
# MINIO_ROOT_USER_FILE / MINIO_ROOT_PASSWORD_FILE.
#
# Pemakaian:
#   bash scripts/siapkan-secret-minio.sh
#   SECRET_DIR=/jalur/lain bash scripts/siapkan-secret-minio.sh
#
# Jalankan ULANG setiap kali MINIO_ACCESS_KEY / MINIO_SECRET_KEY di .env diganti,
# lalu buat ulang container-nya. Berkas secret tidak ikut berubah sendiri.

set -euo pipefail

akar=$(cd "$(dirname "$0")/.." && pwd)
berkas_env="${ENV_FILE:-$akar/.env}"
direktori="${SECRET_DIR:-$akar/.secrets}"

if [ ! -f "$berkas_env" ]; then
    echo "GAGAL: $berkas_env tidak ada. Salin dulu: cp .env.example .env" >&2
    exit 1
fi

# .env bisa ber-CRLF (Windows). Jangan `source .env`; ambil per baris dan buang CR.
baca() {
    grep -E "^$1=" "$berkas_env" | tail -1 | cut -d= -f2- | tr -d '\r' || true
}

periksa_nilai() {
    nama="$1"; nilai="$2"
    if [ -z "$nilai" ]; then
        echo "GAGAL: $nama kosong atau tidak ada di $berkas_env." >&2
        return 1
    fi
    # Placeholder dari .env.example tidak boleh lolos menjadi kredensial nyata.
    case "$(printf '%s' "$nilai" | tr '[:upper:]' '[:lower:]')" in
        \<*\>*|*ganti*|minioadmin|minioadmin123)
            echo "GAGAL: $nama masih bernilai placeholder/default ('$nilai')." >&2
            echo "Placeholder <GANTI_...>, kata 'ganti', dan default image (minioadmin/minioadmin123) ditolak." >&2
            echo "Ganti dengan kredensial asli dulu (mis. 32 hex acak)." >&2
            return 1
            ;;
    esac
    case "$nilai" in
        *[[:space:]]*)
            echo "GAGAL: $nama mengandung spasi/tab; tidak bisa dipakai sebagai kredensial." >&2
            return 1
            ;;
    esac
    return 0
}

pengguna=$(baca MINIO_ACCESS_KEY)
sandi=$(baca MINIO_SECRET_KEY)

periksa_nilai MINIO_ACCESS_KEY "$pengguna" || exit 1
periksa_nilai MINIO_SECRET_KEY "$sandi" || exit 1

# umask HARUS sebelum mkdir: bila direktori dibuat lebih dulu, ia bisa lahir 0755
# dan nama berkas secret bisa dienumerasi walau isinya 0600.
umask 077
mkdir -p "$direktori"
chmod 700 "$direktori" 2>/dev/null || true
printf '%s' "$pengguna" > "$direktori/minio_root_user"
printf '%s' "$sandi" > "$direktori/minio_root_password"
chmod 600 "$direktori/minio_root_user" "$direktori/minio_root_password" 2>/dev/null || true

izin() {
    stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1" 2>/dev/null || echo "?"
}

for berkas in "$direktori/minio_root_user" "$direktori/minio_root_password"; do
    mode=$(izin "$berkas")
    echo "ok: $berkas ($(wc -c < "$berkas" | tr -d ' ') byte, izin $mode)"
    if [ "$mode" != "600" ]; then
        # Umum di Windows/NTFS: chmod dipetakan ke ACL dan `ls` tetap 644.
        # Jangan klaim 0600 di sini — perlindungan nyata adalah .secrets/
        # gitignored dan tidak dibagikan.
        echo "    PERINGATAN: filesystem ini tidak menegakkan mode 0600 (izin aktual $mode)."
        echo "    Berkas tetap aman selama .secrets/ gitignored dan tidak disalin keluar repo."
    fi
done
echo ""
echo "Pakai di compose (jangan tulis nilainya di YAML):"
echo "    services:"
echo "      kantin-minio:"
echo "        secrets: [minio_root_user, minio_root_password]"
echo "        environment:"
echo "          MINIO_ROOT_USER_FILE: /run/secrets/minio_root_user"
echo "          MINIO_ROOT_PASSWORD_FILE: /run/secrets/minio_root_password"
echo "    secrets:"
echo "      minio_root_user:     { file: ./.secrets/minio_root_user }"
echo "      minio_root_password: { file: ./.secrets/minio_root_password }"
echo ""
echo "WAJIB dijalankan ulang setiap MINIO_ACCESS_KEY/MINIO_SECRET_KEY diganti,"
echo "lalu buat ulang container-nya: docker compose up -d --force-recreate kantin-minio"
