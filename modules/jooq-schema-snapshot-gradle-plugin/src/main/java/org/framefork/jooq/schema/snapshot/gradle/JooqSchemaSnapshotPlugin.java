package org.framefork.jooq.schema.snapshot.gradle;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.gradle.internal.ExportCommands;
import org.gradle.api.GradleException;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.DependencyScopeConfiguration;
import org.gradle.api.artifacts.DependencySet;
import org.gradle.api.artifacts.ExternalModuleDependency;
import org.gradle.api.artifacts.ResolvableConfiguration;
import org.gradle.api.artifacts.dsl.DependencyConstraintHandler;
import org.gradle.api.artifacts.dsl.DependencyFactory;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.attributes.Usage;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.FileCollection;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.jspecify.annotations.Nullable;

/**
 * The {@code org.framefork.jooq-schema-snapshot} plugin: the {@code jooqSchemaSnapshot { }} extension, the tasks {@code exportJooqSnapshot},
 * {@code verifyJooqSnapshot} and {@code generateJooqFromSnapshot}, the internal task {@value #SPRING_LOCATIONS_TASK}, and the configurations of their worker classpaths.
 *
 * <p>The plugin jar holds no jOOQ, no dialect and no database tooling. The tasks run their work in an isolated class loader of
 * {@value #GENERATE_CLASSPATH} or {@value #DATABASE_CLASSPATH}, which hold the consumer's jOOQ version (pinned, so the dialect artifact cannot pull
 * another one), the dialect artifact, and only what the configured database source and migrations need.
 */
public abstract class JooqSchemaSnapshotPlugin implements Plugin<Project>
{

    /** The consumer's configuration for anything the workers need besides the defaults: a platform, a migration runner, a dialect of its own. */
    public static final String TOOLING = "jooqSchemaSnapshotTooling";

    /** The worker classpath of {@code generateJooqFromSnapshot}: jOOQ's code generator and the dialect artifact. */
    public static final String GENERATE_CLASSPATH = "jooqSchemaSnapshotGenerateClasspath";

    /** The worker classpath of {@code exportJooqSnapshot} and {@code verifyJooqSnapshot}: the above, the JDBC driver, and what the source and migrations need. */
    public static final String DATABASE_CLASSPATH = "jooqSchemaSnapshotDatabaseClasspath";

    public static final String EXPORT_TASK = "exportJooqSnapshot";
    public static final String VERIFY_TASK = "verifyJooqSnapshot";
    public static final String GENERATE_TASK = "generateJooqFromSnapshot";
    public static final String SPRING_LOCATIONS_TASK = "resolveSpringFlywayLocations";

    private static final String GENERATE_DEPENDENCIES = "jooqSchemaSnapshotGenerateDependencies";
    private static final String DATABASE_DEPENDENCIES = "jooqSchemaSnapshotDatabaseDependencies";
    private static final List<String> JOOQ_MODULES = List.of("jooq", "jooq-meta", "jooq-codegen");

    /** The Flyway locations when {@code migrations { flyway { } }} names none, relative to the project directory. */
    static final String DEFAULT_FLYWAY_LOCATION = "src/main/resources/db/migration";

