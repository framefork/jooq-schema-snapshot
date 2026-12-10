package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;

/** {@code jooqSchemaSnapshot { verify { } }}: how {@code verifyJooqSnapshot} runs and reports. */
public abstract class VerifySpec
{

    /** Whether {@code check} depends on {@code verifyJooqSnapshot}. Defaults to {@code true}. */
    public abstract Property<Boolean> getAddToCheck();

    /** Whether {@code check} leaves the verify task out when the build excludes {@code test} ({@code -x test}), the Docker-free build. Defaults to {@code true}. */
    public abstract Property<Boolean> getSkipWhenTestExcluded();

    /**
     * Whether the verify task also checks the reader against jOOQ on the live database, as a model and as generated Java. Defaults to {@code true}.
     * Off, only the stale-snapshot check runs, which is faster but no longer notices when the reader's rules drift from jOOQ's.
     */
    public abstract Property<Boolean> getReaderDriftCheck();

    /** Where the expected snapshot and, on a reader drift, both sides of it are written. Defaults to {@code build/jooq-schema-snapshot}. */
    public abstract DirectoryProperty getReportDirectory();

    /** The command the stale-snapshot message tells to run. Defaults to {@code ./gradlew <path of exportJooqSnapshot>}. */
    public abstract Property<String> getExportCommand();

}
