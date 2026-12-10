package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.security.CodeSource;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/** What the worker's class loader holds, checked and logged before any work: the jOOQ version, and whether Testcontainers is there. */
final class JooqRuntime
{

    private static final Logger log = Logging.getLogger(JooqRuntime.class);

    private JooqRuntime()
    {
    }

    /**
     * Fails when the worker runs another jOOQ version than the one the generated code compiles against. The worker classpath pins jOOQ to that
     * version, so this guards against a {@code jooqGroup} that names another edition than the one on the classpath.
     */
    static void requireVersion(String expectedVersion, String expectedGroup)
    {
        String actual;
        CodeSource source;
        try {
            // Read reflectively: Constants.VERSION is a compile-time constant, which javac would inline with the plugin's own compile version.
            Class<?> constants = Class.forName("org.jooq.Constants", true, Thread.currentThread().getContextClassLoader());
            actual = String.valueOf(constants.getField("VERSION").get(null));
            source = constants.getProtectionDomain().getCodeSource();
        } catch (ReflectiveOperationException e) {
            throw new GradleException("The jOOQ schema snapshot worker has no jOOQ on its classpath", e);
        }
        log.info("[jooq-schema-snapshot] jOOQ {} from {}", actual, source != null ? source.getLocation() : "an unknown location");
        if (!actual.equals(expectedVersion)) {
            throw new GradleException("The jOOQ schema snapshot worker runs jOOQ " + actual + ", but the generated code compiles against " + expectedGroup + ":jooq:"
                + expectedVersion + ". Check jooqSchemaSnapshot { jooqGroup } and { jooqVersion }, and what jooqSchemaSnapshotTooling adds.");
        }
    }

    /**
     * Logs whether the worker's class loader can load Testcontainers. The plugin adds it only for the Testcontainers source, but Gradle puts the
     * build script's own classpath behind the worker classpath, so a build whose scripts have Testcontainers makes it visible here too.
     */
    static void logTestcontainersPresence()
    {
        boolean present;
        try {
            Class.forName("org.testcontainers.containers.GenericContainer", false, Thread.currentThread().getContextClassLoader());
            present = true;
        } catch (ClassNotFoundException e) {
            present = false;
        }
        log.info("[jooq-schema-snapshot] Testcontainers visible to the worker: {}", present ? "yes" : "no");
    }

}
