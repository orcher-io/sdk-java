package io.orcher;

import io.orcher.internal.Times;
import java.time.Instant;
import java.util.Optional;

/** A namespace, as the engine reports it. */
public final class Namespace {
    private final io.orcher.internal.proto.client.Namespace namespace;

    Namespace(io.orcher.internal.proto.client.Namespace namespace) {
        this.namespace = namespace;
    }

    public String name() {
        return namespace.getName();
    }

    /** {@code active}, {@code deprecated} or {@code deleted}. */
    public String status() {
        return namespace.getStatus();
    }

    /** What the namespace is for. */
    public String description() {
        return namespace.getDescription();
    }

    /** Who owns it. */
    public String ownerEmail() {
        return namespace.getOwnerEmail();
    }

    /**
     * How many days a finished workflow's history is kept, or 0 when the engine's own period
     * applies.
     */
    public int retentionDays() {
        return namespace.getRetentionDays();
    }

    /** When it was created, if the engine says. */
    public Optional<Instant> createdAt() {
        return namespace.hasCreatedAt()
                ? Optional.of(Times.of(namespace.getCreatedAt()))
                : Optional.empty();
    }

    /** When it last changed, if the engine says. */
    public Optional<Instant> updatedAt() {
        return namespace.hasUpdatedAt()
                ? Optional.of(Times.of(namespace.getUpdatedAt()))
                : Optional.empty();
    }

    @Override
    public String toString() {
        return "Namespace(\"" + name() + "\", " + status() + ")";
    }
}
