package io.orcher;

/** Says that the task should stop. {@link TaskContext} says when. */
public class TaskCanceledException extends OrcherException {
    private static final long serialVersionUID = 1L;

    public TaskCanceledException(String message) {
        super(message);
    }
}
