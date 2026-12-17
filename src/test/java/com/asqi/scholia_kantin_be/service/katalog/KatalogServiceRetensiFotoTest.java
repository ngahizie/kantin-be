package com.asqi.scholia_kantin_be.service.katalog;

import com.asqi.scholia_kantin_be.component.logging.AuditLogger;
import com.asqi.scholia_kantin_be.helper.IdGenerator;
import com.asqi.scholia_kantin_be.helper.JamKantin;
import com.asqi.scholia_kantin_be.model.Menu;
import com.asqi.scholia_kantin_be.repository.katalog.KategoriMenuRepository;
import com.asqi.scholia_kantin_be.repository.katalog.MenuRepository;
import com.asqi.scholia_kantin_be.repository.stok.StokRepository;
import com.asqi.scholia_kantin_be.service.storage.StorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Uji retensi objek foto menu (issue #546): objek lama dihapus hanya ketika
 * {@code fotoUrl} benar-benar berubah/kosong, setelah perubahan tersimpan.
 */
@DisplayName("KatalogService — hapus foto lama saat fotoUrl diganti (#546)")
class KatalogServiceRetensiFotoTest {

    private static final Long SEKOLAH = 1L;
    private static final Long MENU_ID = 18L;

    private MenuRepository menuRepo;
    private StorageService storage;
    private KatalogService service;

    @BeforeEach
    void setUp() {
        KategoriMenuRepository kategoriRepo = mock(KategoriMenuRepository.class);
        menuRepo = mock(MenuRepository.class);
        StokRepository stokRepo = mock(StokRepository.class);
        IdGenerator idGenerator = mock(IdGenerator.class);
        JamKantin jam = mock(JamKantin.class);
        AuditLogger auditLogger = mock(AuditLogger.class);
        storage = mock(StorageService.class);

        when(jam.sekarang()).thenReturn(OffsetDateTime.parse("2026-12-17T10:00:00+07:00"));
        when(menuRepo.save(any(Menu.class))).thenAnswer(inv -> inv.getArgument(0));

        service = new KatalogService(kategoriRepo, menuRepo, stokRepo, idGenerator, jam, auditLogger, storage);
    }

    /**
     * Siapkan satu menu milik tenant dengan foto lama yang tersimpan.
     *
     * @param fotoLama path foto lama pada menu
     */
    private void siapkanMenu(String fotoLama) {
        Menu menu = Menu.builder()
                .id(MENU_ID)
                .sekolahId(SEKOLAH)
                .nama("Nasi Goreng")
                .hargaJual(15_000L)
                .fotoUrl(fotoLama)
                .isActive(true)
                .build();
        when(menuRepo.findByIdAndSekolahIdAndDeletedAtIsNull(MENU_ID, SEKOLAH))
                .thenReturn(Optional.of(menu));
    }

    @Test
    @DisplayName("mengganti foto menu menghapus objek lama")
    void gantiFotoMenghapusObjekLama() {
        siapkanMenu("sekolah-1/menu/lama.png");

        service.ubahMenu(SEKOLAH, MENU_ID, null, null, null, null,
                "sekolah-1/menu/baru.png", null, null, 7L);

        verify(storage).hapusFotoLama(SEKOLAH, "sekolah-1/menu/lama.png");
    }

    @Test
    @DisplayName("mengosongkan foto menu menghapus objek lama")
    void kosongkanFotoMenghapusObjekLama() {
        siapkanMenu("sekolah-1/menu/lama.png");

        service.ubahMenu(SEKOLAH, MENU_ID, null, null, null, null,
                "", null, null, 7L);

        verify(storage).hapusFotoLama(SEKOLAH, "sekolah-1/menu/lama.png");
    }

    @Test
    @DisplayName("foto menu tidak berubah → objek lama tidak dihapus")
    void fotoSamaTidakMenghapus() {
        siapkanMenu("sekolah-1/menu/sama.png");

        service.ubahMenu(SEKOLAH, MENU_ID, null, null, null, null,
                "sekolah-1/menu/sama.png", null, null, 7L);

        verify(storage, never()).hapusFotoLama(any(), any());
    }

    @Test
    @DisplayName("ubah menu tanpa menyertakan fotoUrl tidak menghapus objek")
    void tanpaFotoUrlTidakMenghapus() {
        siapkanMenu("sekolah-1/menu/ada.png");

        service.ubahMenu(SEKOLAH, MENU_ID, null, "Nasi Goreng Spesial", null, null,
                null, null, null, 7L);

        verify(storage, never()).hapusFotoLama(any(), any());
    }
}
