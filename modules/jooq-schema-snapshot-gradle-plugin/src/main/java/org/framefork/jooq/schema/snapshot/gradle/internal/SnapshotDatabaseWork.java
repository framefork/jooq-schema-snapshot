package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.check.DriftMessages;
import org.framefork.jooq.schema.snapshot.check.ModelDiff;
import org.framefork.jooq.schema.snapshot.check.SnapshotDiff;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.framefork.jooq.schema.snapshot.migration.MigrationRunner;
import org.framefork.jooq.schema.snapshot.migration.MigrationTarget;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.jooq.codegen.GenerationTool;
import org.jooq.util.jaxb.tools.MiniJAXB;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jspecify.annotations.Nullable;

/**
 * {@code exportJooqSnapshot} and {@code verifyJooqSnapshot} in the worker. Both open the source, run the configured migrations and dump; the verify
 * task then also runs jOOQ on the live database while it is open, closes it, and compares without it.
 */
final class SnapshotDatabaseWork
{

    private static final Logger log = Logging.getLogger(SnapshotDatabaseWork.class);

    private static final String TESTCONTAINERS_SOURCE = "org.framefork.jooq.schema.snapshot.gradle.internal.TestcontainersSource";

    private final DatabaseParameters parameters;
    private final SnapshotDialect dialect;
    private final Path rootDirectory;
    private final DumpMode routines;
    private final DumpMode views;
    private final ViewColumnHeader.Mode viewColumnHeader;

    SnapshotDatabaseWork(DatabaseParameters parameters)
    {
        this.parameters = parameters;
        this.dialect = SnapshotDialects.find(parameters.getDialect().get());
        this.rootDirectory = parameters.getRootDirectory().get().getAsFile().toPath();
        this.routines = DumpMode.fromId(parameters.getRoutines().get());
        this.views = DumpMode.fromId(parameters.getViews().get());
        this.viewColumnHeader = ViewColumnHeader.Mode.fromId(parameters.getViewColumnHeader().get());
        // Fails on modes that contradict each other, before a database starts.
        DumpOptions.builder().views(views).viewColumnHeader(viewColumnHeader).build();
    }

    void export() throws Exception
    {
        JooqRuntime.logTestcontainersPresence();
        Path target = parameters.getSnapshotFile().get().getAsFile().toPath().toAbsolutePath();
        Dump dump;
        try (DatabaseSource source = open()) {
            migrate(source);
            dump = dump(source, target.getFileName().toString(), false, false);
        }
        write(target, dump.content());
        log.lifecycle("[jooq-schema-snapshot] wrote {} with {} objects", relative(target), dump.objects().size());
    }

