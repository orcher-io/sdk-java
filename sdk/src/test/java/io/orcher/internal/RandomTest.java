package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.protobuf.ByteString;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The values sdk-core publishes for its generator, which every SDK must reproduce. */
class RandomTest {
    @Test
    void valuesAreSdkCores() throws Exception {
        JsonNode cases;
        try (var file = RandomTest.class.getResourceAsStream("/random_v1.json")) {
            cases = Codec.DEFAULT_MAPPER.readTree(file).get("cases");
        }
        assertFalse(cases.isEmpty());
        for (JsonNode c : cases) {
            // The published values are drawn one after another, in this order.
            var random =
                    new Random(
                            ByteString.copyFrom(HexFormat.of().parseHex(c.get("seed").asString())));
            check(c, "next_u64", r -> Long.toUnsignedString(r.next()), random);
            check(c, "next_f64", Random::random, random);
            check(c, "below_10", r -> r.randomRange(0, 10), random);
            check(c, "range_minus50_50", r -> r.randomRange(-50, 50), random);
            check(c, "next_bool", Random::bool, random);
            List<Integer> shuffled = numbers(10);
            random.shuffle(shuffled);
            assertEquals(texts(c.get("shuffle_0_to_9")), texts(shuffled));
            assertEquals(
                    texts(c.get("sample_5_of_20")), texts(random.chooseMultiple(numbers(20), 5)));
            assertEquals(c.get("uuid").asString(), random.uuid());
        }
    }

    private static void check(
            JsonNode c, String name, Function<Random, Object> draw, Random random) {
        var drawn = Stream.generate(() -> draw.apply(random)).limit(c.get(name).size()).toList();
        assertEquals(texts(c.get(name)), texts(drawn), name);
    }

    private static List<Integer> numbers(int n) {
        return new ArrayList<>(IntStream.range(0, n).boxed().toList());
    }

    private static List<String> texts(JsonNode values) {
        return values.valueStream().map(JsonNode::asString).toList();
    }

    private static List<String> texts(List<?> values) {
        return values.stream().map(Object::toString).toList();
    }
}
