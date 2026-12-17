package com.asqi.scholia_kantin_be.helper;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Penafsir nilai {@code fotoUrl} (yang tersimpan di {@code menu.foto_url} /
 * {@code siswa.foto_url}) menjadi path objek di object storage.
 *
 * <p>Dipakai bersama oleh validasi tenant ({@code KatalogService}, issue #545)
 * dan penghapusan objek lama ({@code StorageService}, issue #546) agar kedua
 * jalur tidak berbeda pendapat soal bentuk URL mana yang menunjuk storage
 * sendiri.
 */
public final class PathFotoStorage {

    private PathFotoStorage() {
    }

    /**
     * Ambil parameter {@code path} dari URL {@code /api/storage/file?path=...}.
     *
     * <p>Query dipecah per {@code &} lalu dicari parameter yang namanya persis
     * {@code path}; pencocokan substring lama membuat {@code ?xpath=...} ikut
     * cocok (temuan review #377).
     *
     * @param url URL storage internal
     * @return path ter-decode, atau {@code null} bila parameter tidak ada
     */
    public static String ambilPathDariUrlStorage(String url) {
        int tandaTanya = url.indexOf('?');
        if (tandaTanya < 0) {
            return null;
        }
        String query = url.substring(tandaTanya + 1);
        for (String bagian : query.split("&")) {
            int samaDengan = bagian.indexOf('=');
            if (samaDengan < 0) {
                continue;
            }
            if ("path".equals(bagian.substring(0, samaDengan))) {
                return URLDecoder.decode(bagian.substring(samaDengan + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /**
     * Ambil path objek dari URL absolut yang host-nya sama dengan basis publik
     * storage ({@code minio.url-final}).
     *
     * @param url         URL absolut dari request
     * @param basisPublik basis URL publik storage; kosong berarti tidak ada
     *                    URL absolut yang dianggap storage sendiri
     * @return path relatif terhadap basis, atau {@code null} bila host berbeda
     * @throws IllegalArgumentException bila host sama tetapi path berada di
     *                                  luar prefix basis
     */
    public static String pathRelatifTerhadapBasis(String url, String basisPublik) {
        if (basisPublik == null || basisPublik.isBlank()) {
            return null;
        }
        URI kandidat;
        URI basis;
        try {
            kandidat = URI.create(url);
            basis = URI.create(basisPublik.trim());
        } catch (IllegalArgumentException e) {
            return null; // bentuk tidak valid → biarkan anotasi yang menolak
        }
        if (kandidat.getHost() == null || basis.getHost() == null
                || !kandidat.getHost().equalsIgnoreCase(basis.getHost())
                || !samaSkema(kandidat, basis)
                || portEfektif(kandidat) != portEfektif(basis)) {
            return null;
        }
        String basisPath = basis.getPath() == null ? "" : basis.getPath();
        String path = kandidat.getPath() == null ? "" : kandidat.getPath();
        String awalan = basisPath.isEmpty() || basisPath.endsWith("/") ? basisPath : basisPath + "/";
        if (!path.startsWith(awalan)) {
            throw new IllegalArgumentException("Foto menu harus berada di storage sekolah ini");
        }
        String relatif = path.substring(awalan.length());
        return relatif.startsWith("/") ? relatif.substring(1) : relatif;
    }

    /**
     * Apakah keduanya memakai skema yang sama (http/https).
     *
     * @param a URI pertama
     * @param b URI kedua
     * @return {@code true} bila keduanya berskema dan sama (case-insensitive)
     */
    private static boolean samaSkema(URI a, URI b) {
        return a.getScheme() != null && b.getScheme() != null
                && a.getScheme().equalsIgnoreCase(b.getScheme());
    }

    /**
     * Hitung port efektif: skema tanpa port eksplisit memakai default 80/443.
     *
     * @param uri URI yang diperiksa
     * @return port eksplisit, atau default sesuai skema
     */
    private static int portEfektif(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
