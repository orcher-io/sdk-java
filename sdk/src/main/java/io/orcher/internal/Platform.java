package io.orcher.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * The platform this Java runs on, as the core library is built for it.
 *
 * @param name the platform's name, such as {@code linux-x86_64} or {@code linux-aarch64-musl}
 * @param libraryFile the library's file name there
 */
record Platform(String name, String libraryFile) {
    static Platform current() {
        return of(System.getProperty("os.name"), System.getProperty("os.arch"), runsOnMusl());
    }

    static Platform of(String osName, String osArch, boolean musl) {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch =
                switch (osArch.toLowerCase(Locale.ROOT)) {
                    case "amd64", "x86_64" -> "x86_64";
                    case "aarch64", "arm64" -> "aarch64";
                    default -> null;
                };
        if (arch != null) {
            if (os.startsWith("linux")) {
                return new Platform("linux-" + arch + (musl ? "-musl" : ""), "liborcher_core.so");
            }
            if (os.startsWith("mac")) {
                return new Platform("macos-" + arch, "liborcher_core.dylib");
            }
            if (os.startsWith("windows")) {
                return new Platform("windows-" + arch, "orcher_core.dll");
            }
        }
        throw new UnsupportedOperationException(
                "ORCHER has no core library for " + osName + " on " + osArch);
    }

    /** Whether this process uses musl, as on Alpine, by the loader it was started with. */
    private static boolean runsOnMusl() {
        Path maps = Path.of("/proc/self/maps");
        if (!Files.isReadable(maps)) {
            return false;
        }
        try {
            // Paths in it may be in any encoding, and the loader's is ASCII.
            return Files.readString(maps, StandardCharsets.ISO_8859_1).contains("/ld-musl-");
        } catch (IOException e) {
            return false;
        }
    }
}
