#!/bin/sh
# Entrypoint Redis: password dibaca dari berkas secret, BUKAN dari argumen
# proses (issue #522).
#
# Sebelumnya compose menjalankan `redis-server ... --requirepass <password>`.
# Nilai itu tampil di `docker inspect .Config.Cmd` dan di `ps` dalam container,
# dan tersimpan di metadata container selama container itu ada. Sekarang
# password hanya ada di berkas secret, ditulis ke redis.conf di dalam container,
# lalu redis-server dijalankan dengan path konfigurasi saja.
#
# Fail-closed: berkas tidak ada / kosong / berisi karakter yang tidak bisa
# ditulis ke redis.conf -> container berhenti dengan pesan jelas, bukan start
# tanpa password (Redis tanpa autentikasi membuka rate limit dan blacklist
# token untuk dimanipulasi, issue #434).

set -eu

berkas="${REDIS_PASSWORD_FILE:-/run/secrets/redis_password}"

if [ ! -s "$berkas" ]; then
    echo "GAGAL: berkas password Redis tidak ada atau kosong: $berkas" >&2
    echo "Buat dengan: bash scripts/siapkan-secret-redis.sh" >&2
    exit 1
fi

password=$(cat "$berkas")

# redis.conf tidak punya mekanisme escape untuk requirepass; karakter ini akan
# memotong nilai atau merusak berkas, jadi ditolak terang-terangan.
case "$password" in
    *[[:space:]\"]*)
        echo "GAGAL: password Redis mengandung spasi, tab, atau tanda kutip (\")." >&2
        echo "Karakter itu tidak bisa ditulis ke redis.conf tanpa merusak nilainya." >&2
        exit 1
        ;;
esac

konfigurasi="${REDIS_CONF:-/run/redis/redis.conf}"
mkdir -p "$(dirname "$konfigurasi")"
umask 077

{
    printf 'requirepass "%s"\n' "$password"
    # appendonly: daya tahan data Redis (AOF) seperti sebelumnya.
    echo 'appendonly yes'
    # Batas memori (issue #503): tanpa ini Redis tumbuh sampai RAM host habis
    # lalu di-OOM-kill, dan ketiga kontrol (rate limit, blacklist token, sesi
    # idle) mati sekaligus. Policy noeviction SENGAJA dipilih: eviction kunci
    # bl:* akan menghidupkan token yang sudah dicabut. Konsekuensinya Redis
    # menolak tulis saat penuh (jalur fail-open), karena itu alert memori di
    # docs/OBSERVABILITY.md §4b wajib ada.
    echo 'maxmemory 256mb'
    echo 'maxmemory-policy noeviction'
} > "$konfigurasi"

# Hanya path konfigurasi yang menjadi argumen proses.
exec redis-server "$konfigurasi"
