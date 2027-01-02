package io.orcher;

/**
 * How {@link WorkflowHandle#update} asks.
 *
 * <pre>{@code
 * handle.update(Cart::add, "tea", UpdateOptions.defaults().updateId("tea-1"))
 * }</pre>
 */
public final class UpdateOptions {
    private static final UpdateOptions DEFAULTS = new UpdateOptions("");

    final String updateId;

    private UpdateOptions(String updateId) {
        this.updateId = updateId;
    }

    /** Each call is an update of its own. */
    public static UpdateOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Names the update. The default is a new id for each call.
     *
     * <p>A call under the id of an update that is still waiting for its answer joins that update:
     * the handler runs once, and both calls get its answer. The id does not make an update run only
     * once for good. Once the update is answered, or its caller has gone, asking again under the
     * same id can run the handler again. On engines before 0.8.0, only calls that reach the same
     * engine join.
     */
    public UpdateOptions updateId(String id) {
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("the update id is empty");
        }
        return new UpdateOptions(id);
    }
}
