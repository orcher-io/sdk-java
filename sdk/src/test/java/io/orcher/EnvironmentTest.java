package io.orcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.orcher.internal.proto.host.ConnectOptions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EnvironmentTest {
    private static final Environment SET =
            new Environment(
                    Map.of(
                                    "ORCHER_SERVER_URL", "https://engine.example ",
                                    "ORCHER_NAMESPACE", " shop",
                                    "ORCHER_API_KEY", "from-env\n",
                                    "ORCHER_MAX_LIVE_RUNS", " 200 ")
                            ::get);

    private static List<Object> settings(Worker.Builder builder) {
        var options = builder.taskQueue("q").definitions(WorkerTest.Second.class).build().options;
        ConnectOptions connection = options.getConnection();
        return List.of(
                connection.getUrl(),
                connection.getNamespace(),
                connection.getApiKey(),
                options.getMaxLiveRuns());
    }

    private static Worker.Builder worker(Map<String, String> variables) {
        return new Worker.Builder(new Environment(variables::get));
    }

    @Test
    void codeWinsThenTheEnvironmentThenTheDefault() {
        List<Object> defaults = List.of("http://localhost:50051", "default", "", 0);
        assertEquals(defaults, settings(worker(Map.of())));
        assertEquals(
                defaults,
                settings(
                        worker(
                                Map.of(
                                        "ORCHER_SERVER_URL", " ",
                                        "ORCHER_NAMESPACE", "",
                                        "ORCHER_API_KEY", " ",
                                        "ORCHER_MAX_LIVE_RUNS", ""))));

        List<Object> environment = List.of("https://engine.example", "shop", "from-env", 200);
        assertEquals(environment, settings(new Worker.Builder(SET)));
        assertEquals(
                environment,
                settings(new Worker.Builder(SET).serverUrl("").namespace("").apiKey(" ")));
        assertEquals(
                List.of("http://code:1", "code", "in-code", 0),
                settings(
                        new Worker.Builder(SET)
                                .serverUrl("http://code:1")
                                .namespace("code")
                                .apiKey("in-code")
                                .maxLiveRuns(0)));
    }

    @Test
    void aClientReadsThemToo() {
        ConnectOptions connection = new Client.Builder(SET).namespace("code").connection();
        assertEquals("https://engine.example", connection.getUrl());
        assertEquals("code", connection.getNamespace());
        assertEquals("from-env", connection.getApiKey());
    }

    @Test
    void codeCanSendNoKey() {
        assertEquals("", settings(new Worker.Builder(SET).noApiKey()).get(2));
        assertEquals("", settings(new Worker.Builder(SET).apiKey("a").noApiKey()).get(2));
        assertEquals("", settings(new Worker.Builder(SET).noApiKey().apiKey("")).get(2));
        assertEquals("a", settings(new Worker.Builder(SET).noApiKey().apiKey("a")).get(2));
        assertEquals("", new Client.Builder(SET).noApiKey().connection().getApiKey());
        assertEquals("a", new Client.Builder(SET).noApiKey().apiKey("a").connection().getApiKey());
    }

    @Test
    void aNumberOfLiveRunsThatIsNoneIsRefused() {
        for (String value : List.of("many", "-1", "1.5", "99999999999")) {
            var variables = Map.of("ORCHER_MAX_LIVE_RUNS", value);
            var thrown =
                    assertThrows(RuntimeException.class, () -> settings(worker(variables)), value);
            assertTrue(thrown.getMessage().contains("ORCHER_MAX_LIVE_RUNS"), thrown.getMessage());
            assertEquals(5, settings(worker(variables).maxLiveRuns(5)).get(3));
        }
    }
}
