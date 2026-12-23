package io.orcher.testing;

import com.google.protobuf.ByteString;
import io.orcher.internal.Codec;
import io.orcher.internal.Streams;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.StreamAppended;
import io.orcher.internal.proto.host.StreamChunk;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Keeps what is written to streams. */
class MemoryStreams implements Streams {
    private final Map<String, List<ByteString>> written = new HashMap<>();

    @Override
    public synchronized StreamAppended appendStream(StreamAppend append) {
        var answer = StreamAppended.newBuilder();
        for (StreamChunk chunk : append.getChunksList()) {
            List<ByteString> stream =
                    written.computeIfAbsent(chunk.getStream(), name -> new ArrayList<>());
            answer.addOffsets(stream.size());
            stream.add(chunk.getData().getData());
        }
        return answer.build();
    }

    synchronized <T> List<T> values(Codec codec, String stream, Class<T> type) {
        return read(codec, written.getOrDefault(stream, List.of()), type, "stream " + stream);
    }

    static <T> List<T> read(Codec codec, List<ByteString> values, Class<T> type, String what) {
        var read = new ArrayList<T>();
        for (ByteString data : values) {
            @SuppressWarnings("unchecked") // it is read as this type
            T value = (T) codec.decode(data, type, what);
            read.add(value);
        }
        return read;
    }
}
