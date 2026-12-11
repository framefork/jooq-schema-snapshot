package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jspecify.annotations.Nullable;

/** {@code generateJooqFromSnapshot} in the worker: jOOQ's {@code JavaGenerator} on the dialect's snapshot {@code Database}. */
final class SnapshotGeneration
{

    private static final Logger log = Logging.getLogger(SnapshotGeneration.class);

    private final GenerateParameters parameters;

    SnapshotGeneration(GenerateParameters parameters)
    {
        this.parameters = parameters;
    }

    void run() throws Exception
    {
        JooqRuntime.requireVersion(parameters.getJooqVersion().get(), parameters.getJooqGroup().get());
        SnapshotDialect dialect = SnapshotDialects.find(parameters.getDialect().get());
        Path snapshot = parameters.getSnapshotFile().get().getAsFile().toPath();
        File codegenConfiguration = parameters.getCodegenConfiguration().getAsFile().getOrNull();
        CodegenConfigurations configurations = new CodegenConfigurations(dialect, codegenConfiguration != null ? codegenConfiguration.toPath() : null,
            parameters.getBasedir().get().getAsFile().toPath(), DumpMode.fromId(parameters.getRoutines().get()), Map.of(), parameters.getGenerateViews().get());

        // Read once up front: a reader error then names the snapshot's file and line without jOOQ's wrapping, and the warnings reach Gradle's log
        // even though the generator logs only warnings of its own.
        long started = System.nanoTime();
        PartialSnapshotReadResult read;
        try {
            // A view without column types fails the generation below, and only when jOOQ generates it.
            read = dialect.reader().readPartially(List.of(snapshot), configurations.defaultSchema(parameters.getSchemas().get()));
        } catch (SnapshotException e) {
            throw new GradleException("Cannot read the jOOQ schema snapshot: " + e.getMessage(), e);
        }
        if (!read.foreign()) {
            // jOOQ logs the warnings of the others itself, at a level that its default logging here shows.
            read.result().warnings().forEach(warning -> log.info("[jooq-schema-snapshot] {}", warning));
        }

        Path output = parameters.getOutputDirectory().get().getAsFile().toPath();
        Configuration configuration = configurations.snapshotJava(snapshot, parameters.getSchemas().get(), null, parameters.getPackageName().get(), output);
        try {
            GenerationTool.generate(configuration);
        } catch (Exception e) {
            throw readable(e);
        }
        log.info("[jooq-schema-snapshot] generated the jOOQ classes from {} in {} ms", snapshot.getFileName(), Workers.millisSince(started));
    }

    /** The exception that jOOQ wraps in its own, or the given one when that does not come from the snapshot. */
    private static Exception readable(Exception failure)
    {
        SnapshotException cause = snapshotFailure(failure);
        return cause != null ? new GradleException(String.valueOf(cause.getMessage()), failure) : failure;
    }

    /** The failure of the snapshot that jOOQ wraps in its own exceptions, or {@code null} when the failure is another one. */
    static @Nullable SnapshotException snapshotFailure(Exception failure)
    {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SnapshotException snapshotFailure) {
                return snapshotFailure;
            }
        }
        return null;
    }

}
