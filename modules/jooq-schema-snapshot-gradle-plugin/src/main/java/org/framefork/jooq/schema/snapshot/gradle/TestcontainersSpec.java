package org.framefork.jooq.schema.snapshot.gradle;

import java.time.Duration;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/** {@code jooqSchemaSnapshot { database { testcontainers { } } }}: the throwaway database the dump comes from. */
public abstract class TestcontainersSpec
{

    /**
     * The image, such as {@code mysql:8.4.10} or a prebuilt image with the schema in it. Defaults to the dialect's image ({@code mysql:8.4} for
     * MySQL). Pin a patch tag or a digest: the tag is part of the verify task's cache key, so a floating tag lets a cached result go stale.
     */
    public abstract Property<String> getImage();

    /** Whether the data directory is mounted on tmpfs. Defaults to {@code true}. */
    public abstract Property<Boolean> getTmpfs();

    /** The database the container creates. Defaults to Testcontainers' default for the dialect ({@code test}). A prebuilt image needs the one baked into it. */
    public abstract Property<String> getDatabaseName();

    /** The application user. Defaults to Testcontainers' default for the dialect ({@code test}). */
    public abstract Property<String> getUsername();

    /** The application user's password, also the privileged user's for MySQL. Defaults to Testcontainers' default for the dialect ({@code test}). */
    public abstract Property<String> getPassword();

    /** Environment variables of the container. */
    public abstract MapProperty<String, String> getEnv();

    /** The container's command, such as server flags. Empty, the default, keeps the image's command. */
    public abstract ListProperty<String> getCommand();

    /** Labels of the container, on top of {@code framefork.jooq-schema-snapshot=<task name>}. */
    public abstract MapProperty<String, String> getLabels();

    /** How long the container may take to start. Defaults to Testcontainers' default. */
    public abstract Property<Duration> getStartupTimeout();

}
