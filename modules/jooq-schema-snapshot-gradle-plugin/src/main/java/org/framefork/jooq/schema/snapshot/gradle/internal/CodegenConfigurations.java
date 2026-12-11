package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase;
import org.gradle.api.GradleException;
import org.jooq.codegen.GenerationTool;
import org.jooq.codegen.JavaGenerator;
import org.jooq.codegen.XMLGenerator;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.OnError;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.jooq.meta.jaxb.Target;
import org.jspecify.annotations.Nullable;

/**
 * Merges the consumer's jOOQ generator configuration with what the plugin owns: the {@code Database}, the target, the JDBC connection. Every method
 * reads the consumer's file anew, so the configurations never share a mutable JAXB object.
 *
 * <ul>
 *   <li>{@link #snapshotJava}: the consumer's configuration on the dialect's snapshot {@code Database} with {@code scripts} set; no JDBC.</li>
 *   <li>{@link #liveJava}: the same on jOOQ's live {@code Database}, for the drift check; the caller hands the connection to {@link GenerationTool}.</li>
 *   <li>{@link #snapshotModel}: the settings of {@link #liveModel} on the dialect's snapshot {@code Database}.</li>
 *   <li>{@link #liveModel}: neutral settings on the live {@code Database} for {@code XMLGenerator}: unsigned types kept, no forced types, no
 *       naming strategy, only the schemas and the objects the dump holds.</li>
 * </ul>
 *
 * <p>{@link #withoutViewSources()} gives the configurations of a dump that holds only the signatures of views: neither Java holds a view's SQL then.
 *
 * <p>Without {@code generateViews}, {@link #snapshotJava} has no views. jOOQ's live {@code Database} has no switch for that, so the caller of
 * {@link #liveJava} names the views to leave out.
 *
 * <p>With the routine mode {@link DumpMode#NONE}, none of them has routines, whatever the consumer's file says. The live ones get the dump's dialect
 * options as properties of the {@code Database}.
 */
final class CodegenConfigurations
{

    private final SnapshotDialect dialect;
    private final @Nullable Path consumerConfiguration;
    private final Path basedir;
    private final DumpMode routines;
    private final Map<String, String> dialectOptions;
    private final boolean generateViews;
    private final boolean viewSources;

    CodegenConfigurations(SnapshotDialect dialect, @Nullable Path consumerConfiguration, Path basedir, DumpMode routines, Map<String, String> dialectOptions,
        boolean generateViews)
    {
        this(dialect, consumerConfiguration, basedir, routines, dialectOptions, generateViews, true);
    }

    private CodegenConfigurations(SnapshotDialect dialect, @Nullable Path consumerConfiguration, Path basedir, DumpMode routines, Map<String, String> dialectOptions,
        boolean generateViews, boolean viewSources)
    {
        this.dialect = dialect;
        this.consumerConfiguration = consumerConfiguration;
        this.basedir = basedir;
        this.routines = routines;
        this.dialectOptions = Map.copyOf(dialectOptions);
        this.generateViews = generateViews;
        this.viewSources = viewSources;
    }

    /** The same configurations, with the SQL of views left out of the generated Java. */
    CodegenConfigurations withoutViewSources()
    {
        return new CodegenConfigurations(dialect, consumerConfiguration, basedir, routines, dialectOptions, generateViews, false);
    }

    /** Whether the code generated from the snapshot has views: {@code generateViews}, unless the consumer's file has the database's property for it. */
    boolean generatesViews() throws IOException
    {
        return generateViews && !"false".equalsIgnoreCase(property(load(), SnapshotXMLDatabase.INCLUDE_VIEWS_PROPERTY));
    }

    /** The schema of an object for which the snapshot gives none: the consumer's property of the database for it, else the only one of the schemas. */
    @Nullable String defaultSchema(List<String> schemas) throws IOException
    {
        String property = property(load(), SnapshotXMLDatabase.DEFAULT_SCHEMA_PROPERTY);
        return property != null || schemas.size() != 1 ? property : schemas.getFirst();
    }

    /** A property of the configuration's database. */
    private static @Nullable String property(Configuration configuration, String key)
    {
        Generator generator = configuration.getGenerator();
        Database database = generator != null ? generator.getDatabase() : null;
        return database == null ? null : database.getProperties().stream().filter(property -> key.equals(property.getKey())).map(Property::getValue).findFirst().orElse(null);
    }

