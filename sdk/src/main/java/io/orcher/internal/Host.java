package io.orcher.internal;

import com.google.protobuf.InvalidProtocolBufferException;
import io.orcher.internal.proto.host.ActorOperation;
import io.orcher.internal.proto.host.ActorResult;
import io.orcher.internal.proto.host.DeleteState;
import io.orcher.internal.proto.host.GetState;
import io.orcher.internal.proto.host.HeartbeatAnswer;
import io.orcher.internal.proto.host.HostOptions;
import io.orcher.internal.proto.host.ListStateKeys;
import io.orcher.internal.proto.host.SetState;
import io.orcher.internal.proto.host.StateDeleted;
import io.orcher.internal.proto.host.StateEntry;
import io.orcher.internal.proto.host.StateKeys;
import io.orcher.internal.proto.host.StreamAppend;
import io.orcher.internal.proto.host.StreamAppended;
import io.orcher.internal.proto.host.TaskAssignment;
import io.orcher.internal.proto.host.TaskHeartbeat;
import io.orcher.internal.proto.host.TaskOutcome;
import io.orcher.internal.proto.host.WireMetrics;
import io.orcher.internal.proto.kernel.RunActivation;
import io.orcher.internal.proto.kernel.RunActivationResult;

/** A worker in the core library, which takes work from the engine and hands results back. */
public final class Host implements TaskRunner.Reports, ActorsRunner.Actors {
    private final Core core = Core.get();
    private final Handle handle;

    /** Starts one. */
    public Host(HostOptions options) throws CoreException, InterruptedException {
        byte[] data = options.toByteArray();
        long address = core.call(id -> NativeCore.hostStart(core.runtime(), id, data)).handle();
        handle = new Handle(address, NativeCore::hostFree);
    }

    @FunctionalInterface
    private interface Request {
        int start(long host, long id);
    }

    private Core.Answer call(Request request) throws CoreException, InterruptedException {
        long host = handle.acquire();
        try {
            return core.call(id -> request.start(host, id));
        } finally {
            handle.release();
        }
    }

    /** The next activation, or null once the host has stopped. */
    public RunActivation nextActivation()
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        Core.Answer answer = call(NativeCore::hostNextActivation);
        return answer.ended() ? null : RunActivation.parseFrom(answer.data());
    }

    /** The next task, or null once the host has stopped. */
    public TaskAssignment nextTask()
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        Core.Answer answer = call(NativeCore::hostNextTask);
        return answer.ended() ? null : TaskAssignment.parseFrom(answer.data());
    }

    public void completeActivation(RunActivationResult result)
            throws CoreException, InterruptedException {
        byte[] data = result.toByteArray();
        call((host, id) -> NativeCore.hostCompleteActivation(host, id, data));
    }

    public void completeTask(TaskOutcome outcome) throws CoreException, InterruptedException {
        byte[] data = outcome.toByteArray();
        call((host, id) -> NativeCore.hostCompleteTask(host, id, data));
    }

    /** The next operation on an actor, or null once the host has stopped. */
    public ActorOperation nextActorOperation()
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        Core.Answer answer = call(NativeCore::hostNextActorOperation);
        return answer.ended() ? null : ActorOperation.parseFrom(answer.data());
    }

    public void completeActorOperation(ActorResult call)
            throws CoreException, InterruptedException {
        byte[] data = call.toByteArray();
        call((host, id) -> NativeCore.hostCompleteActorOperation(host, id, data));
    }

    @Override
    public StreamAppended appendStream(StreamAppend call)
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        byte[] data = call.toByteArray();
        return StreamAppended.parseFrom(
                call((host, id) -> NativeCore.hostAppendStream(host, id, data)).data());
    }

    @Override
    public StateEntry getState(GetState call)
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        byte[] data = call.toByteArray();
        return StateEntry.parseFrom(
                call((host, id) -> NativeCore.hostGetState(host, id, data)).data());
    }

    @Override
    public void setState(SetState call) throws CoreException, InterruptedException {
        byte[] data = call.toByteArray();
        call((host, id) -> NativeCore.hostSetState(host, id, data));
    }

    @Override
    public StateDeleted deleteState(DeleteState call)
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        byte[] data = call.toByteArray();
        return StateDeleted.parseFrom(
                call((host, id) -> NativeCore.hostDeleteState(host, id, data)).data());
    }

    @Override
    public StateKeys listStateKeys(ListStateKeys call)
            throws CoreException, InterruptedException, InvalidProtocolBufferException {
        byte[] data = call.toByteArray();
        return StateKeys.parseFrom(
                call((host, id) -> NativeCore.hostListStateKeys(host, id, data)).data());
    }

    @Override
    public boolean awaitTaskCancelled(byte[] token) throws CoreException, InterruptedException {
        byte[] answer = call((host, id) -> NativeCore.hostTaskCancelled(host, id, token)).data();
        return answer.length > 0 && answer[0] == 1;
    }

    @Override
    public boolean heartbeat(TaskHeartbeat heartbeat)
            throws CoreException, InvalidProtocolBufferException {
        byte[] data = heartbeat.toByteArray();
        long host = handle.acquire();
        try {
            return HeartbeatAnswer.parseFrom(
                            Core.direct(answer -> NativeCore.hostHeartbeat(host, data, answer)))
                    .getCancelRequested();
        } finally {
            handle.release();
        }
    }

    /** Hands over an activation's progress. */
    public void checkpoint(RunActivationResult progress) throws CoreException {
        byte[] data = progress.toByteArray();
        long host = handle.acquire();
        try {
            Core.direct(answer -> NativeCore.hostCheckpointActivation(host, data, answer));
        } finally {
            handle.release();
        }
    }

    /** What its calls to the engine have done so far. */
    public WireMetrics wireMetrics() throws CoreException, InvalidProtocolBufferException {
        long host = handle.acquire();
        try {
            return WireMetrics.parseFrom(
                    Core.direct(answer -> NativeCore.hostWireMetrics(host, answer)));
        } finally {
            handle.release();
        }
    }

    /** Takes no more work, and waits for what is running, for as long as its options say. */
    public void shutdown() throws CoreException, InterruptedException {
        call(NativeCore::hostShutdown);
    }

    /** Frees it once no call uses it. It must have been shut down. */
    public void free() {
        handle.close();
    }
}