    @Override
    public void apply(Project project)
    {
        PluginProperties versions = PluginProperties.load();
        JooqSchemaSnapshotExtension extension = project.getExtensions().create(JooqSchemaSnapshotExtension.NAME, JooqSchemaSnapshotExtension.class);
        applyConventions(project, extension, versions);
        Provider<JooqDetection> detected = detectJooq(project, extension);
        extension.getJooqVersion().convention(detected.map(JooqDetection::requireVersion));
        extension.getJooqGroup().convention(detected.map(JooqDetection::group));

        Classpaths classpaths = configureClasspaths(project, extension, versions);

        TaskProvider<ResolveSpringFlywayLocations> springLocations = project.getTasks().register(SPRING_LOCATIONS_TASK, ResolveSpringFlywayLocations.class, task -> {
            task.setDescription("Finds the directories of the Flyway locations that a Spring Boot configuration file sets.");
            task.getSpringConfig().set(extension.getMigrations().getFlyway().getLocationsFromSpringConfig());
            task.getResourceRoots().from(project.provider(() -> resourceDirectories(project, extension)), extension.getMigrations().getFlyway().getSpringResourceRoots());
            task.getDialect().set(extension.getDialect());
            task.getSpringVendor().set(extension.getDialect().map(id -> DialectDefaults.of(id, versions).map(DialectDefaults::springVendor).orElse(null)));
            task.getToolingClasspath().from(classpaths.database());
            task.getProjectDirectory().set(project.getLayout().getProjectDirectory());
            task.getDirectoriesFile().set(project.getLayout().getBuildDirectory().file("tmp/" + SPRING_LOCATIONS_TASK + "/directories.txt"));
        });

        TaskProvider<ExportJooqSnapshot> export = project.getTasks().register(EXPORT_TASK, ExportJooqSnapshot.class, task -> {
            task.setGroup("jooq");
            task.setDescription("Dumps the database schema, after the configured migrations, into the committed jOOQ schema snapshot.");
            configureDatabaseTask(project, extension, versions, springLocations, task);
            task.getToolingClasspath().from(classpaths.database());
            task.getSnapshotFile().set(extension.getSnapshotFile());
        });
        extension.getVerify().getExportCommand().convention(ExportCommands.suggested(project.getRootDir().toPath(), taskPath(project, EXPORT_TASK)));

        TaskProvider<VerifyJooqSnapshot> verify = project.getTasks().register(VERIFY_TASK, VerifyJooqSnapshot.class, task -> {
            task.setGroup("verification");
            task.setDescription("Checks that the committed jOOQ schema snapshot matches the database schema, and that the snapshot reader reads it as jOOQ reads the database.");
            configureDatabaseTask(project, extension, versions, springLocations, task);
            task.getToolingClasspath().from(classpaths.database());
            task.getCommittedSnapshot().set(extension.getSnapshotFile());
            task.getCodegenConfiguration().set(extension.getCodegenConfiguration());
            task.getGeneratorSchemas().set(extension.getSchemas());
            task.getGenerateViews().set(extension.getGenerateViews());
            task.getPackageName().set(extension.getPackageName());
            task.getJooqVersion().set(extension.getJooqVersion());
            task.getJooqGroup().set(extension.getJooqGroup());
            task.getReaderDriftCheck().set(extension.getVerify().getReaderDriftCheck());
            task.getExportCommand().set(extension.getVerify().getExportCommand());
            task.getReportDirectory().set(extension.getVerify().getReportDirectory());
            task.mustRunAfter(export);
        });

        TaskProvider<GenerateJooqFromSnapshot> generate = project.getTasks().register(GENERATE_TASK, GenerateJooqFromSnapshot.class, task -> {
            task.setGroup("jooq");
            task.setDescription("Generates the jOOQ classes from the committed jOOQ schema snapshot, without a database.");
            task.getDialect().set(extension.getDialect());
            task.getSnapshotFile().set(extension.getSnapshotFile());
            task.getCodegenConfiguration().set(extension.getCodegenConfiguration());
            task.getSchemas().set(extension.getSchemas());
            task.getRoutines().set(extension.getDump().getRoutines());
            task.getGenerateViews().set(extension.getGenerateViews());
            task.getPackageName().set(extension.getPackageName());
            task.getJooqVersion().set(extension.getJooqVersion());
            task.getJooqGroup().set(extension.getJooqGroup());
            task.getToolingClasspath().from(classpaths.generate());
            task.getBasedir().set(project.getLayout().getProjectDirectory());
            task.getOutputDirectory().set(extension.getOutputDirectory());
            task.mustRunAfter(export);
        });

        project.getPluginManager().withPlugin("java", java -> {
            wireSourceSet(project, extension, generate);
            wireCheck(project, extension, verify);
        });
    }

