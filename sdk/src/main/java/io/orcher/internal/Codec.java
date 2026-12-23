package io.orcher.internal;

import com.google.protobuf.ByteString;
import io.orcher.OrcherException;
import io.orcher.internal.proto.kernel.Payload;
import java.lang.reflect.Type;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Values as JSON, the encoding every ORCHER SDK reads and writes. */
public final class Codec {
    private static final ByteString JSON = ByteString.copyFromUtf8("json");

    /**
     * Writes fields in the order they are declared, as the other SDKs do, and reads a number that
     * is missing as 0, so that a field can be added to a type whose values are already recorded.
     */
    public static final JsonMapper DEFAULT_MAPPER =
            JsonMapper.builder()
                    .disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .build();

    private final JsonMapper mapper;

    public Codec(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * @param what says what the value is, for the message when it can't be written
     */
    public ByteString encode(Object value, String what) {
        try {
            return ByteString.copyFrom(mapper.writeValueAsBytes(value));
        } catch (JacksonException e) {
            throw new OrcherException(
                    what + " can't be written as JSON: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * Reads a value; no bytes at all are null.
     *
     * @param type its type, or null for one that has no value
     */
    public Object decode(ByteString data, Type type, String what) {
        if (type == null || type == Void.class || data.isEmpty()) {
            return null;
        }
        try {
            return mapper.readValue(data.toByteArray(), mapper.constructType(type));
        } catch (JacksonException e) {
            throw new OrcherException(
                    what
                            + " can't be read as "
                            + type.getTypeName()
                            + ": "
                            + e.getOriginalMessage(),
                    e);
        }
    }

    public static Payload payload(ByteString data) {
        return Payload.newBuilder().setData(data).putMetadata("encoding", JSON).build();
    }

    /** The one value a call carries, or no bytes for none. */
    static ByteString first(List<Payload> payloads) {
        return payloads.isEmpty() ? ByteString.EMPTY : payloads.get(0).getData();
    }
}
