package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.google.protobuf.ByteString;
import io.orcher.OrcherException;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;

/** The engine keeps a failure's message as plain text, so no value may be in it. */
class CodecTest {
    record Item(int amount, LocalDate day, Color color) {}

    record Order(List<Item> items, Map<String, Item> byCustomer) {}

    enum Color {
        RED
    }

    static class Open {
        @JsonAnySetter public Map<String, Integer> rest = new HashMap<>();
    }

    static class Secretive {
        public String getName() {
            throw new IllegalStateException("secret");
        }
    }

    private static final String READ = "the input can't be read as ";
    private static final String HERE = "io.orcher.internal.CodecTest$";

    private final Codec codec = new Codec(Codec.DEFAULT_MAPPER);

    @Test
    void aValueThatDoesNotFitIsNotRepeated() {
        assertEquals(READ + "int: no int", refusal("\"secret\"", int.class));
        assertEquals(
                READ + HERE + "Item: no int at amount",
                refusal("{\"amount\":\"secret\"}", Item.class));
        assertEquals(
                READ + HERE + "Item: no java.time.LocalDate at day",
                refusal("{\"day\":\"secret\"}", Item.class));
        assertEquals(
                READ + HERE + "Item: no " + HERE + "Color at color",
                refusal("{\"color\":\"secret\"}", Item.class));
        assertEquals(
                READ + HERE + "Order: no int at items[1].amount",
                refusal("{\"items\":[{},{\"amount\":\"secret\"}]}", Order.class));
        assertEquals(READ + HERE + "Item: no " + HERE + "Item", refusal("\"secret\"", Item.class));
    }

    @Test
    void aNumberOutOfRangeIsNotRepeated() {
        String refused = refusal("{\"amount\":41111111111111}", Item.class);
        assertFalse(refused.contains("4111"), refused);
        assertTrue(refused.contains("amount"), refused);
    }

    @Test
    void brokenJsonIsNotRepeated() {
        assertEquals(READ + "int: it is not JSON", refusal("secret", int.class));
        String refused = refusal("{\"amount\":secret}", Item.class);
        assertTrue(refused.startsWith(READ + HERE + "Item: it is not JSON"), refused);
    }

    /** What a map holds is the value's, its keys as well. */
    @Test
    void keysAreNotNamed() {
        assertEquals(
                READ + HERE + "Order: no int at byCustomer[?].amount",
                refusal("{\"byCustomer\":{\"secret\":{\"amount\":\"x\"}}}", Order.class));
        String open = refusal("{\"secret\":\"x\"}", Open.class);
        assertFalse(open.contains("secret"), open);

        var strict =
                new Codec(
                        Codec.DEFAULT_MAPPER
                                .rebuild()
                                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                                .build());
        String unknown = refusal(strict, "{\"secret\":1}", Item.class);
        assertFalse(unknown.contains("secret"), unknown);
    }

    @Test
    void whatCannotBeWritten() {
        var getter =
                assertThrows(
                        OrcherException.class,
                        () -> codec.encode(List.of(new Secretive()), "the result"));
        assertEquals("the result can't be written as JSON: at [0].name", getter.getMessage());

        var strict =
                new Codec(
                        Codec.DEFAULT_MAPPER
                                .rebuild()
                                .enable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
                                .build());
        var type =
                assertThrows(
                        OrcherException.class, () -> strict.encode(new Object(), "the result"));
        assertTrue(type.getMessage().contains("java.lang.Object"), type.getMessage());

        var self = new HashMap<String, Object>();
        self.put("secret", self);
        var endless = assertThrows(OrcherException.class, () -> codec.encode(self, "the result"));
        assertFalse(endless.getMessage().contains("secret"), endless.getMessage());
        assertTrue(endless.getMessage().length() < 200, endless.getMessage());
    }

    private String refusal(String json, Type type) {
        return refusal(codec, json, type);
    }

    private static String refusal(Codec codec, String json, Type type) {
        var refused =
                assertThrows(
                        OrcherException.class,
                        () -> codec.decode(ByteString.copyFromUtf8(json), type, "the input"));
        assertNotNull(refused.getCause()); // which says more, in this program's own log
        assertFalse(refused.getMessage().contains("secret"), refused.getMessage());
        return refused.getMessage();
    }
}