    void verify() throws Exception
    {
        JooqRuntime.logTestcontainersPresence();
        boolean readerDriftCheck = parameters.getReaderDriftCheck().get();
        if (readerDriftCheck) {
            JooqRuntime.requireVersion(parameters.getJooqVersion().get(), parameters.getJooqGroup().get());
        }
        Path committed = parameters.getSnapshotFile().get().getAsFile().toPath().toAbsolutePath();
        requireOwnFormat(committed);
        Path report = parameters.getReportDirectory().get().getAsFile().toPath().toAbsolutePath();
        deleteRecursively(report);
        Files.createDirectories(report);
        Path expected = report.resolve(committed.getFileName());
        Path readerCheck = report.resolve("reader-check");
        Path temporary = Files.createTempDirectory("jooq-schema-snapshot");
        File codegenConfiguration = parameters.getCodegenConfiguration().getAsFile().getOrNull();
        CodegenConfigurations configurations = new CodegenConfigurations(dialect, codegenConfiguration != null ? codegenConfiguration.toPath() : null,
            parameters.getProjectDirectory().get().getAsFile().toPath(), routines, parameters.getDialectOptions().get(), parameters.getGenerateViews().get());
        boolean generatesViews = configurations.generatesViews();

        Dump dump;
        InformationSchema liveModel = null;
        List<String> javaSchemas = List.of();
        boolean withoutViewSources = false;
        SortedSet<String> untypedViews = new TreeSet<>();
        try {
            try (DatabaseSource source = open()) {
                migrate(source);
                dump = dump(source, committed.getFileName().toString(), readerDriftCheck, readerDriftCheck && !generatesViews);
                Files.writeString(expected, dump.content(), StandardCharsets.UTF_8);
                if (readerDriftCheck) {
                    long started = System.nanoTime();
                    PartialSnapshotReadResult read = read(expected);
                    // A dumper that writes full views whatever the mode has them compared in full.
                    withoutViewSources = views == DumpMode.SIGNATURES && read != null && ViewSources.missing(read.result().informationSchema());
                    if (read != null) {
                        read.untypedViews().forEach(view -> untypedViews.add(view.qualifiedName()));
                    }
                    if (withoutViewSources) {
                        configurations = configurations.withoutViewSources();
                    }
                    javaSchemas = parameters.getGeneratorSchemas().get().isEmpty() ? dump.schemas() : parameters.getGeneratorSchemas().get();
                    liveModel = liveModel(source, configurations, dump, untypedViews, temporary);
                    if (withoutViewSources) {
                        ViewSources.remove(liveModel);
                    }
                    try (Connection connection = source.privilegedConnection()) {
                        GenerationTool tool = new GenerationTool();
                        tool.setConnection(connection);
                        tool.run(configurations.liveJava(javaSchemas, CodegenConfigurations.either(dump.notDumped(), dump.notGenerated()), parameters.getPackageName().get(), readerCheck.resolve("java/live")));
                    }
                    log.lifecycle("[jooq-schema-snapshot] exported jOOQ's live model and generated its Java in {} ms", Workers.millisSince(started));
                }
            }

            List<String> problems = new ArrayList<>();
            String committedContent = Files.exists(committed) ? SnapshotFile.read(committed) : "";
            Optional<SnapshotDiff> stale = SnapshotDiff.compare(dialect.reader(), committed.getFileName().toString(), committedContent, dump.content());
            stale.ifPresent(diff -> problems.add(DriftMessages.staleSnapshot(diff, migrationsConfigured(), parameters.getExportCommand().get(), relative(committed), relative(expected))));
            if (liveModel != null) {
                String readerProblem = compareReader(expected, dump, liveModel, configurations, javaSchemas, readerCheck, temporary, withoutViewSources, untypedViews);
                if (readerProblem == null) {
                    // Both sides matter only when they differ, and the cached output should hold only the expected snapshot.
                    deleteRecursively(readerCheck);
                } else {
                    problems.add(readerProblem);
                }
            }
            if (!problems.isEmpty()) {
                throw new GradleException(String.join("\n\n", problems));
            }
        } finally {
            deleteRecursively(temporary);
        }
        log.lifecycle(readerDriftCheck
            ? "[jooq-schema-snapshot] the committed snapshot matches {}, and the reader reads it as jOOQ reads the database"
            : "[jooq-schema-snapshot] the committed snapshot matches {}", migrationsConfigured() ? "the schema the migrations produce" : "the database schema");
    }

    /** Fails on a committed file that no dump can equal, before a database starts. */
    private void requireOwnFormat(Path committed) throws IOException
    {
        if (!Files.exists(committed)) {
            return;
        }
        String content;
        try {
            content = SnapshotFile.read(committed);
        } catch (SnapshotException e) {
            throw new GradleException("Cannot read the jOOQ schema snapshot: " + e.getMessage(), e);
        }
        String format = dialect.reader().foreignFormat(committed.getFileName().toString(), content);
        if (format != null) {
            throw new GradleException(DriftMessages.foreignFormat(format, parameters.getExportCommand().get(), relative(committed)));
        }
    }

    private DatabaseSource open() throws Exception
    {
        DatabaseSource source;
        if ("JDBC".equals(parameters.getSourceKind().get())) {
            String url = parameters.getJdbcUrl().getOrNull();
            if (url == null) {
                throw new GradleException("jooqSchemaSnapshot { database { jdbc { url } } } is required for the JDBC source");
            }
            if (migrationsConfigured() && !parameters.getAllowMigrations().get()) {
                throw new GradleException("The migrations configured in jooqSchemaSnapshot { migrations { } } would run against the existing database " + url
                    + ". Set jooqSchemaSnapshot { database { jdbc { allowMigrations = true } } } if that is intended, or remove the migrations.");
            }
            String username = parameters.getJdbcUsername().getOrElse("");
            String password = parameters.getJdbcPassword().getOrElse("");
            source = new JdbcSource(dialect.jdbcDriverClass(), url, username, password,
                parameters.getJdbcPrivilegedUsername().getOrElse(username), parameters.getJdbcPrivilegedPassword().getOrElse(password));
        } else {
            // By name, so the class that references Testcontainers is loaded only with this source.
            source = Class.forName(TESTCONTAINERS_SOURCE, true, getClass().getClassLoader())
                .asSubclass(DatabaseSource.class)
                .getDeclaredConstructor(DatabaseParameters.class)
                .newInstance(parameters);
        }
        try {
            source.open();
        } catch (Exception e) {
            source.close();
            throw e;
        }
        return source;
    }

