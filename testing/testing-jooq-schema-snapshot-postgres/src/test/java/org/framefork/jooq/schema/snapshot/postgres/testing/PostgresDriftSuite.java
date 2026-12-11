package org.framefork.jooq.schema.snapshot.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.check.ModelDiff;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.framefork.jooq.schema.snapshot.postgres.PostgresTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainersLookup;
import org.jooq.codegen.GenerationTool;
import org.jooq.codegen.XMLGenerator;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Jdbc;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.OnError;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.jooq.meta.jaxb.Target;
import org.jooq.util.jaxb.tools.MiniJAXB;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The drift check as the library's own regression test: for one PostgreSQL image, each fixture schema is dumped, read back and generated from, and every
 * result must equal what jOOQ reads from the live database. A subclass per image runs it.
 *
 * <p>Every fixture is a file of its own, loaded into a database of its own. A comment line {@code -- schemas: <schema>, <schema>} names its schemas. A
 * comment line {@code -- live <file>: <text>} in it says that the Java that jOOQ generates from the live database has the text in the file, and
 * {@code -- live not <file>: <text>} that it has not. An equal result alone would also come from a case that jOOQ ignores.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class PostgresDriftSuite
{

    /** The schemas of a fixture whose file does not say otherwise. */
    private static final List<String> SCHEMAS = List.of("app", "app_reporting");

    private static final Pattern FIXTURE_SCHEMAS = Pattern.compile("^-- schemas: (.+)$", Pattern.MULTILINE);

    private static final Pattern EXPECTATION = Pattern.compile("(?m)^ *-- live (not )?([^ :]+): (.+)$");

    private final SnapshotDialect dialect = SnapshotDialects.find("postgres");
    private final DialectTestcontainers testcontainers = DialectTestcontainersLookup.find("postgres");
    private final Map<String, Generated> live = new HashMap<>();

    private JdbcDatabaseContainer<?> container;

    @TempDir
    Path dir;

    /** The image to test, pinned to a patch version. */
    abstract String image();

    /** The names of the fixture files. */
    List<String> fixtures()
    {
        return List.of("columns", "constraints", "indexes", "names", "partitions", "search-path", "sequences", "types");
    }

    /**
     * What jOOQ generates from one database.
     *
     * @param java the directory of the Java
     * @param model the export of jOOQ's XMLGenerator
     */
    private record Generated(Path java, InformationSchema model)
    {
    }

    @BeforeAll
    void startTheDatabaseWithTheFixtures(@TempDir Path liveDir) throws Exception
    {
        container = testcontainers.create(DockerImageName.parse(image()));
        container.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
        container.withLabel("purpose", "jooq-schema-snapshot-drift-suite");
        container.start();
        for (String fixture : fixtures()) {
            load(fixture, fixture);
            live.put(fixture, generateFromLiveDatabase(fixture, schemas(fixture), null, liveDir.resolve(fixture)));
        }
    }

    @AfterAll
    void stopTheDatabase()
    {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void theTestcontainersFactoryIsFoundForTheDialect() throws Exception
    {
        assertThat(testcontainers).isInstanceOf(PostgresTestcontainers.class);
        assertThat(testcontainers.defaultImage()).isEqualTo("postgres:18");
        try (Connection connection = testcontainers.privilegedConnection(container)) {
            assertThat(connection.getCatalog()).isEqualTo(container.getDatabaseName());
        }
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void everyCaseOfTheFixtureShowsInTheJavaGeneratedFromTheLiveDatabase(String fixture) throws Exception
    {
        Path java = live(fixture).java().resolve("com/example/jooq");
        Matcher expectation = EXPECTATION.matcher(sql(fixture));
        List<String> failed = new ArrayList<>();
        int expectations = 0;
        while (expectation.find()) {
            expectations++;
            Path file = java.resolve(expectation.group(2));
            String content = Files.exists(file) ? Files.readString(file) : null;
            if (content == null || content.contains(expectation.group(3)) == (expectation.group(1) != null)) {
                failed.add(expectation.group().strip() + (content == null ? " (no such file)" : ""));
            }
        }
        assertThat(expectations).isPositive();
        assertThat(failed).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void jooqReadsTheDumpAsItReadsTheLiveDatabase(String fixture) throws Exception
    {
        assertThat(differences(fixture, dump(fixture))).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void aSecondDumpIsTheSame(String fixture) throws Exception
    {
        String first = dump(fixture);

        assertThat(dump(fixture)).isEqualTo(first);
        // The OIDs of the objects are other ones here.
        load(fixture, fixture + "-again");
        assertThat(dump(fixture + "-again", options(fixture).build())).isEqualTo(first);
    }

    /** Edits of the dumps, each of which changes what jOOQ generates. The reader that ignored one would hide a difference. */
    static Stream<Arguments> edits()
    {
        return Stream.of(
            arguments("columns", "c bigint,", "c integer,"),
            arguments("columns", "b character varying,", "b character varying(9),"),
            arguments("columns", "b integer[][][],", "b integer[],"),
            arguments("columns", "c time(3) without time zone,", "c time(4) without time zone,"),
            arguments("columns", "DEFAULT 1.5,", "DEFAULT 1.6,"),
            arguments("columns", "d integer NOT NULL DEFAULT 3", "d integer DEFAULT 3"),
            arguments("columns", "GENERATED ALWAYS AS ((a * 2)) STORED", "GENERATED ALWAYS AS ((a * 3)) STORED"),
            arguments("columns", "'a foreign table'", "'a table'"),
            arguments("constraints", "CONSTRAINT customer_region_code UNIQUE (region, code)", "CONSTRAINT customer_region_code UNIQUE (code, region)"),
            arguments("constraints", "CONSTRAINT orders_pkey PRIMARY KEY", "CONSTRAINT orders_pkey UNIQUE"),
            arguments("constraints", "(customer_code, customer_region) REFERENCES app.customer(code, region)", "(customer_code, customer_region) REFERENCES app.customer(region, code)"),
            arguments("constraints", "REFERENCES app.customer(id) ON DELETE CASCADE", "REFERENCES app.customer(id) ON DELETE RESTRICT"),
            arguments("constraints", "CHECK ((total > 2))", "CHECK ((total > 4))"),
            arguments("constraints", "-- @references fk_ab ambiguous_ba", "-- @references fk_ab ambiguous_ab"),
            arguments("indexes", "(a DESC NULLS LAST, c NULLS FIRST, b DESC)", "(a, c NULLS FIRST, b DESC)"),
            arguments("indexes", "CREATE UNIQUE INDEX unique_pair", "CREATE INDEX unique_pair"),
            arguments("indexes", "USING btree (id DESC)", "USING btree (id)"),
            arguments("names", "line2; -- x", "line2; -- y"),
            arguments("names", "it''s the schema", "it is the schema"),
            arguments("partitions", "REFERENCES app.event_2024(id, day) ON DELETE CASCADE", "REFERENCES app.event_2024(id, day) ON DELETE RESTRICT"),
            arguments("partitions", "CREATE INDEX event_2024_size_idx", "CREATE INDEX event_2024_size_idx2"),
            arguments("constraints", "(x, y, z) REFERENCES app.cycle(b, c, a)", "(x, y, z) REFERENCES app.cycle(c, a, b)"),
            arguments("search-path", "REFERENCES public.customer(id) ON DELETE CASCADE", "REFERENCES public.customer(id) ON DELETE RESTRICT"),
            arguments("search-path", "REFERENCES public.customer(id)\n", "REFERENCES app_reporting.customer(id)\n"),
            arguments("sequences", "START 10 INCREMENT -2", "START 11 INCREMENT -2"),
            arguments("sequences", "id integer GENERATED ALWAYS AS IDENTITY", "id integer GENERATED BY DEFAULT AS IDENTITY"),
            arguments("sequences", "nextval('app.own_seq'::regclass)", "nextval('app.own'::regclass)"),
            arguments("sequences", "'it''s; a sequence'", "'a sequence'"),
            arguments("types", "ENUM ('draft', 'new', 'paid')", "ENUM ('new', 'draft', 'paid')"),
            arguments("types", "'two\\r\nlines'", "'two\nlines'"),
            arguments("types", "states app.state[] DEFAULT", "states app.hostile_labels[] DEFAULT"),
            arguments("types", "  here app.state,", "  here app_reporting.state,"),
            arguments("types", "  amount app.amount\n);\nCOMMENT ON TYPE", "  amount app.code\n);\nCOMMENT ON TYPE"),
            arguments("types", "'the street'", "'the road'"),
            arguments("types", "'the amount'", "'the sum'"),
            arguments("types", "CONSTRAINT a CHECK ((VALUE > (1)::numeric))", "CONSTRAINT a CHECK ((VALUE > (7)::numeric))"),
            arguments("types", "CREATE DOMAIN app.code AS character varying(20)", "CREATE DOMAIN app.code AS character varying(21)"),
            arguments("types", "elsewhere.number AS numeric(5,1) NOT NULL", "elsewhere.number AS numeric(5,1)"),
            arguments("types", "-- @not-generated\nCREATE DOMAIN elsewhere.number AS numeric(5,1)", "-- @not-generated\nCREATE DOMAIN elsewhere.number AS numeric(5,2)"),
            arguments("types", "-- @array-type _odd_1\n", ""));
    }

    @ParameterizedTest
    @MethodSource("edits")
    void anEditedDumpDiffersFromTheLiveDatabase(String fixture, String text, String replacement) throws Exception
    {
        String dump = dump(fixture);
        assertThat(dump).contains(text);

        assertThat(differences(fixture, dump.replace(text, replacement))).isNotEmpty();
    }

    @Test
    void jooqReadsADumpWithoutSomeObjectsAsItReadsTheLiveDatabaseWithoutThem() throws Exception
    {
        assertExcluded("constraints", "app\\.customer");
        // jOOQ still hides the sequences of the serial columns, whose table it does not generate.
        String dump = assertExcluded("sequences", "app\\.(serials|shared_1|own_seq)");
        // A column of a domain that is left out has the domain's base type.
        String types = assertExcluded("types", "app\\.(state|amount|address|over_checked|day|counter)");
        assertThat(types).contains("-- @not-generated\nCREATE DOMAIN app.amount AS").doesNotContain("CREATE TYPE app.state", "CREATE TYPE app.address");
        assertThat(dump).contains("CREATE TABLE app_reporting.serials").doesNotContain("app.serials", "CREATE TABLE app.shared_1", "CREATE SEQUENCE app.own_seq");
    }

    /** jOOQ's own class reads the checks of a domain in no order, so in another one when PostgreSQL plans the query differently. */
    @Test
    void theLiveSideIsTheSameWhateverTheQueryPlan() throws Exception
    {
        try (Connection connection = connection("types"); Statement statement = connection.createStatement()) {
            statement.execute("ALTER DATABASE types SET enable_hashjoin = off");
            try {
                Generated again = generateFromLiveDatabase("types", schemas("types"), null, Files.createTempDirectory(dir, "live"));

                assertThat(SourceTreeDiff.compare(again.java(), live("types").java())).isEmpty();
            } finally {
                statement.execute("ALTER DATABASE types RESET enable_hashjoin");
            }
        }
    }

    @Test
    void jooqReadsSomeSchemasOfADumpAsItReadsThemLive() throws Exception
    {
        // A foreign key there references a table of the other schema, and there is a table of the same name.
        List<String> schemas = List.of("app_reporting");
        Generated fromLive = generateFromLiveDatabase("constraints", schemas, null, Files.createTempDirectory(dir, "live"));

        assertThat(differences(fromLive, schemas, dump("constraints"))).isEmpty();
    }

    private String assertExcluded(String fixture, String excludes) throws Exception
    {
        String dump = dump(fixture, options(fixture).excludes(excludes).build());
        Generated fromLive = generateFromLiveDatabase(fixture, schemas(fixture), excludes, Files.createTempDirectory(dir, "live"));
        assertThat(differences(fromLive, schemas(fixture), dump)).isEmpty();
        return dump;
    }

    @Test
    void theObjectNamesAreTheObjectsOfAFullDump() throws Exception
    {
        for (String fixture : fixtures()) {
            List<String> schemas = schemas(fixture);
            try (Connection connection = connection(fixture)) {
                List<String> dumped = dialect.reader().statements("schema.sql", dump(fixture)).stream()
                    .filter(statement -> statement.schema() != null && schemas.contains(statement.schema())).map(SnapshotStatement::qualifiedName).toList();

                assertThat(dialect.objectNames(connection, schemas)).containsExactlyElementsOf(new TreeSet<>(dumped));
            }
        }
    }

    @Test
    void theDumpHoldsTheConnectionsSchemaWhenTheOptionsNameNone() throws Exception
    {
        try (Connection connection = connection("sequences")) {
            connection.setSchema("app_reporting");

            assertThat(dialect.dumper().defaultSchemas(connection)).containsExactly("app_reporting");
            assertThat(dialect.dumper().dump(connection, DumpOptions.defaults())).isEqualTo("""
                CREATE SCHEMA IF NOT EXISTS app_reporting;

                CREATE SEQUENCE app_reporting.plain AS bigint START 1 INCREMENT 7 MINVALUE 1 MAXVALUE 9223372036854775807;

                CREATE SEQUENCE app_reporting.serials_id_seq AS integer START 1 INCREMENT 1 MINVALUE 1 MAXVALUE 2147483647;

                CREATE TABLE app_reporting.serials (
                  id integer NOT NULL DEFAULT nextval('serials_id_seq'::regclass),
                  CONSTRAINT serials_pkey PRIMARY KEY (id)
                );
                """);
        }
    }

    /** The differences between what jOOQ generates from the dump and from the fixture's live database. */
    private List<String> differences(String fixture, String dump) throws Exception
    {
        return differences(live(fixture), schemas(fixture), dump);
    }

    private List<String> differences(Generated fromLive, List<String> schemas, String dump) throws Exception
    {
        Path snapshot = Files.createTempDirectory(dir, "snapshot").resolve("schema.sql");
        Files.writeString(snapshot, dump);
        List<Property> properties = List.of(new Property().withKey("scripts").withValue(snapshot.toString()));
        Generated fromSnapshot = generate(dialect.snapshotDatabaseClass(), properties, null, schemas, null, snapshot.resolveSibling("out"));
        List<String> differences = new ArrayList<>(SourceTreeDiff.compare(fromSnapshot.java(), fromLive.java()));
        ModelDiff.compare(fromSnapshot.model(), fromLive.model()).differentParts().forEach(part -> differences.add("model of " + part));
        return differences;
    }

    private Generated generateFromLiveDatabase(String database, List<String> schemas, String excludes, Path target) throws Exception
    {
        Jdbc jdbc = new Jdbc().withDriver(dialect.jdbcDriverClass()).withUrl(url(database)).withUser(container.getUsername()).withPassword(container.getPassword());
        Generated generated = generate(dialect.liveDatabaseClass(), List.of(), jdbc, schemas, excludes, target);
        try (Connection connection = connection(database)) {
            dialect.completeLiveModel(generated.model(), connection);
        }
        return generated;
    }

    /** Runs jOOQ's JavaGenerator and XMLGenerator as a dump without routines has them run. */
    private static Generated generate(String databaseClass, List<Property> properties, Jdbc jdbc, List<String> schemas, String excludes, Path target) throws Exception
    {
        Path java = target.resolve("java");
        GenerationTool.generate(configuration(databaseClass, properties, jdbc, schemas, excludes, new Generator()
            .withGenerate(new Generate().withGeneratedAnnotation(false).withPojos(true).withDaos(true))
            .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(java.toString()))));
        Path xml = target.resolve("xml");
        GenerationTool.generate(configuration(databaseClass, properties, jdbc, schemas, excludes, new Generator()
            .withName(XMLGenerator.class.getName())
            .withTarget(new Target().withPackageName("snapshot").withDirectory(xml.toString()))));
        try (Stream<Path> files = Files.walk(xml)) {
            Path export = files.filter(file -> file.toString().endsWith(".xml")).findFirst().orElseThrow();
            return new Generated(java, MiniJAXB.unmarshal(Files.readString(export), InformationSchema.class));
        }
    }

    private static Configuration configuration(String databaseClass, List<Property> properties, Jdbc jdbc, List<String> schemas, String excludes, Generator generator)
    {
        return new Configuration()
            .withLogging(Logging.WARN)
            .withOnError(OnError.FAIL)
            .withJdbc(jdbc)
            .withGenerator(generator.withDatabase(new Database()
                .withName(databaseClass)
                .withProperties(properties)
                .withIncludes(".*")
                .withExcludes(excludes)
                .withIncludeRoutines(false)
                .withTableValuedFunctionsAsTables(false)
                .withSchemata(schemas.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList())));
    }

    private static DumpOptions.Builder options(String fixture) throws IOException
    {
        return DumpOptions.builder().schemas(schemas(fixture)).routines(DumpMode.NONE).views(DumpMode.NONE);
    }

    private String dump(String fixture) throws Exception
    {
        return dump(fixture, options(fixture).build());
    }

    private String dump(String database, DumpOptions options) throws Exception
    {
        try (Connection connection = connection(database)) {
            return dialect.dumper().dump(connection, options);
        }
    }

    private Generated live(String fixture)
    {
        return Objects.requireNonNull(live.get(fixture), fixture);
    }

    private static List<String> schemas(String fixture) throws IOException
    {
        Matcher schemas = FIXTURE_SCHEMAS.matcher(sql(fixture));
        return schemas.find() ? List.of(schemas.group(1).split(", ")) : SCHEMAS;
    }

    private static String sql(String fixture) throws IOException
    {
        try (InputStream in = PostgresDriftSuite.class.getResourceAsStream("/fixture/" + fixture + ".sql")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void load(String fixture, String database) throws Exception
    {
        try (Connection connection = testcontainers.privilegedConnection(container); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE \"" + database + "\"");
        }
        try (Connection connection = connection(database); Statement statement = connection.createStatement()) {
            statement.execute(sql(fixture));
        }
    }

    private Connection connection(String database) throws SQLException
    {
        return DriverManager.getConnection(url(database), container.getUsername(), container.getPassword());
    }

    private String url(String database)
    {
        return container.getJdbcUrl().replace("/" + container.getDatabaseName() + "?", "/" + database + "?");
    }
}
