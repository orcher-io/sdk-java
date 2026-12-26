package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.orcher.internal.proto.host.LogLevel;
import io.orcher.internal.proto.host.LogRecord;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class CoreLogTest {
    private final BlockingQueue<String> seen = new LinkedBlockingQueue<>();
    private final Logger logger = Logger.getLogger("io.orcher.Core");
    private final Handler handler =
            new Handler() {
                @Override
                public void publish(java.util.logging.LogRecord entry) {
                    seen.add(entry.getLevel() + " " + entry.getMessage());
                    if (entry.getMessage().equals("bad handler")) {
                        throw new IllegalStateException("the handler failed");
                    }
                }

                @Override
                public void flush() {}

                @Override
                public void close() {}
            };

    @BeforeEach
    void listen() {
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        TestCore.core();
    }

    @AfterEach
    void stopListening() {
        logger.removeHandler(handler);
        logger.setLevel(null);
    }

    @Test
    void theLibrarysRecordsReachTheLogger() throws Exception {
        log(
                record(LogLevel.LOG_LEVEL_ERROR, "can't open {0}")
                        .putFields("workflow_id", "order-1")
                        .putFields("error", "no key"));
        assertEquals("SEVERE can't open {0} (error=no key, workflow_id=order-1)", next());
        log(record(LogLevel.LOG_LEVEL_WARN, "lost the engine"));
        assertEquals("WARNING lost the engine", next());
        log(record(LogLevel.LOG_LEVEL_INFO, "a poller started"));
        assertEquals("FINE a poller started", next());
        log(record(LogLevel.LOG_LEVEL_DEBUG, "polled"));
        assertEquals("FINER polled", next());
    }

    @Test
    void itSaysHowManyWereDropped() throws Exception {
        log(record(LogLevel.LOG_LEVEL_WARN, "still here").setDroppedBefore(3));
        assertEquals(
                "WARNING 3 earlier messages of the core library were dropped: they came faster than"
                        + " they were logged",
                next());
        assertEquals("WARNING still here", next());
    }

    @Test
    void aHandlerThatFailsDoesNotEndTheLog() throws Exception {
        log(record(LogLevel.LOG_LEVEL_WARN, "bad handler"));
        assertEquals("WARNING bad handler", next());
        log(record(LogLevel.LOG_LEVEL_WARN, "after it"));
        assertEquals("WARNING after it", next());
    }

    @Test
    void theLoggersLevelIsAskedOfTheLibrary() {
        assertEquals(LogLevel.LOG_LEVEL_DEBUG_VALUE, wanted(Level.ALL));
        assertEquals(LogLevel.LOG_LEVEL_INFO_VALUE, wanted(Level.FINE));
        assertEquals(LogLevel.LOG_LEVEL_WARN_VALUE, wanted(Level.INFO));
        assertEquals(LogLevel.LOG_LEVEL_ERROR_VALUE, wanted(Level.SEVERE));
        assertEquals(0, wanted(Level.OFF));
    }

    private int wanted(Level level) {
        logger.setLevel(level);
        return CoreLog.wanted();
    }

    private String next() throws InterruptedException {
        return seen.poll(30, TimeUnit.SECONDS);
    }

    private static LogRecord.Builder record(LogLevel level, String message) {
        return LogRecord.newBuilder().setLevel(level).setMessage(message);
    }

    private static void log(LogRecord.Builder entry) {
        TestCore.log(entry.build().toByteArray());
    }
}
