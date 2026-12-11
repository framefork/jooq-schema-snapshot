package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.gradle.workers.WorkParameters;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorkerClassLoaderTest
{

    private static final String SHARED = WorkerClassLoaderTest.class.getName();

    /** What the tasks see too: they run in class loaders of their own, so a static field of this class is another one there. */
    private final Shared shared = new Shared(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(), new CountDownLatch(1), new CountDownLatch(1));

    @BeforeEach
    void share()
    {
        System.getProperties().put(SHARED, List.of(shared.loaders, shared.threads, shared.started, shared.mayEnd));
    }

    @AfterEach
    void unshare()
    {
        System.getProperties().remove(SHARED);
        shared.mayEnd.countDown();
    }

    @Test
    void theWorkRunsInAClassLoaderOfItsOwnWithTheClassesOfGradles() throws Exception
    {
        run(LoadsAnotherClass.class);

        assertThat(shared.loaders).singleElement().satisfies(WorkerClassLoaderTest::assertCollected);
    }

    @Test
    void aWorkerReleasesItsDriverAndItsThreadAndNotThoseOfAnotherWorker() throws Exception
    {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> other = executor.submit(() -> {
                run(UsesADatabaseUntilTold.class);
                return null;
            });
            assertThat(shared.started.await(1, TimeUnit.MINUTES)).isTrue();

            // Several times, because the threads come in no order, and one could be the right one by chance.
            for (int i = 0; i < 5; i++) {
                run(UsesADatabase.class);
                assertThat(shared.threads.getFirst().isAlive()).as("the other worker's thread").isTrue();
                assertThat(shared.threads.getLast().isAlive()).as("this worker's thread").isFalse();
            }

            // The other one fails if its driver is not registered any more.
            shared.mayEnd.countDown();
            other.get(1, TimeUnit.MINUTES);
        }
        assertThat(shared.threads.getFirst().isAlive()).isFalse();
        shared.threads.clear();
        assertThat(shared.loaders).hasSize(6).allSatisfy(WorkerClassLoaderTest::assertCollected);
    }

    @Test
    void workThatFailsIsReleasedTooAndItsFailureLeaves() throws Exception
    {
        assertThatThrownBy(() -> run(UsesADatabaseAndFails.class)).hasMessage("the work failed");

        shared.threads.clear();
        assertThat(shared.loaders).singleElement().satisfies(WorkerClassLoaderTest::assertCollected);
    }

    @Test
    void aReleaseThatFailsNeitherFailsTheWorkNorHidesItsFailure()
    {
        // The thread has the name of Connector/J's, and the class that ends it does not exist here.
        assertThatCode(() -> run(CannotBeReleased.class)).doesNotThrowAnyException();
        assertThatThrownBy(() -> run(CannotBeReleasedAndFails.class)).hasMessage("the work failed");
        assertThat(shared.threads).hasSize(2).allMatch(Thread::isAlive);
    }

    /** Runs the task as a work action does: from the class loader that Gradle makes for a worker, which is a {@link URLClassLoader}. */
    private static void run(Class<? extends Consumer<WorkParameters.None>> task) throws Exception
    {
        URL[] classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator)).map(WorkerClassLoaderTest::url).toArray(URL[]::new);
        try (URLClassLoader gradles = new URLClassLoader(classpath, ClassLoader.getPlatformClassLoader())) {
            Method run = gradles.loadClass(WorkerClassLoader.class.getName()).getDeclaredMethod("run", Class.class, Class.class, gradles.loadClass(WorkParameters.class.getName()));
            run.setAccessible(true);
            run.invoke(null, gradles.loadClass(task.getName()), gradles.loadClass(WorkParameters.None.class.getName()), null);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    private static URL url(String path)
    {
        try {
            return new File(path).toURI().toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static void assertCollected(WeakReference<ClassLoader> loader)
    {
        for (int i = 0; i < 50 && loader.get() != null; i++) {
            System.gc();
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        assertThat(loader.get()).isNull();
    }

    /** What a task and the test share, in classes of the JDK. */
    record Shared(List<WeakReference<ClassLoader>> loaders, List<Thread> threads, CountDownLatch started, CountDownLatch mayEnd)
    {

        @SuppressWarnings("unchecked")
        static Shared get()
        {
            List<Object> parts = (List<Object>) System.getProperties().get(SHARED);
            return new Shared((List<WeakReference<ClassLoader>>) parts.get(0), (List<Thread>) parts.get(1), (CountDownLatch) parts.get(2), (CountDownLatch) parts.get(3));
        }

    }

    /** A task in its own class loader, which the test gets a weak reference to. */
    abstract static class Task implements Consumer<WorkParameters.None>
    {

        @Override
        public void accept(WorkParameters.None parameters)
        {
            ClassLoader loader = getClass().getClassLoader();
            Shared.get().loaders.add(new WeakReference<>(loader));
            Workers.withContextClassLoader(loader, () -> work(Shared.get()));
        }

        abstract void work(Shared shared) throws Exception;

        static void useADatabase(Shared shared, String threadName) throws Exception
        {
            DriverManager.registerDriver(new OwnDriver());
            Thread thread = new Thread(OwnThread::waitForAnInterrupt, threadName);
            thread.setDaemon(true);
            thread.start();
            shared.threads.add(thread);
        }

    }

    static final class LoadsAnotherClass extends Task
    {

        @Override
        void work(Shared shared)
        {
            ClassLoader own = getClass().getClassLoader();
            assertThat(own.getClass().getName()).isEqualTo(WorkerClassLoader.class.getName());
            assertThat(own.getParent()).isSameAs(ClassLoader.getPlatformClassLoader());
            assertThat(SnapshotGeneration.class.getClassLoader()).isSameAs(own);
            // The class of the parameters is the one of the work action, so the action's parameters fit.
            assertThat(WorkParameters.None.class.getClassLoader()).isNotSameAs(own);
        }

    }

    static final class UsesADatabase extends Task
    {

        @Override
        void work(Shared shared) throws Exception
        {
            useADatabase(shared, "testcontainers-ryuk");
        }

    }

    static final class UsesADatabaseUntilTold extends Task
    {

        @Override
        void work(Shared shared) throws Exception
        {
            useADatabase(shared, "testcontainers-ryuk");
            shared.started.countDown();
            assertThat(shared.mayEnd.await(1, TimeUnit.MINUTES)).isTrue();
            assertThat(DriverManager.drivers()).hasAtLeastOneElementOfType(OwnDriver.class);
        }

    }

    static final class UsesADatabaseAndFails extends Task
    {

        @Override
        void work(Shared shared) throws Exception
        {
            useADatabase(shared, "testcontainers-ryuk");
            throw new IllegalStateException("the work failed");
        }

    }

    static class CannotBeReleased extends Task
    {

        @Override
        void work(Shared shared) throws Exception
        {
            useADatabase(shared, "mysql-cj-abandoned-connection-cleanup");
        }

    }

    static final class CannotBeReleasedAndFails extends CannotBeReleased
    {

        @Override
        void work(Shared shared) throws Exception
        {
            super.work(shared);
            throw new IllegalStateException("the work failed");
        }

    }

    /** Ends as Testcontainers' thread does: with an exception when it is interrupted. */
    static final class OwnThread
    {

        private OwnThread()
        {
        }

        static void waitForAnInterrupt()
        {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

    }

    static final class OwnDriver implements Driver
    {

        @Override
        public @Nullable Connection connect(String url, Properties info)
        {
            return null;
        }

        @Override
        public boolean acceptsURL(String url)
        {
            return false;
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info)
        {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion()
        {
            return 1;
        }

        @Override
        public int getMinorVersion()
        {
            return 0;
        }

        @Override
        public boolean jdbcCompliant()
        {
            return false;
        }

        @Override
        public Logger getParentLogger()
        {
            return Logger.getGlobal();
        }

    }

}
