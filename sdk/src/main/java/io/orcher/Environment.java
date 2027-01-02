package io.orcher;

import io.orcher.internal.proto.host.ConnectOptions;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * What a client or a worker takes from the environment when the code gives no value. An empty value
 * counts as none, in the code and in a variable. The names are those of the Go and Rust SDKs.
 */
record Environment(UnaryOperator<String> variables) {
    static final Environment OF_THE_PROCESS = new Environment(System::getenv);

    /** A variable's value, or "" when it is not set. */
    String get(String variable) {
        String value = variables.apply(variable);
        return value == null ? "" : value.strip();
    }

    /** Fills in what the code left out, but no API key when {@code noApiKey}. */
    ConnectOptions complete(ConnectOptions.Builder given, boolean noApiKey) {
        var options = given.clone();
        options.setUrl(first(given.getUrl(), "ORCHER_SERVER_URL", "http://localhost:50051"));
        options.setNamespace(first(given.getNamespace(), "ORCHER_NAMESPACE", "default"));
        options.setApiKey(noApiKey ? "" : first(given.getApiKey(), "ORCHER_API_KEY", ""));
        return options.build();
    }

    private String first(String given, String variable, String otherwise) {
        if (!given.isBlank()) {
            return given.strip();
        }
        String value = get(variable);
        return value.isEmpty() ? otherwise : value;
    }

    /** The number of live runs, or 0 when the variable is not set or is a problem. */
    int maxLiveRuns(List<String> problems) {
        String value = get("ORCHER_MAX_LIVE_RUNS");
        if (value.isEmpty()) {
            return 0;
        }
        try {
            int n = Integer.parseInt(value);
            if (n >= 0) {
                return n;
            }
        } catch (NumberFormatException e) {
            // Told below.
        }
        problems.add(
                "ORCHER_MAX_LIVE_RUNS must be a whole number of at least 0, not \"" + value + "\"");
        return 0;
    }
}
