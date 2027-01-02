package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class LogLineTest {
    @Test
    void ordinaryTextIsUnchanged() {
        String text = "workflow id C:\\orders\\1, æøå, \uD83D\uDE00";
        assertSame(text, LogLine.of(text));
    }

    @Test
    void whatBreaksALineIsEscaped() {
        assertEquals(
                "a\\nb\\r\\tc\\u0000\\u001B\\u007F\\u0085\\u2028\\u2029",
                LogLine.of("a\nb\r\tc\0\033\177\205" + (char) 0x2028 + (char) 0x2029));
    }
}
