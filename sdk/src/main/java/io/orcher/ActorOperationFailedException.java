package io.orcher;

/** What a client gets when an actor's operation failed. */
public class ActorOperationFailedException extends ClientException {
    private static final long serialVersionUID = 1L;

    private final String actorName;
    private final String key;
    private final String operation;
    private final String reason;
    private final String errorType;

    public ActorOperationFailedException(
            String actorName, String key, String operation, String reason, String errorType) {
        super(
                ErrorCode.ACTOR_OPERATION_FAILED,
                "operation \""
                        + operation
                        + "\" of actor \""
                        + actorName
                        + "\", key \""
                        + key
                        + "\", failed: "
                        + reason,
                false);
        this.actorName = actorName;
        this.key = key;
        this.operation = operation;
        this.reason = reason;
        this.errorType = errorType;
    }

    public String actorName() {
        return actorName;
    }

    /** Which of the actors of that name it was. */
    public String key() {
        return key;
    }

    public String operation() {
        return operation;
    }

    /** The message of what the operation threw. */
    public String reason() {
        return reason;
    }

    /** The type of the {@link ApplicationException} it threw, or empty if it threw another. */
    public String errorType() {
        return errorType;
    }
}