    private static void applyConventions(Project project, JooqSchemaSnapshotExtension extension, PluginProperties versions)
    {
        extension.getDialectArtifact().convention(extension.getDialect().map(id -> DialectDefaults.of(id, versions)
            .map(defaults -> defaults.dialectArtifact() + ":" + versions.version())
            .orElse(null)));
        extension.getSnapshotFile().convention(project.getLayout().getProjectDirectory().file("src/main/jooq/schema.sql"));
        extension.getPackageName().convention(project.provider(() -> {
            String group = String.valueOf(project.getGroup());
            if (group.isBlank()) {
                throw new GradleException("jooqSchemaSnapshot { packageName } is not set, and the project has no group to derive it from.");
            }
            return group + ".jooq";
        }));
        extension.getOutputDirectory().convention(project.getLayout().getBuildDirectory().dir("generated-sources/jooq"));
        extension.getGenerateViews().convention(true);
        extension.getSourceSet().convention(SourceSet.MAIN_SOURCE_SET_NAME);
        extension.getDatabase().getTestcontainers().getTmpfs().convention(true);
        extension.getDatabase().getJdbc().getAllowMigrations().convention(false);
        extension.getDump().getRoutines().convention(AbstractJooqSnapshotDatabaseTask.DEFAULT_DUMP_MODE);
        extension.getDump().getViewColumnHeader().convention("always");
        extension.getDump().getViews().convention(AbstractJooqSnapshotDatabaseTask.defaultViews(extension.getDump().getViewColumnHeader()));
        extension.getVerify().getAddToCheck().convention(true);
        extension.getVerify().getSkipWhenTestExcluded().convention(true);
        extension.getVerify().getReaderDriftCheck().convention(true);
        extension.getVerify().getReportDirectory().convention(project.getLayout().getBuildDirectory().dir("jooq-schema-snapshot"));
    }

    /** The {@code jooq} module on the chosen source set's resolved {@code compileClasspath}, looked up only when the version or group is needed. */
    private static Provider<JooqDetection> detectJooq(Project project, JooqSchemaSnapshotExtension extension)
    {
        return extension.getSourceSet().flatMap(name -> {
            SourceSetContainer sourceSets = project.getExtensions().findByType(SourceSetContainer.class);
            SourceSet sourceSet = sourceSets != null ? sourceSets.findByName(name) : null;
            if (sourceSet == null) {
                throw new GradleException("jooqSchemaSnapshot { sourceSet } names the source set '" + name + "', which this project does not have;"
                    + " apply the java plugin, or set jooqSchemaSnapshot { jooqVersion } and { jooqGroup }.");
            }
            String configuration = sourceSet.getCompileClasspathConfigurationName();
            return project.getConfigurations().named(configuration)
                .flatMap(classpath -> classpath.getIncoming().getResolutionResult().getRootComponent())
                .map(root -> JooqDetection.detect(root, "the " + configuration + " of " + project.getDisplayName()));
        });
    }

    /** The resource directories of the chosen source set, none when the project does not have it. */
    private static FileCollection resourceDirectories(Project project, JooqSchemaSnapshotExtension extension)
    {
        SourceSetContainer sourceSets = project.getExtensions().findByType(SourceSetContainer.class);
        SourceSet sourceSet = sourceSets != null ? sourceSets.findByName(extension.getSourceSet().get()) : null;
        return sourceSet != null ? sourceSet.getResources().getSourceDirectories() : project.files();
    }

    private record Classpaths(NamedDomainObjectProvider<ResolvableConfiguration> generate, NamedDomainObjectProvider<ResolvableConfiguration> database)
    {
    }

    /**
     * The consumer's {@value #TOOLING}, two internal dependency scopes holding the defaults, and the two resolvable worker classpaths. The defaults are
     * added lazily, when a classpath resolves, so they follow the extension as configured; the database tooling is added at a preferred version only,
     * so a platform in {@value #TOOLING} overrides it.
     */
    private static Classpaths configureClasspaths(Project project, JooqSchemaSnapshotExtension extension, PluginProperties versions)
    {
        DependencyFactory dependencyFactory = project.getDependencyFactory();
        DependencyConstraintHandler constraints = project.getDependencies().getConstraints();
        NamedDomainObjectProvider<DependencyScopeConfiguration> tooling = project.getConfigurations().dependencyScope(TOOLING, configuration ->
            configuration.setDescription("Anything the jOOQ schema snapshot workers need besides the defaults: a platform, a migration runner, a dialect of your own."));
        NamedDomainObjectProvider<DependencyScopeConfiguration> generateDependencies = project.getConfigurations().dependencyScope(GENERATE_DEPENDENCIES, configuration -> {
            configuration.setDescription("The default dependencies of " + GENERATE_CLASSPATH + ".");
            configuration.extendsFrom(tooling.get());
            configuration.withDependencies(dependencies -> {
                addGenerateDefaults(dependencies, dependencyFactory, extension);
                addJooqConstraints(configuration, constraints, extension);
            });
        });
        NamedDomainObjectProvider<DependencyScopeConfiguration> databaseDependencies = project.getConfigurations().dependencyScope(DATABASE_DEPENDENCIES, configuration -> {
            configuration.setDescription("The default dependencies of " + DATABASE_CLASSPATH + ".");
            configuration.extendsFrom(generateDependencies.get());
            configuration.withDependencies(dependencies -> addDatabaseDefaults(dependencies, dependencyFactory, extension, versions));
        });
        ObjectFactory objects = project.getObjects();
        NamedDomainObjectProvider<ResolvableConfiguration> generate = project.getConfigurations().resolvable(GENERATE_CLASSPATH, configuration -> {
            configuration.setDescription("The worker classpath of " + GENERATE_TASK + ".");
            configuration.extendsFrom(generateDependencies.get());
            configureWorkerClasspath(configuration, objects, extension);
        });
        NamedDomainObjectProvider<ResolvableConfiguration> database = project.getConfigurations().resolvable(DATABASE_CLASSPATH, configuration -> {
            configuration.setDescription("The worker classpath of " + EXPORT_TASK + " and " + VERIFY_TASK + ".");
            configuration.extendsFrom(databaseDependencies.get());
            configureWorkerClasspath(configuration, objects, extension);
        });
        return new Classpaths(generate, database);
    }

