#!/usr/bin/env bash
# Cek port container tidak terbuka ke semua antarmuka (issue #504).
#
# Latar: berkas override compose dev memakai `ports: !override`, dan `!override`
# MENGGANTI mapping. Menulis "6379:6379" di sana membuka Redis ke semua
# antarmuka dan membatalkan pengamanan #434 — password dev menjadi satu-satunya
# penghalang bagi perangkat lain di LAN/VPN.
#
# Pemakaian:
#   bash scripts/cek-port-loopback.sh            # periksa kantin-redis & kantin-postgres
#   bash scripts/cek-port-loopback.sh redis      # periksa satu container
#
# Keluar 0 = semua port loopback, 1 = ada yang terbuka ATAU container mati,
# 2 = docker tak tersedia (skrip tidak pernah "lulus" tanpa memeriksa).

set -uo pipefail

if ! command -v docker >/dev/null 2>&1; then
    echo "GAGAL: perintah 'docker' tidak ditemukan." >&2
    exit 2
fi
if ! docker info >/dev/null 2>&1; then
    echo "GAGAL: daemon Docker tidak berjalan — perintah ini butuh container hidup." >&2
    exit 2
fi

if [ "$#" -gt 0 ]; then
    containers=("$@")
else
    containers=(kantin-redis kantin-postgres)
fi

gagal=0
for c in "${containers[@]}"; do
    keluaran=$(docker port "$c" 2>/dev/null)
    if [ -z "$keluaran" ]; then
        # Container mati BUKAN lulus: port yang tidak dipublikasikan karena
        # container berhenti berarti layanan sedang tidak tersedia, dan skrip
        # ini tidak boleh melaporkan "semua terikat loopback" untuk kondisi itu.
        if docker ps -a --format '{{.Names}}' | grep -qx "$c"; then
            echo "MATI   $c: container ada tetapi tidak berjalan (jalankan 'docker compose up -d')." >&2
        else
            echo "HILANG $c: container tidak ada di mesin ini." >&2
        fi
        gagal=1
        continue
    fi
    while IFS= read -r baris; do
        # Format: "6379/tcp -> 127.0.0.1:6379" atau "6379/tcp -> 0.0.0.0:6379"
        tujuan=${baris##*-> }
        host=${tujuan%:*}
        host=${host#[}
        host=${host%]}
        if [ "$host" = "127.0.0.1" ] || [ "$host" = "::1" ]; then
            echo "OK     $c: $baris"
        else
            echo "BOCOR  $c: $baris  (host '$host' bukan loopback)" >&2
            gagal=1
        fi
    done <<< "$keluaran"
done

if [ "$gagal" -ne 0 ]; then
    echo "" >&2
    echo "Perbaiki berkas override compose (lihat README-DEV.md):" >&2
    echo '  ports: !override' >&2
    echo '    - "127.0.0.1:6379:6379"' >&2
    exit 1
fi
echo "Semua port container terikat ke loopback."
exit 0
