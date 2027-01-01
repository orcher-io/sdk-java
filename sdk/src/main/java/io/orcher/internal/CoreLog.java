package io.orcher.internal;

import io.orcher.internal.proto.host.LogLevel;
import io.orcher.internal.proto.host.LogRecord;
import java.lang.System.Logger.Level;
import java.util.TreeMap;

/**
 * Writes what the core library logs to the logger {@code io.orcher.Core}.
 *
 * <p>The library's warnings and errors keep their level. What it tells about its own work, such as
 * a poller that starts, is one level lower here than there: its info is DEBUG, and the rest is
 * TRACE.
 */
final class CoreLog {
    private static final System.Logger LOG = System.getLogger("io.orcher.Core");

    private CoreLog() {}

    /** The least severe level worth asking the library for, as its number; 0 for none. */
    static int wanted() {
        if (LOG.isLoggable(Level.TRACE)) {
            return LogLevel.LOG_LEVEL_DEBUG_VALUE;
        }
        if (LOG.isLoggable(Level.DEBUG)) {
            return LogLevel.LOG_LEVEL_INFO_VALUE;
        }
        if (LOG.isLoggable(Level.WARNING)) {
            return LogLevel.LOG_LEVEL_WARN_VALUE;
        }
        return LOG.isLoggable(Level.ERROR) ? LogLevel.LOG_LEVEL_ERROR_VALUE : 0;
    }

    static void write(LogRecord entry) {
        if (entry.getDroppedBefore() > 0) {
            LOG.log(
                    Level.WARNING,
                    entry.getDroppedBefore()
                            + " earlier messages of the core library were dropped: they came faster"
                            + " than they were logged");
        }
        Level level =
                switch (entry.getLevel()) {
                    case LOG_LEVEL_ERROR -> Level.ERROR;
                    case LOG_LEVEL_INFO -> Level.DEBUG;
                    case LOG_LEVEL_DEBUG, LOG_LEVEL_TRACE -> Level.TRACE;
                    default -> Level.WARNING;
                };
        LOG.log(level, LogLine.of(text(entry)));
    }

    /** The message, then the fields by name. */
    private static String text(LogRecord entry) {
        if (entry.getFieldsMap().isEmpty()) {
            return entry.getMessage();
        }
        var fields = new StringBuilder();
        new TreeMap<>(entry.getFieldsMap())
                .forEach(
                        (name, value) ->
                                fields.append(fields.isEmpty() ? " (" : ", ")
                                        .append(name)
                                        .append('=')
                                        .append(value));
        return entry.getMessage() + fields + ")";
    }
}