    private static void addGenerateDefaults(DependencySet dependencies, DependencyFactory dependencyFactory, JooqSchemaSnapshotExtension extension)
    {
        String dialectArtifact = extension.getDialectArtifact().getOrNull();
        if (dialectArtifact != null) {
            dependencies.add(dependencyFactory.create(dialectArtifact));
        }
        String version = extension.getJooqVersion().get();
        ExternalModuleDependency codegen = dependencyFactory.create(extension.getJooqGroup().get(), "jooq-codegen", null);
        codegen.version(constraint -> constraint.strictly(version));
        codegen.because("The generated code must come from the jOOQ it compiles against");
        dependencies.add(codegen);
    }

    /**
     * Pins every jOOQ module to the consumer's group and version with {@code strictly}: the dialect artifact depends on {@code org.jooq:jooq-meta} at
     * the version this library compiles against, and neither that nor a platform in {@value #TOOLING} may raise it. A conflicting requirement fails
     * the resolution instead of silently changing the jOOQ the code is generated with.
     */
    private static void addJooqConstraints(Configuration configuration, DependencyConstraintHandler constraints, JooqSchemaSnapshotExtension extension)
    {
        if (!configuration.getDependencyConstraints().isEmpty()) {
            return;
        }
        String group = extension.getJooqGroup().get();
        String version = extension.getJooqVersion().get();
        for (String module : JOOQ_MODULES) {
            configuration.getDependencyConstraints().add(constraints.create(group + ":" + module, constraint -> {
                constraint.version(versionConstraint -> versionConstraint.strictly(version));
                constraint.because("jooq-schema-snapshot generates with the jOOQ the generated code compiles against");
            }));
        }
    }

    private static void addDatabaseDefaults(DependencySet dependencies, DependencyFactory dependencyFactory, JooqSchemaSnapshotExtension extension, PluginProperties versions)
    {
        if (extension.getMigrations().springLocationsConfigured()) {
            addPreferred(dependencies, dependencyFactory, "org.yaml:snakeyaml:" + versions.snakeyamlVersion());
        }
        DialectDefaults defaults = DialectDefaults.of(extension.getDialect().get(), versions).orElse(null);
        if (defaults == null) {
            return;
        }
        addPreferred(dependencies, dependencyFactory, defaults.jdbcDriver());
        if (extension.getDatabase().sourceKind() == DatabaseSpec.SourceKind.TESTCONTAINERS) {
            defaults.testcontainers().forEach(notation -> addPreferred(dependencies, dependencyFactory, notation));
        }
        if (extension.getMigrations().flywayConfigured()) {
            defaults.flyway().forEach(notation -> addPreferred(dependencies, dependencyFactory, notation));
        }
    }

    /** Adds {@code group:name:version} with the version only preferred, so any other requirement, such as a platform's, wins. */
    private static void addPreferred(DependencySet dependencies, DependencyFactory dependencyFactory, String notation)
    {
        String[] parts = notation.split(":", 3);
        ExternalModuleDependency dependency = dependencyFactory.create(parts[0], parts[1], null);
        dependency.version(constraint -> constraint.prefer(parts[2]));
        dependencies.add(dependency);
    }

