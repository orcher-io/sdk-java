package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class LibraryFileTest {
    private static final byte[] LIBRARY = {1, 2, 3};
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

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aPackagedLibraryLeavesNoFile() throws Exception {
        long before = copies();
        Path library = Path.of(System.getProperty("orcher.test.library"));
        LibraryFile.loadCopy(Files.readAllBytes(library), library.getFileName().toString());
        assertEquals(before, copies());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void whatIsNotALibraryIsRefused() throws Exception {
        long before = copies();
        assertThrows(
                UnsatisfiedLinkError.class,
                () -> LibraryFile.loadCopy(LIBRARY, Platform.current().libraryFile()));
        assertEquals(before, copies());
    }

    @Test
    void theCacheIsTheUsersOwn(@TempDir Path home) {
        Path named = home.resolve("named");
        assertEquals(named, LibraryFile.userCache(named.toString(), home.toString()));
        for (String unset : new String[] {null, " "}) {
            assertEquals(
                    home.resolve("AppData").resolve("Local"),
                    LibraryFile.userCache(unset, home.toString()));
        }
    }

    @Test
    void aCachedLibraryIsWrittenOnce(@TempDir Path cache) throws Exception {
        Path file = LibraryFile.cached(cache, LIBRARY, "orcher_core.dll");
        assertTrue(file.startsWith(cache.resolve("orcher").resolve("core")), file.toString());
        assertArrayEquals(LIBRARY, Files.readAllBytes(file));
        var written = FileTime.fromMillis(1_000_000);
        Files.setLastModifiedTime(file, written);

        assertEquals(file, LibraryFile.cached(cache, LIBRARY, "orcher_core.dll"));
        assertEquals(written, Files.getLastModifiedTime(file));
        assertNotEquals(file, LibraryFile.cached(cache, new byte[] {4}, "orcher_core.dll"));
        assertEquals(List.of(file), files(file.getParent()));
    }

    @Test
    void aCachedLibraryThatWasChangedIsReplaced(@TempDir Path cache) throws Exception {
        Path file = LibraryFile.cached(cache, LIBRARY, "orcher_core.dll");
        for (byte[] other : List.of(new byte[] {1, 2}, new byte[] {1, 2, 4})) {
            Files.write(file, other);
            LibraryFile.cached(cache, LIBRARY, "orcher_core.dll");
            assertArrayEquals(LIBRARY, Files.readAllBytes(file));
        }
        assertEquals(List.of(file), files(file.getParent()));
    }

    /** Many programs may start at once on a new machine. */
    @Test
    void programsThatStartTogetherShareTheFile(@TempDir Path cache) throws Exception {
        byte[] library = new byte[1 << 20];
        new Random(1).nextBytes(library);
        try (var threads = Executors.newFixedThreadPool(8)) {
            var found = new ArrayList<Future<byte[]>>();
            for (int i = 0; i < 32; i++) {
                found.add(
                        threads.submit(
                                () ->
                                        Files.readAllBytes(
                                                LibraryFile.cached(cache, library, "core.dll"))));
            }
            for (var each : found) {
                assertArrayEquals(library, each.get());
            }
        }
    }

    private static List<Path> files(Path folder) throws Exception {
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    private static long copies() throws Exception {
        try (Stream<Path> files = Files.list(TEMPORARY)) {
            return files.filter(f -> f.getFileName().toString().startsWith("orcher-core-")).count();
        }
    }
}
