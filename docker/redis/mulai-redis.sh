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
#
# Hak istimewa: skrip ini menggantikan `docker-entrypoint.sh` bawaan image,
# jadi ia harus mengembalikan penurunan hak yang sama. Tanpa itu redis-server
# berjalan sebagai root dan berkas AOF di volume menjadi milik root — regresi
# least-privilege (OWASP A02).

set -eu

berkas="${REDIS_PASSWORD_FILE:-/run/secrets/redis_password}"

if [ ! -s "$berkas" ]; then
    echo "GAGAL: berkas password Redis tidak ada atau kosong: $berkas" >&2
    echo "Buat dengan: bash scripts/siapkan-secret-redis.sh" >&2
    exit 1
fi

password=$(cat "$berkas")

# redis.conf tidak punya mekanisme escape untuk requirepass: spasi/tab memotong
# nilai, tanda kutip menutup string lebih awal, dan backslash dibaca sebagai
# escape oleh Redis sehingga password yang dipakai berbeda dari isi berkas
# secret (gejalanya NOAUTH yang membingungkan, bukan gagal terang-terangan).
case "$password" in
    *[[:space:]]* | *'"'* | *\\*)
        echo "GAGAL: password Redis mengandung spasi, tab, tanda kutip (\"), atau backslash (\\)" >&2
        echo "Karakter itu tidak bisa ditulis ke redis.conf tanpa mengubah nilainya." >&2
        exit 1
        ;;
esac

konfigurasi="${REDIS_CONF:-/run/redis/redis.conf}"
direktori=$(dirname "$konfigurasi")
mkdir -p "$direktori"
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

if [ "$(id -u)" = "0" ]; then
    # Berkas 0600 milik root tidak terbaca user `redis`; kepemilikannya harus
    # ikut pindah sebelum server diturunkan haknya.
    if ! chown redis:redis "$konfigurasi" "$direktori"; then
        echo "GAGAL: tidak bisa memindahkan kepemilikan $konfigurasi ke user 'redis'." >&2
        exit 1
    fi

    # Entrypoint bawaan image: saat uid 0 dan perintahnya redis-server, ia
    # menyesuaikan kepemilikan /data lalu menjalankan redis-server sebagai user
    # `redis` (gosu/setpriv). Ini yang menjaga least-privilege tetap utuh.
    exec docker-entrypoint.sh redis-server "$konfigurasi"
fi

# Sudah berjalan sebagai non-root (mis. `user:` diset di compose): langsung
# jalankan, tanpa menurunkan hak apa pun.
exec redis-server "$konfigurasi"
