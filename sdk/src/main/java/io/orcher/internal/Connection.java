package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.proto.client.ClientAnswer;
import io.orcher.internal.proto.client.ClientCall;
import io.orcher.internal.proto.host.ConnectOptions;

/** A client in the core library. It connects on its first call. */
public final class Connection implements AutoCloseable {
    private final Core core = Core.get();
    private final Handle handle;

    public Connection(ConnectOptions options) throws CoreException {
        var address = new long[1];
        Core.direct(
                answer ->
                        NativeCore.clientConnect(
                                core.runtime(), options.toByteArray(), address, answer));
        handle = new Handle(address[0], NativeCore::clientFree);
    }

    public ClientAnswer call(ClientCall call)
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        byte[] data = call.toByteArray();
        long client = handle.acquire();
        try {
            return ClientAnswer.parseFrom(
                    core.call(id -> NativeCore.clientCall(client, id, data)).data());
        } finally {
            handle.release();
        }
    }

    @Override
    public void close() {
        handle.close();
    }
}
