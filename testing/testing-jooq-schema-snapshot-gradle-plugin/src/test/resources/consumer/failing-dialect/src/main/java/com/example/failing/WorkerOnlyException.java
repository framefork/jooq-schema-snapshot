package com.example.failing;

/** An exception as JDBC drivers have them: a class in the signature of its method is not loaded when the exception is thrown, only when somebody lists the methods. */
public class WorkerOnlyException extends RuntimeException {

    public WorkerOnlyException(String message, Throwable cause) { super(message, cause); }

    public void init(LoadedOnDemand argument) {}

    public static class LoadedOnDemand {}

    /** With a cause and a suppressed exception of the same class. */
    public static WorkerOnlyException create(String message) {
        WorkerOnlyException failure = new WorkerOnlyException(message, new WorkerOnlyException("the cause of it", null));
        failure.addSuppressed(new WorkerOnlyException("what was suppressed", null));
        return failure;
    }
}
