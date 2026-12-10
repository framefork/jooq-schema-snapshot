package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.Nested;

/**
 * {@code jooqSchemaSnapshot { database { } }}: exactly one source of the dump. {@link #testcontainers} is the default; {@link #jdbc} dumps an existing
 * database.
 *
 * <p>Configuring both fails. When both blocks are called, the second call fails, while the build script is evaluated. When the JDBC URL is set without
 * the {@code jdbc { }} block (through {@code database.jdbc.url}) next to a {@code testcontainers { }} block, the build fails when the task graph is
 * calculated, the first moment the source is needed.
 */
public abstract class DatabaseSpec
{

    private boolean testcontainersConfigured;
    private boolean jdbcConfigured;

    /** A throwaway database from an image, started for every run. The default source. */
    @Nested
    public abstract TestcontainersSpec getTestcontainers();

    public void testcontainers(Action<? super TestcontainersSpec> action)
    {
        if (jdbcConfigured) {
            throw bothSources();
        }
        testcontainersConfigured = true;
        action.execute(getTestcontainers());
    }

    /** An existing database, by JDBC URL. Needs neither Docker nor Testcontainers. */
    @Nested
    public abstract JdbcSpec getJdbc();

    public void jdbc(Action<? super JdbcSpec> action)
    {
        if (testcontainersConfigured) {
            throw bothSources();
        }
        jdbcConfigured = true;
        action.execute(getJdbc());
    }

    /** The configured source: {@code jdbc} once its block ran or its URL is set, {@code testcontainers} otherwise. */
    SourceKind sourceKind()
    {
        boolean jdbc = jdbcConfigured || getJdbc().getUrl().isPresent();
        if (jdbc && testcontainersConfigured) {
            throw bothSources();
        }
        return jdbc ? SourceKind.JDBC : SourceKind.TESTCONTAINERS;
    }

    private static GradleException bothSources()
    {
        return new GradleException("jooqSchemaSnapshot { database { } } configures both testcontainers { } and jdbc { }; keep the one the dump should come from.");
    }

    /** The kinds of database source. */
    enum SourceKind
    {
        TESTCONTAINERS,
        JDBC,
    }

}
