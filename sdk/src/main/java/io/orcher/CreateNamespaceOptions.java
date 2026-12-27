package io.orcher;

import io.orcher.internal.proto.client.CreateNamespace;

/** What {@link Client#createNamespace} may also set. */
public final class CreateNamespaceOptions {
    private static final CreateNamespaceOptions DEFAULTS =
            new CreateNamespaceOptions(CreateNamespace.getDefaultInstance());

    final CreateNamespace call;

    private CreateNamespaceOptions(CreateNamespace call) {
        this.call = call;
    }

    /** Sets nothing else. */
    public static CreateNamespaceOptions defaults() {
        return DEFAULTS;
    }

    /** What the namespace is for. */
    public CreateNamespaceOptions description(String description) {
        return new CreateNamespaceOptions(call.toBuilder().setDescription(description).build());
    }

    /** Who owns it. */
    public CreateNamespaceOptions ownerEmail(String email) {
        return new CreateNamespaceOptions(call.toBuilder().setOwnerEmail(email).build());
    }
}