    private boolean migrationsConfigured()
    {
        return parameters.getFlywayEnabled().get() || !parameters.getSqlScripts().isEmpty() || parameters.getCustomRunnerClass().isPresent();
    }

    /** Runs the configured migrations as the application user: Flyway, then the SQL scripts, then the custom runner. */
    private void migrate(DatabaseSource source) throws Exception
    {
        if (!migrationsConfigured()) {
            log.info("[jooq-schema-snapshot] no migrations configured, dumping {} as it is", source.describe());
            return;
        }
        long started = System.nanoTime();
        MigrationTarget target = new MigrationTarget(source.jdbcUrl(), source.username(), source.password(), parameters.getSchemas().get(),
            parameters.getProjectDirectory().get().getAsFile().toPath());
        if (parameters.getFlywayEnabled().get()) {
            Map<String, String> properties = new LinkedHashMap<>();
            properties.put("flyway.locations", parameters.getFlywayLocations().getFiles().stream()
                .map(location -> "filesystem:" + location.getAbsolutePath())
                .collect(Collectors.joining(",")));
            // Flyway by itself only logs a location that does not exist, and the snapshot would silently miss what its migrations create.
            properties.put("flyway.failOnMissingLocations", "true");
            properties.putAll(parameters.getFlywayProperties().get());
            runner(FlywayMigrationRunner.class.getName()).migrate(target, properties);
        }
        if (!parameters.getSqlScripts().isEmpty()) {
            Map<String, String> properties = new LinkedHashMap<>();
            properties.put(SqlScriptsMigrationRunner.DRIVER_CLASS, dialect.jdbcDriverClass());
            properties.put(SqlScriptsMigrationRunner.SCRIPTS, parameters.getSqlScripts().getFiles().stream().map(File::getAbsolutePath).collect(Collectors.joining("\n")));
            parameters.getSqlScriptsConnectionProperties().get().forEach((key, value) -> properties.put(SqlScriptsMigrationRunner.CONNECTION_PREFIX + key, value));
            runner(SqlScriptsMigrationRunner.class.getName()).migrate(target, properties);
        }
        String custom = parameters.getCustomRunnerClass().getOrNull();
        if (custom != null) {
            runner(custom).migrate(target, parameters.getCustomRunnerProperties().get());
        }
        log.lifecycle("[jooq-schema-snapshot] migrated {} in {} ms", source.describe(), Workers.millisSince(started));
    }

