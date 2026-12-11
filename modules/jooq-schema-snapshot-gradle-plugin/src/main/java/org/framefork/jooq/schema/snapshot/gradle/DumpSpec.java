package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/** {@code jooqSchemaSnapshot { dump { } }}: what to dump and how, the dumper's {@code DumpOptions}. Both the export and the verify task dump with them. */
public abstract class DumpSpec
{

    /** Regular expressions matched against the whole {@code schema.object}. Empty, the default, means every object of the schemas. */
    public abstract ListProperty<String> getIncludes();

    /** Regular expressions matched against the whole {@code schema.object}, applied after the includes, such as {@code app\.flyway_schema_history}. */
    public abstract ListProperty<String> getExcludes();

    /**
     * How much of the functions and procedures the snapshot holds: {@code none}, {@code signatures} (the default) or {@code full}. With {@code none},
     * the generated code has none of them either.
     */
    public abstract Property<String> getRoutines();

    /**
     * How much of the views and materialized views the snapshot holds: {@code none}, {@code signatures} (the default) or {@code full}. With
     * {@code signatures}, a placeholder stands for a view's SQL, and the generated class holds no SQL. The default is {@code full} when
     * {@link #getViewColumnHeader()} is {@code never}.
     */
    public abstract Property<String> getViews();

    /**
     * Which views get a view column header: {@code always} (the default), {@code when-needed} (only views the reader cannot type from the select
     * alone) or {@code never}. With the view mode {@code signatures} every view gets one, and {@code never} fails.
     */
    public abstract Property<String> getViewColumnHeader();

    /**
     * Dialect-specific switches, keyed {@code <dialect>.<name>}, such as {@code mysql.stripTableOptions}. An unknown key fails the task. The drift check
     * also hands them to jOOQ's live {@code Database}, as properties with the same keys.
     */
    public abstract MapProperty<String, String> getDialectOptions();

}
