package com.asqi.scholia_kantin_be.service.laporan;

import com.asqi.scholia_kantin_be.helper.JamKantin;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ExcelWriterTest {

    private final ExcelWriter writer = new ExcelWriter();

    @Test
    @DisplayName("#388 SEC-01: teks berawalan formula diberi prefix petik tunggal (CWE-1236)")
    void teksFormulaDisanitasi() {
        // Karakter pemicu formula Excel/Calc.
        assertThat(ExcelWriter.teksAman("=SUM(A1:A9)")).isEqualTo("'=SUM(A1:A9)");
        assertThat(ExcelWriter.teksAman("+1+2")).isEqualTo("'+1+2");
        assertThat(ExcelWriter.teksAman("-1+2")).isEqualTo("'-1+2");
        assertThat(ExcelWriter.teksAman("@SUM(1)")).isEqualTo("'@SUM(1)");
        // Spasi di depan tetap disanitasi (parser lain bisa trim).
        assertThat(ExcelWriter.teksAman(" =1+1")).isEqualTo("' =1+1");
        assertThat(ExcelWriter.teksAman("  +2")).isEqualTo("'  +2");
        assertThat(ExcelWriter.teksAman("\tTAB")).isEqualTo("'\tTAB");
        assertThat(ExcelWriter.teksAman("\rCR")).isEqualTo("'\rCR");

        // Teks biasa tidak diubah.
        assertThat(ExcelWriter.teksAman("Nasi Uduk")).isEqualTo("Nasi Uduk");
        assertThat(ExcelWriter.teksAman("1.500")).isEqualTo("1.500");
        assertThat(ExcelWriter.teksAman("")).isEmpty();
        assertThat(ExcelWriter.teksAman(null)).isNull();
    }

    @Test
    @DisplayName("tulis menghasilkan berkas .xlsx dengan template kop resmi Navy, padding kolom A, dan zebra striping")
    void tulisTemplateResmiValid() throws Exception {
        List<String> header = List.of("No", "Nama Menu", "Kategori", "Harga Satuan", "Qty", "Total");
        List<List<Object>> baris = List.of(
                List.of(1, "Nasi Goreng", "Makanan", 15000, 2, 30000),
                List.of(2, "Es Teh Manis", "Minuman", 5000, 3, 15000),
                List.of(3, "Pisang Goreng", "Snack", 3000, 4, 12000)
        );

        byte[] xlsxBytes = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN KANTIN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1, Lingkungan Pendidikan SKOOLIA",
                "Dicetak pada: 13-11-2026 09:00 | Periode: 01-11-2026 s/d 13-11-2026",
                header,
                baris
        );

        assertThat(xlsxBytes).isNotEmpty();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet).isNotNull();

            // 1. Kolom A padding lebar 3.0 karakter (3 * 256 = 768)
            assertThat(sheet.getColumnWidth(0)).isEqualTo(3 * 256);

            // 2. Baris 0: Judul Laporan (Kolom B / index 1)
            var r0 = sheet.getRow(0);
            assertThat(r0.getCell(1).getStringCellValue()).isEqualTo("LAPORAN PENJUALAN KANTIN");

            // 3. Baris 1: Nama Sekolah (Kolom B / index 1)
            var r1 = sheet.getRow(1);
            assertThat(r1.getCell(1).getStringCellValue()).isEqualTo("SMP NEGERI 1 SKOOLIA");

            // 4. Baris 2: Alamat Sekolah (Kolom B / index 1)
            var r2 = sheet.getRow(2);
            assertThat(r2.getCell(1).getStringCellValue()).contains("Jl. Merdeka No. 1");

            // 5. Baris 3: Pemisah kosong (height 4pt)
            var r3 = sheet.getRow(3);
            assertThat(r3.getHeightInPoints()).isEqualTo(4f);

            // 6. Baris 4: Metadata (Kolom B / index 1)
            var r4 = sheet.getRow(4);
            assertThat(r4.getCell(1).getStringCellValue()).contains("Periode:");

            // 7. Baris 5: Header Tabel (Kolom B..G)
            var r5 = sheet.getRow(5);
            assertThat(r5.getCell(1).getStringCellValue()).isEqualTo("No");
            assertThat(r5.getCell(2).getStringCellValue()).isEqualTo("Nama Menu");
            assertThat(r5.getCell(6).getStringCellValue()).isEqualTo("Total");

            // Cek warna background Header = Navy (#123463 -> R:18, G:52, B:99)
            var styleHeader = (org.apache.poi.xssf.usermodel.XSSFCellStyle) r5.getCell(1).getCellStyle();
            XSSFColor headerColor = styleHeader.getFillForegroundXSSFColor();
            assertThat(headerColor).isNotNull();
            byte[] rgbHeader = headerColor.getRGB();
            assertThat(rgbHeader[0] & 0xFF).isEqualTo(18);
            assertThat(rgbHeader[1] & 0xFF).isEqualTo(52);
            assertThat(rgbHeader[2] & 0xFF).isEqualTo(99);

            // 8. Baris 6: Data baris 1 (Putih #FFFFFF)
            var r6 = sheet.getRow(6);
            assertThat(r6.getCell(2).getStringCellValue()).isEqualTo("Nasi Goreng");

            // 9. Baris 7: Data baris 2 (Zebra stripe #F0F4FB -> R:240, G:244, B:251)
            var r7 = sheet.getRow(7);
            assertThat(r7.getCell(2).getStringCellValue()).isEqualTo("Es Teh Manis");
            var styleZebra = (org.apache.poi.xssf.usermodel.XSSFCellStyle) r7.getCell(1).getCellStyle();
            XSSFColor zebraColor = styleZebra.getFillForegroundXSSFColor();
            assertThat(zebraColor).isNotNull();
            byte[] rgbZebra = zebraColor.getRGB();
            assertThat(rgbZebra[0] & 0xFF).isEqualTo(240);
            assertThat(rgbZebra[1] & 0xFF).isEqualTo(244);
            assertThat(rgbZebra[2] & 0xFF).isEqualTo(251);

            // 10. Baris 8: Data baris 3 (Putih kembali)
            var r8 = sheet.getRow(8);
            assertThat(r8.getCell(2).getStringCellValue()).isEqualTo("Pisang Goreng");
        }
    }

    @Test
    @DisplayName("tulisBagian menghasilkan multi-bagian dengan kop resmi Navy")
    void tulisBagianValid() throws Exception {
        List<ExcelWriter.Bagian> bagianList = List.of(
                new ExcelWriter.Bagian(
                        List.of("Metrik", "Nilai"),
                        List.of(
                                List.of("Saldo Saat Ini", 50000),
                                List.of("Total Belanja", 15000)
                        )
                ),
                new ExcelWriter.Bagian(
                        List.of("ID", "Total", "Waktu"),
                        List.of(
                                List.of("TRX-001", 15000, "13-11-2026 08:30")
                        )
                )
        );

        byte[] xlsxBytes = writer.tulisBagian(
                "Per Siswa",
                "LAPORAN PER SISWA",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                "Periode: Hari ini",
                bagianList
        );

        assertThat(xlsxBytes).isNotEmpty();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getColumnWidth(0)).isEqualTo(3 * 256);
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("LAPORAN PER SISWA");
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("SMP NEGERI 1 SKOOLIA");
            // Header bagian 1 di baris 5
            assertThat(sheet.getRow(5).getCell(1).getStringCellValue()).isEqualTo("Metrik");
        }
    }

    @Test
    @DisplayName("#450: metadata banyak baris, baris total #22559B, catatan kaki, dan sanitasi formula")
    void tulisMetadataTotalDanCatatanKaki() throws Exception {
        byte[] xlsxBytes = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Tanggal Cetak: 27-11-2026 10:00", "=SUM(A1:A2)"),
                List.of("Metrik", "Nilai"),
                List.of(List.of("Penjualan bersih", 90000)),
                Arrays.asList("=SUM(A1:A9)", 99000),
                "=CMD()"
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(1).getStringCellValue())
                    .isEqualTo("Tanggal Cetak: 27-11-2026 10:00");
            assertThat(sheet.getRow(5).getCell(1).getStringCellValue())
                    .isEqualTo("'=SUM(A1:A2)");
            assertThat(sheet.getRow(6).getCell(1).getStringCellValue()).isEqualTo("Metrik");
            assertThat(sheet.getRow(7).getCell(2).getNumericCellValue()).isEqualTo(90000);

            var selTotal = sheet.getRow(8).getCell(1);
            assertThat(selTotal.getStringCellValue()).isEqualTo("'=SUM(A1:A9)");
            XSSFCellStyle gayaTotal = (XSSFCellStyle) selTotal.getCellStyle();
            byte[] rgbTotal = gayaTotal.getFillForegroundXSSFColor().getRGB();
            assertThat(rgbTotal[0] & 0xFF).isEqualTo(34);
            assertThat(rgbTotal[1] & 0xFF).isEqualTo(85);
            assertThat(rgbTotal[2] & 0xFF).isEqualTo(155);
            var fontTotal = (org.apache.poi.xssf.usermodel.XSSFFont)
                    wb.getFontAt(gayaTotal.getFontIndexAsInt());
            assertThat(fontTotal.getBold()).isTrue();
            byte[] rgbFontTotal = fontTotal.getXSSFColor().getRGB();
            assertThat(rgbFontTotal[0] & 0xFF).isEqualTo(255);
            assertThat(rgbFontTotal[1] & 0xFF).isEqualTo(255);
            assertThat(rgbFontTotal[2] & 0xFF).isEqualTo(255);
            assertThat(sheet.getRow(8).getCell(2).getNumericCellValue()).isEqualTo(99000);

            assertThat(sheet.getRow(9).getCell(1).getStringCellValue()).isEqualTo("'=CMD()");
            var fontCatatan = (org.apache.poi.xssf.usermodel.XSSFFont) wb.getFontAt(
                    sheet.getRow(9).getCell(1).getCellStyle().getFontIndexAsInt());
            byte[] rgbFontCatatan = fontCatatan.getXSSFColor().getRGB();
            assertThat(rgbFontCatatan[0] & 0xFF).isEqualTo(100);
            assertThat(rgbFontCatatan[1] & 0xFF).isEqualTo(100);
            assertThat(rgbFontCatatan[2] & 0xFF).isEqualTo(100);
        }
    }

    @Test
    @DisplayName("#488: tulisMengalir menulis baris malas melebihi jendela SXSSF tanpa kehilangan data")
    void tulisMengalirSemuaBaris() throws Exception {
        int total = 1000; // > JENDELA_BARIS_STREAMING (200) → exercise flush SXSSF
        AtomicInteger dikirim = new AtomicInteger();
        Iterable<List<Object>> baris = () -> new Iterator<>() {
            private int i;

            @Override
            public boolean hasNext() {
                return i < total;
            }

            @Override
            public List<Object> next() {
                int n = ++i;
                dikirim.incrementAndGet();
                return List.of(n, "Menu " + n, n * 1000);
            }
        };

        byte[] xlsxBytes = writer.tulisMengalir(
                "Riwayat",
                "LAPORAN RIWAYAT",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 04-12-2026 09:00"),
                List.of("No", "Nama", "Total"),
                baris,
                null,
                null
        );

        assertThat(xlsxBytes).isNotEmpty();
        assertThat(dikirim).hasValue(total);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(5).getCell(1).getStringCellValue()).isEqualTo("No");
            assertThat(sheet.getRow(6).getCell(2).getStringCellValue()).isEqualTo("Menu 1");
            assertThat(sheet.getRow(1005).getCell(2).getStringCellValue()).isEqualTo("Menu 1000");
            assertThat(sheet.getRow(1006)).isNull();
        }
    }

    @Test
    @DisplayName("#569: teks 71 karakter dibungkus (wrapText) dan baris meninggi, bukan dipotong di 45 karakter")
    void teksPanjangDibungkusDanBarisMeninggi() throws Exception {
        String nama = "Nasi Goreng Kampung Spesial dengan Telur Mata Sapi dan Acar Timun Segar";
        String keterangan = "Hitungan: (Isi Saldo Online + Isi Saldo Tunai) - Pengembalian Saldo Siswa";
        assertThat(nama).hasSize(71);
        assertThat(keterangan).hasSize(73);

        byte[] xlsx = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"),
                List.of("No", "Nama Menu", "Keterangan"),
                List.of(List.of(1, nama, keterangan)),
                null,
                null
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            Row data = sheet.getRow(6);
            assertThat(data.getCell(2).getStringCellValue()).isEqualTo(nama);
            assertThat(data.getCell(3).getStringCellValue()).isEqualTo(keterangan);
            // wrapText aktif di sel data
            assertThat(data.getCell(2).getCellStyle().getWrapText()).isTrue();
            assertThat(data.getCell(3).getCellStyle().getWrapText()).isTrue();
            // kolom dibatasi 45 karakter (maks) ...
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            assertThat(sheet.getColumnWidth(3) / 256).isEqualTo(45);
            // ... dan tinggi baris mengikuti jumlah baris hasil wrap (> 18pt)
            assertThat(data.getHeightInPoints()).isGreaterThan(18f);
        }
    }

    @Test
    @DisplayName("#569: header 62 karakter → lebar kolom 45, tinggi header > 22pt")
    void headerPanjangMeninggi() throws Exception {
        String headerPanjang = "Keterangan Transaksi dan Sumber Dana Siswa Sekolah (Isi Saldo)";
        assertThat(headerPanjang).hasSize(62);

        byte[] xlsx = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"),
                List.of("No", headerPanjang),
                List.of(List.of(1, "Isi Saldo")),
                null,
                null
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            Row header = sheet.getRow(5);
            assertThat(header.getCell(2).getCellStyle().getWrapText()).isTrue();
            assertThat(header.getHeightInPoints()).isGreaterThan(22f);
        }
    }

    @Test
    @DisplayName("#569: lebar kolom mengikuti isi (isi 30 karakter → lebar >= 32)")
    void lebarKolomMengikutiIsi() throws Exception {
        String isi = "x".repeat(30);

        byte[] xlsx = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"),
                List.of("No", "Keterangan"),
                List.of(List.of(1, isi)),
                null,
                null
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            // isi 30 + 2 = 32 karakter
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(32);
        }
    }

    @Test
    @DisplayName("#569: baris merge (metadata & catatan kaki) meninggi agar teks panjang tidak terpotong")
    void barisMergeMeninggi() throws Exception {
        String meta = "Dicetak pada: 21-12-2026 10:00 | Periode: 01-12-2026 s/d 21-12-2026 | Petugas: Administrator Sekolah";
        String catatan = "Catatan: angka pada kolom Keterangan dihitung dari mutasi saldo siswa pada periode laporan ini.";
        assertThat(meta.length()).isGreaterThan(90);

        byte[] xlsx = writer.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of(meta),
                List.of("No", "Nama Menu", "Keterangan"),
                List.of(List.of(1, "Nasi Goreng", "Isi Saldo")),
                null,
                catatan
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            Row barisMeta = sheet.getRow(4);
            assertThat(barisMeta.getCell(1).getCellStyle().getWrapText()).isTrue();
            // 3 kolom x min 11 = 33 karakter efektif; 100+ karakter -> beberapa baris
            assertThat(barisMeta.getHeightInPoints()).isGreaterThan(16f);
            Row barisCatatan = sheet.getRow(7);
            assertThat(barisCatatan.getCell(1).getCellStyle().getWrapText()).isTrue();
            assertThat(barisCatatan.getHeightInPoints()).isGreaterThan(16f);
        }
    }

    @Test
    @DisplayName("#571: tulisMengalir → lebar dari header + isi (satu lintasan), baris teks panjang meninggi")
    void tulisMengalirLebarMengikutiIsi() throws Exception {
        String panjang = "Daftar Item: Nasi Goreng Kampung Spesial + Es Teh Manis + Pisang Goreng Keju";
        assertThat(panjang.length()).isGreaterThan(70);

        // Iterable satu kali pakai: harus tetap terbaca seluruhnya dalam satu pass.
        Iterable<List<Object>> baris = () -> new Iterator<>() {
            private int i;

            @Override
            public boolean hasNext() {
                return i < 2;
            }

            @Override
            public List<Object> next() {
                int n = ++i;
                return List.of(n, n == 1 ? panjang : "Es Teh");
            }
        };

        byte[] xlsx = writer.tulisMengalir(
                "Riwayat",
                "LAPORAN RIWAYAT",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"),
                List.of("No", "Item"),
                baris,
                null,
                null
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            // Kolom "No" (header 2+3) klamp minimum 11; "Item" ikut isi terpanjang → 45 (#571).
            assertThat(sheet.getColumnWidth(1) / 256).isEqualTo(11);
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            Row dataPanjang = sheet.getRow(6);
            assertThat(dataPanjang.getCell(2).getStringCellValue()).isEqualTo(panjang);
            assertThat(dataPanjang.getCell(2).getCellStyle().getWrapText()).isTrue();
            assertThat(dataPanjang.getHeightInPoints()).isGreaterThan(18f);
            // baris pendek tetap tinggi minimum
            Row dataPendek = sheet.getRow(7);
            assertThat(dataPendek.getCell(2).getStringCellValue()).isEqualTo("Es Teh");
            assertThat(dataPendek.getHeightInPoints()).isEqualTo(18f);
        }
    }

    @Test
    @DisplayName("#571: tulisMengalir → lebar kolom mengikuti data yang datang belakangan, tanpa dua kali baca")
    void tulisMengalirLebarMengikutiIsiTerlambat() throws Exception {
        String panjang = "Keterangan sangat panjang " + "x".repeat(60);
        Iterable<List<Object>> baris = () -> new Iterator<>() {
            private int i;

            @Override
            public boolean hasNext() {
                return i < 3;
            }

            @Override
            public List<Object> next() {
                i++;
                return switch (i) {
                    case 1 -> List.of(1, "pendek");
                    case 2 -> List.of(2, "sedang-sedang saja");
                    default -> List.of(3, panjang);
                };
            }
        };

        byte[] xlsx = writer.tulisMengalir(
                "Riwayat", "LAPORAN RIWAYAT", "SMP NEGERI 1 SKOOLIA", "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"), List.of("No", "Keterangan"),
                baris, null, null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            assertThat(sheet.getRow(6).getHeightInPoints()).isEqualTo(18f);
            assertThat(sheet.getRow(8).getHeightInPoints()).isGreaterThan(18f);
        }
    }

    @Test
    @DisplayName("#571: tulisMengalir → data panjang setelah jendela flush SXSSF (>200 baris) tetap melebarkan kolom")
    void tulisMengalirLebarMengikutiIsiSetelahJendelaSXSSF() throws Exception {
        int total = 300; // > JENDELA_BARIS_STREAMING (200) → baris awal sudah di-flush
        String panjang = "Keterangan sangat panjang " + "y".repeat(60);
        AtomicInteger dikirim = new AtomicInteger();
        Iterable<List<Object>> baris = () -> new Iterator<>() {
            private int i;

            @Override
            public boolean hasNext() {
                return i < total;
            }

            @Override
            public List<Object> next() {
                int n = ++i;
                dikirim.incrementAndGet();
                return List.of(n, n == total ? panjang : "pendek");
            }
        };

        byte[] xlsx = writer.tulisMengalir(
                "Riwayat", "LAPORAN RIWAYAT", "SMP NEGERI 1 SKOOLIA", "Jl. Merdeka No. 1",
                List.of("Dicetak pada: 21-12-2026 10:00"), List.of("No", "Keterangan"),
                baris, null, null);

        assertThat(dikirim).hasValue(total);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            // Teks panjang ada di baris ke-300 (setelah flush) → kolom tetap ikut melebar.
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            // Baris awal yang sudah di-flush tidak ikut membengkak.
            assertThat(sheet.getRow(6).getHeightInPoints()).isEqualTo(18f);
            // Baris terakhir (data ke-300 → sheet row 305) meninggi karena teks dibungkus.
            Row terakhir = sheet.getRow(5 + total);
            assertThat(terakhir.getCell(2).getStringCellValue()).isEqualTo(panjang);
            assertThat(terakhir.getHeightInPoints()).isGreaterThan(18f);
        }
    }

    @Test
    @DisplayName("#569: tulisBagian (Per Siswa) memakai lebar dari isi dan baris meninggi")
    void tulisBagianLebarDanTinggi() throws Exception {
        String panjang = "Hitungan: (Isi Saldo Online + Isi Saldo Tunai) - Pengembalian Saldo Siswa";
        List<ExcelWriter.Bagian> bagian = List.of(
                new ExcelWriter.Bagian(List.of("No", "Keterangan"),
                        List.of(List.of(1, panjang), List.of(2, "Isi Saldo")))
        );

        byte[] xlsx = writer.tulisBagian(
                "Per Siswa",
                "LAPORAN PER SISWA",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                "Dicetak pada: 21-12-2026 10:00",
                bagian
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getColumnWidth(2) / 256).isEqualTo(45);
            Row dataPanjang = sheet.getRow(6);
            assertThat(dataPanjang.getCell(2).getStringCellValue()).isEqualTo(panjang);
            assertThat(dataPanjang.getCell(2).getCellStyle().getWrapText()).isTrue();
            assertThat(dataPanjang.getHeightInPoints()).isGreaterThan(18f);
        }
    }

    @Test
    @DisplayName("metadata bawaan memakai JamKantin (zona sekolah), bukan LocalDate.now() zona JVM")
    void metadataBawaanMemakaiJamKantin() throws Exception {
        JamKantin jam = new JamKantin("Pacific/Kiritimati"); // UTC+14, beda dengan zona JVM
        ExcelWriter penulis = new ExcelWriter();
        penulis.setJamKantin(jam);
        String harapan = "Dicetak pada: " + jam.hariIni();

        // Jalur metadata List kosong
        byte[] xlsx = penulis.tulis(
                "Penjualan",
                "LAPORAN PENJUALAN",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                (List<String>) null,
                List.of("No", "Nama Menu"),
                List.of(List.of(1, "Nasi Goreng")),
                null,
                null
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(1).getStringCellValue()).isEqualTo(harapan);
        }

        // Jalur metadata teks null (tulisBagian)
        byte[] xlsxBagian = penulis.tulisBagian(
                "Per Siswa",
                "LAPORAN PER SISWA",
                "SMP NEGERI 1 SKOOLIA",
                "Jl. Merdeka No. 1",
                null,
                List.of(new ExcelWriter.Bagian(List.of("No", "Keterangan"),
                        List.of(List.of(1, "Isi Saldo"))))
        );

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBagian))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(1).getStringCellValue()).isEqualTo(harapan);
        }
    }
}