    /**
     * The consumer's configuration for generating from the snapshot.
     *
     * @param leftOut a regular expression of the objects to exclude, or {@code null}
     */
    Configuration snapshotJava(Path snapshot, List<String> schemas, @Nullable String leftOut, String packageName, Path target) throws IOException
    {
        Configuration configuration = javaConfiguration(schemas, packageName, target);
        Database database = configuration.getGenerator().getDatabase();
        database.setName(dialect.snapshotDatabaseClass());
        database.getProperties().removeIf(property -> SnapshotXMLDatabase.SCRIPTS_PROPERTY.equals(property.getKey()));
        database.getProperties().add(scripts(snapshot));
        String defaultSchema = defaultSchema(schemas);
        if (defaultSchema != null && property(configuration, SnapshotXMLDatabase.DEFAULT_SCHEMA_PROPERTY) == null) {
            database.getProperties().add(new Property().withKey(SnapshotXMLDatabase.DEFAULT_SCHEMA_PROPERTY).withValue(defaultSchema));
        }
        if (!generateViews) {
            database.getProperties().removeIf(property -> SnapshotXMLDatabase.INCLUDE_VIEWS_PROPERTY.equals(property.getKey()));
            database.getProperties().add(new Property().withKey(SnapshotXMLDatabase.INCLUDE_VIEWS_PROPERTY).withValue("false"));
        }
        database.setExcludes(either(leftOut, database.getExcludes()));
        return configuration;
    }

    /**
     * The consumer's configuration on the live database.
     *
     * @param leftOut a regular expression of the objects the snapshot's Java does not have, excluded here too, or {@code null}
     */
    Configuration liveJava(List<String> schemas, @Nullable String leftOut, String packageName, Path target) throws IOException
    {
        Configuration configuration = javaConfiguration(schemas, packageName, target);
        Database database = configuration.getGenerator().getDatabase();
        database.setName(dialect.liveDatabaseClass());
        database.getProperties().removeIf(property -> SnapshotXMLDatabase.SCRIPTS_PROPERTY.equals(property.getKey()));
        addDialectOptions(database);
        database.setExcludes(either(leftOut, database.getExcludes()));
        return configuration;
    }

    /**
     * Neutral settings for {@code XMLGenerator} on the live database, so the model compares with the reader's model of the dump, which no consumer
     * setting filters either.
     *
     * @param schemas the schemas the dump holds
     * @param notDumped a regular expression of the objects the dump left out, or {@code null}
     */
    Configuration liveModel(List<String> schemas, @Nullable String notDumped, Path target) throws IOException
    {
        Configuration configuration = model(dialect.liveDatabaseClass(), schemas, notDumped, target);
        addDialectOptions(configuration.getGenerator().getDatabase());
        return configuration;
    }

    /**
     * The settings of {@link #liveModel} on a snapshot, for a dialect that {@linkplain SnapshotDialect#comparesExportedModels() compares two exports}.
     * An object that the dump holds against its options is not excluded here: it has to show as a difference.
     *
     * @param schemas the schemas the dump holds
     * @param untypedViews a regular expression of the views without column types, or {@code null}
     */
    Configuration snapshotModel(Path snapshot, List<String> schemas, @Nullable String untypedViews, Path target) throws IOException
    {
        Configuration configuration = model(dialect.snapshotDatabaseClass(), schemas, untypedViews, target);
        configuration.getGenerator().getDatabase().getProperties().add(scripts(snapshot));
        return configuration;
    }

    private Configuration model(String databaseClass, List<String> schemas, @Nullable String notDumped, Path target) throws IOException
    {
        Configuration consumer = load();
        Database database = new Database()
            .withName(databaseClass)
            .withUnsignedTypes(true)
            .withIncludes(".*")
            .withExcludes(notDumped)
            .withSchemata(schemas.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList());
        applyRoutineMode(database);
        return new Configuration()
            .withLogging(consumer.getLogging() != null ? consumer.getLogging() : Logging.WARN)
            .withOnError(consumer.getOnError() != null ? consumer.getOnError() : OnError.FAIL)
            .withBasedir(basedir.toString())
            .withGenerator(new Generator()
                .withName(XMLGenerator.class.getName())
                .withDatabase(database)
                .withTarget(new Target().withPackageName("snapshot").withDirectory(target.toAbsolutePath().toString()).withClean(true)));
    }

