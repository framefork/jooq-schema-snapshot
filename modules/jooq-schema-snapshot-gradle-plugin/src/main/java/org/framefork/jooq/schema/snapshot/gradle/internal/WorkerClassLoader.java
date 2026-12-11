package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.lang.reflect.Constructor;
import java.net.URLClassLoader;
import java.sql.Driver;
import java.util.function.Consumer;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.workers.WorkParameters;

/**
 * Runs a work action in a second class loader, with the class path and the parent of the isolated one that Gradle made for the worker, so the work sees
 * the same classes. What the work loads, 20 MB and more, is free when it ends.
 *
 * <p>Gradle's own class loader is not: Gradle keeps the classes of work actions and of their parameters in caches until the end of the next build, and
 * a class keeps its class loader with all its classes. So Gradle's class loader loads only those classes here.
 */
final class WorkerClassLoader extends URLClassLoader
{

    static {
        registerAsParallelCapable();
    }

    private static final Logger log = Logging.getLogger(WorkerClassLoader.class);

    /** The one class that has to be the same on both sides of the call into this class loader. */
    private final Class<?> parametersType;

    private volatile boolean hasDriver;

    private WorkerClassLoader(URLClassLoader gradles, Class<? extends WorkParameters> parametersType)
    {
        // Without a name: Java prints it in every line of a stack trace.
        super(gradles.getURLs(), gradles.getParent());
        this.parametersType = parametersType;
    }

    /**
     * Runs the task in a class loader of its own, and releases that class loader.
     *
     * @param task a class with a constructor without parameters, which the new class loader loads again
     */
    static <P extends WorkParameters> void run(Class<? extends Consumer<P>> task, Class<P> parametersType, P parameters)
    {
        // Gradle does not promise this type. Without the URLs, the work runs in Gradle's class loader.
        if (!(WorkerClassLoader.class.getClassLoader() instanceof URLClassLoader gradles)) {
            newInstance(task).accept(parameters);
            return;
        }
        WorkerClassLoader loader = new WorkerClassLoader(gradles, parametersType);
        try {
            loader.load(task).accept(parameters);
        } finally {
            loader.release();
        }
    }

    @SuppressWarnings("unchecked") // the same class, from another class loader
    private <T> T load(Class<T> type)
    {
        try {
            return (T) newInstance(Class.forName(type.getName(), true, this));
        } catch (ClassNotFoundException e) {
            throw new GradleException("Cannot load " + type.getName(), e);
        }
    }

    private static <T> T newInstance(Class<T> type)
    {
        try {
            Constructor<T> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new GradleException("Cannot create " + type.getName(), e);
        }
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException
    {
        return parametersType.getName().equals(name) ? parametersType : super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException
    {
        Class<?> found = super.findClass(name);
        if (Driver.class.isAssignableFrom(found)) {
            hasDriver = true;
        }
        return found;
    }

    /** Never throws: the work is done or has failed already, and what stays behind only costs memory. */
    private void release()
    {
        if (hasDriver) {
            // Only work that connected to a database leaves these behind. Looking for drivers without need could load some.
            WorkerCleanup.STEPS.forEach(step -> quietly(step.getSimpleName(), () -> load(step).run()));
        }
        quietly("close", this::close);
    }

    private static void quietly(String step, Workers.Work work)
    {
        try {
            work.run();
        } catch (Throwable e) {
            // As text, because its class can be one of the class loader that is being closed.
            log.info("[jooq-schema-snapshot] the worker did not release everything ({}): {}", step, String.valueOf(e));
        }
    }

}
