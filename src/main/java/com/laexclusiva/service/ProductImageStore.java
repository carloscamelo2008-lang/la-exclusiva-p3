package com.laexclusiva.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/** Almacena fotografías locales por SHA-256 y admite exclusivamente PNG/JPEG pequeños y decodificables. */
public final class ProductImageStore {
    public static final String DIRECTORY_ENV = "LAEXCLUSIVA_PRODUCT_IMAGES_DIR";
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final long MAX_PIXELS = 12_000_000L;
    private final Path directory;

    /** Crea el almacén en una carpeta persistente local. */
    public ProductImageStore(Path directory) {
        if (directory == null) throw new IllegalArgumentException("La carpeta de fotografías es obligatoria.");
        this.directory = directory.toAbsolutePath().normalize();
    }

    /** Usa {@value #DIRECTORY_ENV} o una carpeta estable dentro del perfil del usuario. */
    public static ProductImageStore fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    /** Construye la ruta desde una configuración inyectada, útil para pruebas. */
    public static ProductImageStore fromEnvironment(Map<String, String> environment) {
        if (environment == null) throw new IllegalArgumentException("El entorno de imágenes es obligatorio.");
        String configured = environment.get(DIRECTORY_ENV);
        Path path = configured == null || configured.isBlank()
                ? Path.of(System.getProperty("user.home"), "La Exclusiva", "Productos")
                : Path.of(configured.trim());
        return new ProductImageStore(path);
    }

    /**
     * Valida la fotografía y publica su contenido mediante un archivo temporal en la carpeta del almacén.
     * El nombre derivado del hash no expone la ruta de origen y el destino visible se publica completo.
     *
     * @param source archivo seleccionado por una persona administradora
     * @return nombre relativo estable para guardarlo junto al producto
     * @throws IOException si el archivo no es legible, soportado o seguro para decodificar
     */
    public String importImage(Path source) throws IOException {
        if (source == null || Files.isSymbolicLink(source) || !Files.isRegularFile(source)) {
            throw new IOException("Seleccione un archivo de imagen normal.");
        }
        long size = Files.size(source);
        if (size <= 0 || size > MAX_BYTES) throw new IOException("La imagen debe pesar entre 1 byte y 5 MB.");
        byte[] bytes = readBounded(source);
        if (bytes.length != size || bytes.length > MAX_BYTES) {
            throw new IOException("El archivo cambió durante la lectura o supera 5 MB.");
        }
        String extension = validateImage(bytes);
        String filename = sha256(bytes) + "." + extension;
        prepareDirectory();
        Path destination = resolvePath(filename);
        Path staged = Files.createTempFile(directory, ".product-image-", ".tmp");
        try {
            Files.write(staged, bytes, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                // Un enlace duro publica de forma atómica el archivo completo y falla si el destino existe.
                Files.createLink(destination, staged);
            } catch (java.nio.file.FileAlreadyExistsException duplicateContent) {
                verifyExisting(destination, bytes);
            } catch (UnsupportedOperationException | IOException linkUnavailable) {
                try {
                    // Fallback en la misma carpeta; conserva el contrato de no reemplazar destinos.
                    Files.move(staged, destination);
                } catch (java.nio.file.FileAlreadyExistsException duplicateContent) {
                    verifyExisting(destination, bytes);
                } catch (IOException moveFailure) {
                    moveFailure.addSuppressed(linkUnavailable);
                    throw moveFailure;
                }
            }
        } finally {
            Files.deleteIfExists(staged);
        }
        return filename;
    }

    /**
     * Resuelve una referencia solo si el archivo almacenado conserva tamaño, formato y hash válidos.
     * Una imagen ausente o alterada se considera opcional y no bloquea las operaciones comerciales.
     *
     * @param filename nombre de archivo con hash SHA-256
     * @return la ruta solo cuando el archivo existe y su contenido pasa las validaciones
     */
    public Optional<Path> resolve(String filename) {
        if (filename == null) return Optional.empty();
        Path path = resolvePath(filename);
        return readImage(filename).isPresent() ? Optional.of(path) : Optional.empty();
    }

    /**
     * Lee una fotografía solo después de comprobar tamaño, formato decodificable y SHA-256.
     * El arreglo devuelto contiene exactamente los bytes que se validaron, evitando una segunda lectura
     * susceptible a cambios entre la verificación y la visualización.
     *
     * @param filename nombre hash persistido por el producto
     * @return los bytes verificados o vacío si el archivo falta, está alterado o no es seguro
     */
    public Optional<byte[]> readImage(String filename) {
        if (filename == null) return Optional.empty();
        final Path path;
        try {
            path = resolvePath(filename);
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path)) return Optional.empty();
            long size = Files.size(path);
            if (size <= 0 || size > MAX_BYTES) return Optional.empty();
            byte[] bytes = readBounded(path);
            if (bytes.length != size || bytes.length == 0 || bytes.length > MAX_BYTES) return Optional.empty();
            String extension = validateImage(bytes);
            String expectedExtension = filename.endsWith(".png") ? "png" : "jpg";
            String expectedHash = filename.substring(0, filename.lastIndexOf('.'));
            if (!extension.equals(expectedExtension) || !sha256(bytes).equals(expectedHash)) {
                return Optional.empty();
            }
            return Optional.of(bytes);
        } catch (IOException | IllegalArgumentException | SecurityException invalidOrUnavailable) {
            return Optional.empty();
        }
    }

    /** Devuelve la carpeta configurada para respaldos locales. */
    public Path directory() {
        return directory;
    }

    private void prepareDirectory() throws IOException {
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory)) {
            throw new IOException("La carpeta de fotografías no es válida.");
        }
    }

    private static byte[] readBounded(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > MAX_BYTES) return new byte[0];
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static void verifyExisting(Path destination, byte[] expected) throws IOException {
        if (Files.isSymbolicLink(destination) || !Files.isRegularFile(destination)
                || Files.size(destination) != expected.length
                || !java.util.Arrays.equals(Files.readAllBytes(destination), expected)) {
            throw new IOException("La referencia de imagen existente no coincide con su contenido.");
        }
    }

    private Path resolvePath(String filename) {
        if (!filename.matches("[0-9a-f]{64}\\.(png|jpg)")) {
            throw new IllegalArgumentException("La referencia de fotografía no es válida.");
        }
        Path path = directory.resolve(filename).normalize();
        if (!directory.equals(path.getParent())) throw new IllegalArgumentException("La ruta de fotografía no es válida.");
        return path;
    }

    private static String validateImage(byte[] bytes) throws IOException {
        String extension;
        if (bytes.length >= 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G') {
            extension = "png";
        } else if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff
                && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            extension = "jpg";
        } else {
            throw new IOException("Formato no admitido: use una fotografía PNG o JPEG.");
        }
        try (ByteArrayInputStream input = new ByteArrayInputStream(bytes);
             ImageInputStream imageInput = ImageIO.createImageInputStream(input)) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) throw new IOException("La fotografía no se puede decodificar.");
            ImageReader reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new IOException("La imagen supera el tamaño de píxeles permitido.");
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null) throw new IOException("La fotografía no se pudo leer.");
            } finally {
                reader.dispose();
            }
        }
        return extension;
    }

    private static String sha256(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossibleOnJava17) {
            throw new IOException("No está disponible SHA-256 para la fotografía.");
        }
    }
}