    private Configuration javaConfiguration(List<String> schemas, String packageName, Path target) throws IOException
    {
        Configuration configuration = load();
        configuration.setJdbc(null);
        if (configuration.getLogging() == null) {
            configuration.setLogging(Logging.WARN);
        }
        if (configuration.getOnError() == null) {
            configuration.setOnError(OnError.FAIL);
        }
        if (configuration.getBasedir() == null) {
            configuration.setBasedir(basedir.toString());
        }
        Generator generator = configuration.getGenerator();
        if (generator == null) {
            generator = new Generator();
            configuration.setGenerator(generator);
        }
        requireJavaGenerator(generator);
        Database database = generator.getDatabase();
        if (database == null) {
            database = new Database();
            generator.setDatabase(database);
        }
        if (database.getSchemata().isEmpty() && isBlank(database.getInputSchema())) {
            database.setSchemata(schemas.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList());
        }
        applyRoutineMode(database);
        if (!viewSources) {
            Generate generate = generator.getGenerate();
            if (generate == null) {
                generate = new Generate();
                generator.setGenerate(generate);
            }
            generate.setSourcesOnViews(false);
        }
        Target generatorTarget = generator.getTarget();
        if (generatorTarget == null) {
            generatorTarget = new Target();
            generator.setTarget(generatorTarget);
        }
        generatorTarget.setPackageName(packageName);
        generatorTarget.setDirectory(target.toAbsolutePath().toString());
        generatorTarget.setClean(true);
        return configuration;
    }

    private static Property scripts(Path snapshot)
    {
        return new Property().withKey(SnapshotXMLDatabase.SCRIPTS_PROPERTY).withValue(snapshot.toAbsolutePath().toString());
    }

    private void addDialectOptions(Database database)
    {
        database.getProperties().removeIf(property -> dialectOptions.containsKey(property.getKey()));
        dialectOptions.forEach((key, value) -> database.getProperties().add(new Property().withKey(key).withValue(value)));
    }

    @SuppressWarnings("deprecation") // A consumer may still set tableValuedFunctions.
    private void applyRoutineMode(Database database)
    {
        if (routines != DumpMode.NONE) {
            return;
        }
        database.setIncludeRoutines(false);
        // jOOQ reads a function that returns rows as a table too, which includeRoutines does not cover. The deprecated tableValuedFunctions would
        // override the switch.
        database.setTableValuedFunctionsAsTables(false);
        database.setTableValuedFunctions(null);
    }

    /** Whether the consumer's configuration names its own schemas, so the plugin's {@code schemas} do not apply to the generated code. */
    boolean namesSchemas() throws IOException
    {
        Generator generator = load().getGenerator();
        Database database = generator != null ? generator.getDatabase() : null;
        return database != null && (!database.getSchemata().isEmpty() || !isBlank(database.getInputSchema()));
    }

    private void requireJavaGenerator(Generator generator)
    {
        String name = generator.getName();
        if (isBlank(name)) {
            generator.setName(JavaGenerator.class.getName());
            return;
        }
        Class<?> generatorClass;
        try {
            generatorClass = Class.forName(name, false, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new GradleException("The jOOQ codegen configuration names the generator " + name + ", which is not on the classpath; add its artifact to jooqSchemaSnapshotTooling.", e);
        }
        if (!JavaGenerator.class.isAssignableFrom(generatorClass)) {
            throw new GradleException("The jOOQ codegen configuration names the generator " + name + ", which is no " + JavaGenerator.class.getName()
                + "; jooq-schema-snapshot generates Java with JavaGenerator or a subclass of it.");
        }
    }

    private Configuration load() throws IOException
    {
        if (consumerConfiguration == null) {
            return new Configuration();
        }
        try (InputStream in = Files.newInputStream(consumerConfiguration)) {
            return GenerationTool.load(in);
        }
    }

    /** A pattern that matches what either one matches. The consumer's stands last and in no group, because it can end in a comment, which would hide the group's end. */
    static @Nullable String either(@Nullable String own, @Nullable String consumers)
    {
        if (isBlank(own)) {
            return consumers;
        }
        if (isBlank(consumers)) {
            return own;
        }
        return "(?:" + own + ")|" + consumers;
    }

    private static boolean isBlank(@Nullable String value)
    {
        return value == null || value.isBlank();
    }

}
