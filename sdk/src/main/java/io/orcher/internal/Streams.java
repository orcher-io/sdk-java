package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.OrcherException;
import io.orcher.StreamWriter;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.StreamAppended;
import io.orcher.internal.proto.host.StreamChunk;
import java.util.function.Supplier;

/** What tasks and operations write to streams through. */
public interface Streams {
    StreamAppended appendStream(StreamAppend append)
            throws CoreException, InterruptedException, InvalidProtocolBufferException;

    /**
     * @param by an append that says who writes
     * @param cancelled is told that the engine asked the writer to stop
     */
    default StreamWriter writer(
            String name, Codec codec, Supplier<StreamAppend.Builder> by, Runnable cancelled) {
        if (name.isBlank()) {
            throw new IllegalArgumentException("a stream needs a name");
        }
        return new StreamWriter() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public long write(Object value) {
                String what = "a value of stream \"" + name + "\"";
                var chunk =
                        StreamChunk.newBuilder()
                                .setStream(name)
                                .setData(Codec.payload(codec.encode(value, what)));
                StreamAppend append = by.get().addChunks(chunk).build();
                StreamAppended appended = Errors.asking(() -> appendStream(append));
                if (appended.getCancelRequested()) {
                    cancelled.run();
                }
                if (appended.getOffsetsCount() != 1) {
                    throw new OrcherException(what + " was given no offset");
                }
                return appended.getOffsets(0);
            }
        };
    }
}
