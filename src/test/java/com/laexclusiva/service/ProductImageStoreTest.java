package com.laexclusiva.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regresiones del almacén de fotografías: formato, persistencia y referencias sin rutas arbitrarias. */
class ProductImageStoreTest {
    @TempDir Path temporaryDirectory;

    @Test
    void importsValidatedImageByStableContentHashAndResolvesItAfterReconstruction() throws Exception {
        Path source = temporaryDirectory.resolve("poker.png");
        ImageIO.write(new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "png", source.toFile());
        Path storePath = temporaryDirectory.resolve("portable-products");

        String reference = new ProductImageStore(storePath).importImage(source);
        ProductImageStore reopened = new ProductImageStore(storePath);

        assertTrue(reference.matches("[0-9a-f]{64}\\.png"));
        assertEquals(reference, reopened.importImage(source));
        assertTrue(reopened.resolve(reference).isPresent());
        assertTrue(java.util.Arrays.equals(Files.readAllBytes(source), reopened.readImage(reference).orElseThrow()));
        assertTrue(Files.isRegularFile(reopened.resolve(reference).orElseThrow()));
        try (var files = Files.list(storePath)) {
            assertEquals(1, files.count(), "El archivo temporal no debe quedar publicado en el almacén.");
        }
        assertThrows(IllegalArgumentException.class, () -> reopened.resolve("../poker.png"));
    }

    @Test
    void rejectsChangedValidImageAndOversizedStoredContentOnRead() throws Exception {
        Path source = temporaryDirectory.resolve("original.png");
        BufferedImage original = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(original, "png", source.toFile());
        ProductImageStore store = new ProductImageStore(temporaryDirectory.resolve("verified-products"));
        String reference = store.importImage(source);
        Path stored = store.directory().resolve(reference);

        BufferedImage changed = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
        changed.setRGB(0, 0, 0x00ff00);
        Path altered = temporaryDirectory.resolve("altered.png");
        ImageIO.write(changed, "png", altered.toFile());
        Files.write(stored, Files.readAllBytes(altered));
        assertTrue(store.readImage(reference).isEmpty(), "Un PNG decodificable con otros bytes debe fallar el SHA-256.");
        assertTrue(store.resolve(reference).isEmpty());

        String oversizedReference = "f".repeat(64) + ".png";
        Files.write(store.directory().resolve(oversizedReference), new byte[(int) ProductImageStore.MAX_BYTES + 1]);
        assertTrue(store.readImage(oversizedReference).isEmpty(), "La lectura debe rechazar archivos mayores al límite.");
    }

    @Test
    void returnsFallbackForCorruptStoredImageInsteadOfThrowing() throws Exception {
        Path source = temporaryDirectory.resolve("valid.jpg");
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "jpg", source.toFile());
        ProductImageStore store = new ProductImageStore(temporaryDirectory.resolve("corrupt-products"));
        String reference = store.importImage(source);
        Files.writeString(store.directory().resolve(reference), "contenido alterado");

        assertTrue(store.readImage(reference).isEmpty());
        assertTrue(store.resolve(reference).isEmpty());
    }

    @Test
    void rejectsUnsupportedOrCorruptImageAndDoesNotCreateAStoredFile() throws Exception {
        Path source = temporaryDirectory.resolve("fake.png");
        Files.writeString(source, "not an image");
        Path storePath = temporaryDirectory.resolve("products");
        ProductImageStore store = new ProductImageStore(storePath);

        assertThrows(IOException.class, () -> store.importImage(source));
        assertFalse(Files.exists(storePath));
    }
}
