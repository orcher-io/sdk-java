package io.orcher.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Loads the core library into this process: the file named by the system property {@code
 * orcher.core.library} or the variable {@code ORCHER_CORE_LIBRARY}, or else the one packaged for
 * this platform.
 */
final class LibraryFile {
    static final String PROPERTY = "orcher.core.library";
    static final String VARIABLE = "ORCHER_CORE_LIBRARY";

    private LibraryFile() {}

    static void load() {
        String named = System.getProperty(PROPERTY, System.getenv(VARIABLE));
        if (named != null && !named.isBlank()) {
            System.load(Path.of(named).toAbsolutePath().toString());
            return;
        }
        Platform platform = Platform.current();
        String resource = "io/orcher/native/" + platform.name() + "/" + platform.libraryFile();
        // The class loader finds it on the module path too, where it is in another module.
        ClassLoader loader = LibraryFile.class.getClassLoader();
        try (InputStream packaged = loader.getResourceAsStream(resource)) {
            if (packaged == null) {
                throw new UnsatisfiedLinkError(
                        "the ORCHER core library for "
                                + platform.name()
                                + " is not on the classpath. Add the artifact orcher-native-"
                                + platform.name()
                                + ", or set "
                                + VARIABLE
                                + " to the library's path");
            }
            byte[] library = packaged.readAllBytes();
            if (platform.name().startsWith("windows")) {
                Path cache =
                        userCache(System.getenv("LOCALAPPDATA"), System.getProperty("user.home"));
                System.load(cached(cache, library, platform.libraryFile()).toString());
            } else {
                loadCopy(library, platform.libraryFile());
            }
        } catch (IOException e) {
            UnsatisfiedLinkError error =
                    new UnsatisfiedLinkError(
                            "the ORCHER core library could not be written: "
                                    + e
                                    + ". Set "
                                    + VARIABLE
                                    + " to the library's path, or make "
                                    + (platform.name().startsWith("windows")
                                            ? "%LOCALAPPDATA% a folder that can be written"
                                            : System.getProperty("java.io.tmpdir")
                                                    + " writable, or name another folder with"
                                                    + " -Djava.io.tmpdir"));
            error.initCause(e);
            throw error;
        }
    }

    /**
     * Loads a library from a file of its own, since Java loads libraries from files only. The
     * folder is new and this user's alone, so nobody else can put another library in its place.
     * Linux and macOS keep what is loaded when its file goes.
     */
    static void loadCopy(byte[] library, String fileName) throws IOException {
        Path folder = Files.createTempDirectory("orcher-core-");
        Path file = folder.resolve(fileName);
        try {
            Files.write(file, library, StandardOpenOption.CREATE_NEW);
            System.load(file.toString());
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(folder);
        }
    }

    /** Where Windows keeps what programs save for this user alone. */
    static Path userCache(String localAppData, String home) {
        return localAppData == null || localAppData.isBlank()
                ? Path.of(home, "AppData", "Local").toAbsolutePath()
                : Path.of(localAppData).toAbsolutePath();
    }

    /**
     * The library's file in the user's cache, written if it isn't there. Windows can't delete a
     * library that is loaded, so its programs share one file. The folder has the name of the
     * content's hash, so that versions don't share it.
     */
    static Path cached(Path cache, byte[] library, String fileName) throws IOException {
        Path folder = cache.resolve("orcher").resolve("core").resolve(sha256(library));
        Path file = folder.resolve(fileName);
        // It is loaded into this process, so all of it is compared.
        if (holds(file, library)) {
            return file;
        }
        Files.createDirectories(folder);
        // Renamed once it is complete, so that no program finds half of it, or none in between.
        Path partial = Files.createTempFile(folder, fileName, ".tmp");
        try {
            Files.write(partial, library);
            Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // Another program may have written it since, and loaded it.
            if (!holds(file, library)) {
                throw e;
            }
        } finally {
            Files.deleteIfExists(partial);
        }
        return file;
    }

    private static boolean holds(Path file, byte[] library) {
        try {
            return Files.size(file) == library.length
                    && Arrays.equals(Files.readAllBytes(file), library);
        } catch (IOException e) {
            return false;
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }
}