    /** A runner by class name, from the worker's class loader, so Flyway's runner is loaded only when Flyway is on the classpath. */
    private static MigrationRunner runner(String className) throws ReflectiveOperationException
    {
        Class<?> runnerClass;
        try {
            runnerClass = Class.forName(className, true, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new GradleException("The migration runner " + className + " is not on the classpath; add its artifact to jooqSchemaSnapshotTooling.", e);
        }
        if (!MigrationRunner.class.isAssignableFrom(runnerClass)) {
            throw new GradleException("The migration runner " + className + " does not implement " + MigrationRunner.class.getName());
        }
        return runnerClass.asSubclass(MigrationRunner.class).getConstructor().newInstance();
    }

    /**
     * Dumps the source with the configured options and fails on an empty dump.
     *
     * @param notDumpedToo whether to find the objects of the dumped schemas that the options leave out, for the drift check's live side
     * @param viewsToo whether to find the views of the dumped schemas, to leave them out of the generated Java
     */
    private Dump dump(DatabaseSource source, String fileName, boolean notDumpedToo, boolean viewsToo) throws Exception
    {
        long started = System.nanoTime();
        try (Connection connection = source.privilegedConnection()) {
            List<String> schemas = parameters.getSchemas().get().isEmpty() ? dialect.dumper().defaultSchemas(connection) : parameters.getSchemas().get();
            DumpOptions options = DumpOptions.builder()
                .schemas(schemas)
                .includes(parameters.getIncludes().get())
                .excludes(parameters.getExcludes().get())
                .routines(routines)
                .views(views)
                .viewColumnHeader(viewColumnHeader)
                .dialectOptions(parameters.getDialectOptions().get())
                .build();
            String content = dialect.dumper().dump(connection, options);
            SortedSet<String> objects = DumpedObjects.names(dialect.reader().statements(fileName, content));
            if (objects.isEmpty()) {
                throw new GradleException("The dump of " + source.describe() + " holds no objects in the schemas " + schemas
                    + (options.includes().isEmpty() && options.excludes().isEmpty() ? "" : " that the dump's includes and excludes select")
                    + ". Configure jooqSchemaSnapshot { migrations { } } that create the schema, or a database that holds it:"
                    + " an empty snapshot would generate an empty jOOQ schema.");
            }
            String notDumped = notDumpedToo ? DumpedObjects.leftOut(dialect, connection, options) : null;
            String notGenerated = viewsToo ? DumpedObjects.views(dialect, connection, options) : null;
            log.lifecycle("[jooq-schema-snapshot] dumped {} objects in {} ms", objects.size(), Workers.millisSince(started));
            return new Dump(content, schemas, objects, notDumped, notGenerated);
        }
    }

    /**
     * jOOQ's XMLGenerator on the live database with neutral settings, completed by the dialect: the live side of the model comparison. The columns of
     * the untyped views are not in it, as the other side cannot have them. jOOQ's export of a snapshot fails on such a view, so there the whole view
     * is left out.
     */
    private InformationSchema liveModel(DatabaseSource source, CodegenConfigurations configurations, Dump dump, SortedSet<String> untypedViews, Path temporary) throws Exception
    {
        Path target = temporary.resolve("xml/live");
        try (Connection connection = source.privilegedConnection()) {
            GenerationTool tool = new GenerationTool();
            tool.setConnection(connection);
            String excludes = dialect.comparesExportedModels() ? CodegenConfigurations.either(dump.notDumped(), DumpedObjects.pattern(untypedViews)) : dump.notDumped();
            tool.run(configurations.liveModel(dump.schemas(), excludes, target));
            InformationSchema model = exportedModel(target);
            dialect.completeLiveModel(model, connection);
            model.getColumns().removeIf(column -> untypedViews.contains(column.getTableSchema() + "." + column.getTableName()));
            return model;
        }
    }

    /**
     * What the reader reads from the fresh dump. Views without column types are no error here: the generated code need not have them.
     *
     * @return {@code null} when the reader fails; the comparison reads the dump again and reports why
     */
    private @Nullable PartialSnapshotReadResult read(Path expected) throws IOException
    {
        try {
            return dialect.reader().readPartially(List.of(expected), null);
        } catch (SnapshotException e) {
            return null;
        }
    }

    /** The model of the fresh dump that the live model is compared with: the reader's own, or jOOQ's XMLGenerator's on the snapshot {@code Database}. */
    private InformationSchema snapshotModel(Path expected, Dump dump, CodegenConfigurations configurations, SortedSet<String> untypedViews, Path temporary) throws Exception
    {
        InformationSchema readerModel = dialect.reader().readPartially(List.of(expected), null).result().informationSchema();
        if (!dialect.comparesExportedModels()) {
            return readerModel;
        }
        Path target = temporary.resolve("xml/snapshot");
        GenerationTool.generate(configurations.snapshotModel(expected, dump.schemas(), DumpedObjects.pattern(untypedViews), target));
        return exportedModel(target);
    }

    /** The model XMLGenerator wrote into the directory. */
    private static InformationSchema exportedModel(Path directory) throws IOException
    {
        Path xml;
        try (Stream<Path> files = Files.walk(directory)) {
            xml = files.filter(file -> file.toString().endsWith(".xml")).findFirst()
                .orElseThrow(() -> new GradleException("jOOQ's XMLGenerator wrote no information_schema XML into " + directory));
        }
        return MiniJAXB.unmarshal(ViewSources.withBlankDefinitions(Files.readString(xml, StandardCharsets.UTF_8)), InformationSchema.class);
    }

    /** The snapshot side on the fresh dump against jOOQ on the live database: the model part by part, then the generated Java file by file. */
    private @Nullable String compareReader(Path expected, Dump dump, InformationSchema liveModel, CodegenConfigurations configurations, List<String> javaSchemas, Path readerCheck,
        Path temporary, boolean withoutViewSources, SortedSet<String> untypedViews)
    {
        InformationSchema readerModel;
        try {
            readerModel = snapshotModel(expected, dump, configurations, untypedViews, temporary);
            if (withoutViewSources) {
                ViewSources.remove(readerModel);
            }
        } catch (SnapshotException | IOException e) {
            return DriftMessages.readerDriftError("The " + dialect.id() + " snapshot reader cannot read the dumped schema: " + e.getMessage(), relative(readerCheck),
                DriftMessages.writtenSides(readerCheck));
        } catch (Exception e) {
            return DriftMessages.readerDriftError("jOOQ cannot export its model of the dumped schema through " + dialect.snapshotDatabaseClass() + ": " + e, relative(readerCheck),
                DriftMessages.writtenSides(readerCheck));
        }
        ModelDiff modelDiff = ModelDiff.compare(readerModel, liveModel);
        List<String> javaFiles;
        try {
            modelDiff.write(readerCheck.resolve("model"));
            Path readerJava = readerCheck.resolve("java/reader");
            GenerationTool.generate(configurations.snapshotJava(expected, javaSchemas, dump.notGenerated(), parameters.getPackageName().get(), readerJava));
            javaFiles = SourceTreeDiff.compare(readerJava, readerCheck.resolve("java/live"));
        } catch (Exception e) {
            SnapshotException cause = SnapshotGeneration.snapshotFailure(e);
            if (cause != null) {
                // The reader told why it cannot give what the generated code wants, so its rules have not drifted.
                String drift = modelDiff.isEmpty() ? ""
                    : "\n\n" + DriftMessages.readerDrift(dialect.id(), modelDiff.differentParts(), List.of(), relative(readerCheck), DriftMessages.writtenSides(readerCheck));
                return cause.getMessage() + drift;
            }
            return DriftMessages.readerDriftError("The Java generated from the dumped schema cannot be compared with the Java generated from the database: " + e,
                relative(readerCheck), DriftMessages.writtenSides(readerCheck));
        }
        if (modelDiff.isEmpty() && javaFiles.isEmpty()) {
            return null;
        }
        return DriftMessages.readerDrift(dialect.id(), modelDiff.differentParts(), javaFiles, relative(readerCheck), DriftMessages.writtenSides(readerCheck));
    }

    /** Writes through a sibling {@code .<name>.partial} file moved over the target once complete, so a failed write leaves the old file as it was. */
    private static void write(Path target, String content) throws IOException
    {
        Path partial = target.resolveSibling("." + target.getFileName() + ".partial");
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try {
            Files.writeString(partial, content, StandardCharsets.UTF_8);
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static void deleteRecursively(Path directory) throws IOException
    {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** The path relative to the root project's directory, as the developer types it, with {@code /} separators. */
    private String relative(Path path)
    {
        Path absolute = path.toAbsolutePath().normalize();
        Path shown = absolute.startsWith(rootDirectory) ? rootDirectory.relativize(absolute) : absolute;
        return shown.toString().replace(File.separatorChar, '/');
    }

    /**
     * One dump.
     *
     * @param content the snapshot
     * @param schemas the schemas dumped
     * @param objects the qualified names of the objects dumped
     * @param notDumped a regular expression of the objects of those schemas the options left out, or {@code null}
     * @param notGenerated a regular expression of the views, when the generated code has none, or {@code null}. Both sides of the comparison exclude
     *     it: the pattern also matches a routine that has the name of a view.
     */
    private record Dump(String content, List<String> schemas, SortedSet<String> objects, @Nullable String notDumped, @Nullable String notGenerated)
    {

        private Dump
        {
            schemas = List.copyOf(schemas);
        }

    }

}
