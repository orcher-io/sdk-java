package io.orcher;

import io.orcher.internal.proto.client.UpdateNamespace;

/** What {@link Client#updateNamespace} changes. What is left out stays as it is. */
public final class UpdateNamespaceOptions {
    private static final UpdateNamespaceOptions DEFAULTS =
            new UpdateNamespaceOptions(UpdateNamespace.getDefaultInstance());

    final UpdateNamespace call;

    private UpdateNamespaceOptions(UpdateNamespace call) {
        this.call = call;
    }

    /** Changes nothing. */
    public static UpdateNamespaceOptions defaults() {
        return DEFAULTS;
    }

    /** What the namespace is for. */
    public UpdateNamespaceOptions description(String description) {
        return new UpdateNamespaceOptions(call.toBuilder().setDescription(description).build());
    }

    /** Who owns it. */
    public UpdateNamespaceOptions ownerEmail(String email) {
        return new UpdateNamespaceOptions(call.toBuilder().setOwnerEmail(email).build());
    }

    /** How many days a finished workflow's history is kept. */
    public UpdateNamespaceOptions retentionDays(int days) {
        Checks.atLeast("retentionDays", days, 1);
        return new UpdateNamespaceOptions(call.toBuilder().setRetentionPeriodDays(days).build());
    }
}
