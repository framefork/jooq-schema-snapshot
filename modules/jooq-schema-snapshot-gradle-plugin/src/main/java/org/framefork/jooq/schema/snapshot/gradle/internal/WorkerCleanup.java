package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * What libraries leave in the Gradle daemon after a worker has used a database, and what keeps the worker's class loader in memory. The steps run in the
 * {@link WorkerClassLoader}, after the work. They touch nothing of another class loader, because other workers run at the same time.
 */
final class WorkerCleanup
{

    /** Each with a constructor without parameters. The drivers come first, because that step can load one more driver, with its thread. */
    static final List<Class<? extends Runnable>> STEPS = List.of(JdbcDrivers.class, MySqlThread.class, RyukThread.class);

    private static final ClassLoader LOADER = WorkerCleanup.class.getClassLoader();

    private WorkerCleanup()
    {
    }

    /** The thread with this name that the worker's class loader started. */
    private static Optional<Thread> thread(String name)
    {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> name.equals(thread.getName()) && LOADER.equals(thread.getContextClassLoader())).findFirst();
    }

    /** A JDBC driver registers itself with {@link DriverManager}, which keeps it forever. */
    static final class JdbcDrivers implements Runnable
    {

        @Override
        public void run()
        {
            // Listing the drivers can load one that is also registered from another class loader, which then registers itself.
            for (List<Driver> own = own(); !own.isEmpty(); own = own()) {
                own.forEach(JdbcDrivers::deregister);
            }
        }

        private static List<Driver> own()
        {
            return DriverManager.drivers().filter(driver -> LOADER.equals(driver.getClass().getClassLoader())).toList();
        }

        private static void deregister(Driver driver)
        {
            try {
                DriverManager.deregisterDriver(driver);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }

    }

    /** Connector/J starts a thread that closes forgotten connections, and never ends it. */
    static final class MySqlThread implements Runnable
    {

        @Override
        public void run()
        {
            if (thread("mysql-cj-abandoned-connection-cleanup").isEmpty()) {
                return;
            }
            try {
                Class.forName("com.mysql.cj.jdbc.AbandonedConnectionCleanupThread", true, LOADER).getMethod("uncheckedShutdown").invoke(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

    }

    /**
     * Testcontainers keeps a connection to Ryuk, the container that removes the others after a crash, in a thread without a way to end it. An interrupt
     * makes the thread fail and close the connection, and Ryuk then ends too. The worker's own container is stopped by now.
     */
    static final class RyukThread implements Runnable
    {

        private static final long JOIN_MILLIS = 1000;

        @Override
        public void run()
        {
            thread("testcontainers-ryuk").ifPresent(thread -> {
                // The failure is wanted, so it stays out of the build's output.
                thread.setUncaughtExceptionHandler((failed, e) -> {
                });
                thread.interrupt();
                try {
                    thread.join(JOIN_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

    }

}