    /** A runtime classpath of jars, on which a commercial jOOQ edition replaces the open-source modules. */
    private static void configureWorkerClasspath(Configuration configuration, ObjectFactory objects, JooqSchemaSnapshotExtension extension)
    {
        configuration.attributes(attributes -> {
            attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, Usage.JAVA_RUNTIME));
            attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY));
            attributes.attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.class, LibraryElements.JAR));
            attributes.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.class, Bundling.EXTERNAL));
        });
        // A commercial edition replaces the open-source modules, which the dialect artifact depends on, rather than sitting next to them; the
        // strictly constraints of addJooqConstraints then pin its version.
        configuration.getResolutionStrategy().eachDependency(details -> {
            String group = extension.getJooqGroup().get();
            if (JOOQ_MODULES.contains(details.getRequested().getName()) && JooqDetection.isJooqGroup(details.getRequested().getGroup()) && !group.equals(details.getRequested().getGroup())) {
                details.useTarget(group + ":" + details.getRequested().getName() + ":" + extension.getJooqVersion().get());
                details.because("jooq-schema-snapshot generates with the consumer's jOOQ edition");
            }
        });
    }

    private static void configureDatabaseTask(Project project, JooqSchemaSnapshotExtension extension, PluginProperties versions, TaskProvider<ResolveSpringFlywayLocations> springLocations,
        AbstractJooqSnapshotDatabaseTask task)
    {
        DatabaseSpec database = extension.getDatabase();
        TestcontainersSpec testcontainers = database.getTestcontainers();
        JdbcSpec jdbc = database.getJdbc();
        MigrationsSpec migrations = extension.getMigrations();
        DumpSpec dump = extension.getDump();

        task.getDialect().set(extension.getDialect());
        task.getSourceKind().set(project.provider(() -> database.sourceKind().name()));

        task.getImage().set(testcontainers.getImage());
        task.getTmpfs().set(testcontainers.getTmpfs());
        task.getDatabaseName().set(testcontainers.getDatabaseName());
        task.getUsername().set(testcontainers.getUsername());
        task.getPassword().set(testcontainers.getPassword());
        task.getEnv().set(testcontainers.getEnv());
        task.getCommand().set(testcontainers.getCommand());
        task.getLabels().put("framefork.jooq-schema-snapshot", task.getName());
        task.getLabels().putAll(testcontainers.getLabels());
        task.getStartupTimeout().set(testcontainers.getStartupTimeout());

        task.getJdbcUrl().set(jdbc.getUrl());
        task.getJdbcUsername().set(jdbc.getUsername());
        task.getJdbcPassword().set(jdbc.getPassword());
        task.getJdbcPrivilegedUsername().set(jdbc.getPrivilegedUsername().orElse(jdbc.getUsername()));
        task.getJdbcPrivilegedPassword().set(jdbc.getPrivilegedPassword().orElse(jdbc.getPassword()));
        task.getAllowMigrations().set(jdbc.getAllowMigrations());

        Provider<Boolean> flywayEnabled = project.provider(migrations::flywayConfigured);
        task.getFlywayEnabled().set(flywayEnabled);
        // No convention on the locations: since Gradle 8.7, from() on a file collection that holds only its convention adds to the convention.
        task.getFlywayLocations().from(project.provider(() -> {
            if (!migrations.flywayConfigured()) {
                return project.files();
            }
            ConfigurableFileCollection locations = migrations.getFlyway().getLocations();
            return locations.isEmpty() && !migrations.springLocationsConfigured() ? project.files(DEFAULT_FLYWAY_LOCATION) : locations;
        }));
        // Not part of the collection above or of the extension's locations: those are queried at configuration time, when a task's output cannot be.
        Provider<List<File>> springDirectories = springLocations.flatMap(ResolveSpringFlywayLocations::getDirectoriesFile).map(ResolveSpringFlywayLocations::directories);
        task.getFlywayLocations().from(project.provider(() -> migrations.springLocationsConfigured() ? List.of(springDirectories) : List.of()));
        task.getFlywayProperties().set(project.provider(() -> migrations.flywayConfigured() ? flywayProperties(migrations) : Map.of()));
        task.getSqlScripts().from(project.provider(() -> migrations.sqlScriptsConfigured() ? migrations.getSqlScripts().getScripts() : project.files()));
        task.getSqlScriptsConnectionProperties().set(extension.getDialect().map(id -> DialectDefaults.of(id, versions)
            .map(DialectDefaults::sqlScriptsConnectionProperties)
            .orElse(Map.of())));
        task.getCustomRunnerClass().set(migrations.getCustom().getRunnerClass());
        task.getCustomRunnerProperties().set(migrations.getCustom().getProperties());

        task.getSchemas().set(extension.getSchemas());
        task.getIncludes().set(dump.getIncludes());
        task.getExcludes().set(dump.getExcludes());
        task.getRoutines().set(dump.getRoutines());
        task.getViews().set(dump.getViews());
        task.getViewColumnHeader().set(dump.getViewColumnHeader());
        task.getDialectOptions().set(dump.getDialectOptions());

        task.getProjectDirectory().set(project.getLayout().getProjectDirectory());
        task.getRootDirectory().set(project.getIsolated().getRootProject().getProjectDirectory());
    }

    /** The {@code flyway { }} block as Flyway's {@code flyway.*} configuration keys; the locations are passed separately, as files. */
    private static Map<String, String> flywayProperties(MigrationsSpec migrations)
    {
        MigrationsSpec.FlywaySpec flyway = migrations.getFlyway();
        Map<String, String> properties = new LinkedHashMap<>();
        putIfPresent(properties, "flyway.table", flyway.getTable().getOrNull());
        putIfPresent(properties, "flyway.defaultSchema", flyway.getDefaultSchema().getOrNull());
        List<String> schemas = flyway.getSchemas().getOrElse(List.of());
        if (!schemas.isEmpty()) {
            properties.put("flyway.schemas", String.join(",", schemas));
        }
        putIfPresent(properties, "flyway.createSchemas", flyway.getCreateSchemas().getOrNull());
        putIfPresent(properties, "flyway.outOfOrder", flyway.getOutOfOrder().getOrNull());
        putIfPresent(properties, "flyway.validateOnMigrate", flyway.getValidateOnMigrate().getOrNull());
        putIfPresent(properties, "flyway.baselineOnMigrate", flyway.getBaselineOnMigrate().getOrNull());
        properties.putAll(flyway.getProperties().getOrElse(Map.of()));
        if (migrations.springLocationsConfigured() && properties.containsKey("flyway.locations")) {
            throw new GradleException("jooqSchemaSnapshot { migrations { flyway { } } } sets locationsFromSpringConfig and also the property flyway.locations, which would replace the"
                + " locations of the file. Remove one of them.");
        }
        return properties;
    }

    private static void putIfPresent(Map<String, String> properties, String key, @Nullable Object value)
    {
        if (value != null) {
            properties.put(key, String.valueOf(value));
        }
    }

    /**
     * Adds the generated sources to the chosen source set, which makes its {@code compileJava} depend on the generation. No other source set may depend
     * on it, because its classes can be on the generation's worker classpath, such as a generator strategy. So the task's output is inside the mapped
     * value: {@code output.zip(...)} or {@code output.map(...)} would carry the dependency with an empty list as well.
     */
    private static void wireSourceSet(Project project, JooqSchemaSnapshotExtension extension, TaskProvider<GenerateJooqFromSnapshot> generate)
    {
        Provider<Directory> output = generate.flatMap(GenerateJooqFromSnapshot::getOutputDirectory);
        project.getExtensions().getByType(SourceSetContainer.class).configureEach(sourceSet -> {
            String name = sourceSet.getName();
            sourceSet.getJava().srcDir(extension.getSourceSet().map(chosen -> chosen.equals(name) ? List.of(output) : List.<Provider<Directory>>of()));
        });
    }

    /**
     * {@code check} depends on the verify task unless {@code verify { addToCheck }} is off, or the build excludes {@code test} and
     * {@code verify { skipWhenTestExcluded }} is on: {@code -x test} is the documented build without Docker.
     */
    private static void wireCheck(Project project, JooqSchemaSnapshotExtension extension, TaskProvider<VerifyJooqSnapshot> verify)
    {
        boolean testExcluded = project.getGradle().getStartParameter().getExcludedTaskNames().stream()
            .anyMatch(name -> name.equals("test") || name.endsWith(":test"));
        VerifySpec spec = extension.getVerify();
        project.getTasks().named("check").configure(check -> check.dependsOn(spec.getAddToCheck().zip(spec.getSkipWhenTestExcluded(),
            (add, skip) -> add && !(skip && testExcluded) ? List.of(verify) : List.of())));
    }

    private static String taskPath(Project project, String taskName)
    {
        String projectPath = project.getPath();
        return (projectPath.equals(":") ? "" : projectPath) + ":" + taskName;
    }

}
