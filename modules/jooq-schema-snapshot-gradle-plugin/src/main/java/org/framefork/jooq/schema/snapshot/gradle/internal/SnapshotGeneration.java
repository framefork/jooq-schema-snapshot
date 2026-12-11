package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.jooq.codegen.GenerationTool;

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
            parameters.getBasedir().get().getAsFile().toPath(), DumpMode.fromId(parameters.getRoutines().get()), Map.of());

        // Read once up front: a reader error then names the snapshot's file and line without jOOQ's wrapping, and the warnings reach Gradle's log
        // even though the generator logs only warnings of its own.
        long started = System.nanoTime();
        SnapshotReadResult read;
        try {
            read = dialect.reader().read(List.of(snapshot));
        } catch (SnapshotException e) {
            throw new GradleException("Cannot read the jOOQ schema snapshot: " + e.getMessage(), e);
        }
        for (String warning : read.warnings()) {
            log.info("[jooq-schema-snapshot] {}", warning);
        }

        Path output = parameters.getOutputDirectory().get().getAsFile().toPath();
        GenerationTool.generate(configurations.snapshotJava(snapshot, parameters.getSchemas().get(), parameters.getPackageName().get(), output));
        log.info("[jooq-schema-snapshot] generated the jOOQ classes from {} in {} ms", snapshot.getFileName(), Workers.millisSince(started));
    }

}
