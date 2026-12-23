package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

class LibraryFileTest {
    private static final Path TEMPORARY = Path.of(System.getProperty("java.io.tmpdir"));

    @Test
    void platformsAreNamedAsTheirLibrariesAre() {
        assertEquals(
                new Platform("linux-x86_64", "liborcher_core.so"),
                Platform.of("Linux", "amd64", false));
        assertEquals(
                new Platform("linux-aarch64-musl", "liborcher_core.so"),
                Platform.of("Linux", "aarch64", true));
        assertEquals(
                new Platform("macos-aarch64", "liborcher_core.dylib"),
                Platform.of("Mac OS X", "aarch64", false));
        assertEquals(
                new Platform("windows-x86_64", "orcher_core.dll"),
                Platform.of("Windows Server 2025", "amd64", false));
        assertThrows(
                UnsupportedOperationException.class, () -> Platform.of("Linux", "s390x", false));
        assertThrows(
                UnsupportedOperationException.class, () -> Platform.of("SunOS", "amd64", false));
    }

    /** Windows keeps a loaded library's file, which a later process deletes. */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aPackagedLibraryLeavesNoFile() throws Exception {
        long before = copies();
        Path library = Path.of(System.getProperty("orcher.test.library"));
        try (InputStream packaged = Files.newInputStream(library)) {
            LibraryFile.loadCopy(packaged, library.getFileName().toString());
        }
        assertEquals(before, copies());
    }

    @Test
    void whatIsNotALibraryIsRefused() throws Exception {
        long before = copies();
        assertThrows(
                UnsatisfiedLinkError.class,
                () ->
                        LibraryFile.loadCopy(
                                new ByteArrayInputStream(new byte[] {1, 2, 3}),
                                Platform.current().libraryFile()));
        assertTrue(copies() <= before);
    }

    private static long copies() throws Exception {
        try (Stream<Path> files = Files.list(TEMPORARY)) {
            return files.filter(f -> f.getFileName().toString().startsWith("orcher-core-")).count();
        }
    }
}
