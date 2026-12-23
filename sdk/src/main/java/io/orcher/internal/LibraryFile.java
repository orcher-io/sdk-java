package io.orcher.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads the core library into this process: the file named by the system property {@code
 * orcher.core.library} or the variable {@code ORCHER_CORE_LIBRARY}, or else the one packaged for
 * this platform.
 */
final class LibraryFile {
    static final String PROPERTY = "orcher.core.library";
    static final String VARIABLE = "ORCHER_CORE_LIBRARY";
    private static final String PREFIX = "orcher-core-";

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
            loadCopy(packaged, platform.libraryFile());
        } catch (IOException e) {
            UnsatisfiedLinkError error =
                    new UnsatisfiedLinkError(
                            "the ORCHER core library could not be written to "
                                    + System.getProperty("java.io.tmpdir")
                                    + ". Make that folder writable, name another with"
                                    + " -Djava.io.tmpdir, or set "
                                    + VARIABLE
                                    + " to the library's path");
            error.initCause(e);
            throw error;
        }
    }

    /**
     * Loads a library from a file of its own, since Java loads libraries from files only. The
     * folder is new and this user's alone, so nobody else can put another library in its place.
     */
    static void loadCopy(InputStream library, String fileName) throws IOException {
        Path temporary = Path.of(System.getProperty("java.io.tmpdir"));
        deleteUnused(temporary);
        Path folder = Files.createTempDirectory(temporary, PREFIX);
        Path file = folder.resolve(fileName);
        try {
            Files.copy(library, file);
            System.load(file.toString());
        } finally {
            // Linux and macOS keep what is loaded when its file goes. Windows refuses to delete it
            // until this process ends, and leaves that to a later one.
            delete(folder);
        }
    }

    /** Deletes what earlier processes left on Windows. Those still running keep theirs. */
    private static void deleteUnused(Path temporary) {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            return;
        }
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(temporary, PREFIX + "*")) {
            for (Path folder : folders) {
                delete(folder);
            }
        } catch (IOException e) {
            // It is only tidying up.
        }
    }

    private static void delete(Path folder) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                Files.deleteIfExists(file);
            }
            Files.deleteIfExists(folder);
        } catch (IOException e) {
            // It is in use.
        }
    }
}
