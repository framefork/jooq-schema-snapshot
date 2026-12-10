package org.framefork.jooq.schema.snapshot.gradle.internal;

import org.gradle.api.GradleException;

/** Helpers of the work actions. */
final class Workers
{

    private Workers()
    {
    }

    /**
     * Runs the work with {@code classLoader} as the thread's context class loader, which jOOQ, Flyway, Testcontainers and {@code ServiceLoader} look
     * classes up through. A checked exception becomes a {@link GradleException} with the same message.
     */
    static void withContextClassLoader(ClassLoader classLoader, Work work)
    {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            work.run();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new GradleException(String.valueOf(e.getMessage()), e);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    static long millisSince(long startedNanos)
    {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    /** Work that may throw. */
    @FunctionalInterface
    interface Work
    {

        void run() throws Exception;

    }

}
