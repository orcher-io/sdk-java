package io.orcher;

/** What an operation learns about its actor, and changes it through. */
public interface ActorContext extends SharedActorContext {
    /** The actor's state. */
    @Override
    ActorState state();

    /**
     * A stream of this actor, to write to as the operation goes, such as a model's tokens for a
     * conversation. Clients read it with {@link ActorRef#stream}.
     */
    StreamWriter stream(String name);
}
