package org.framefork.jooq.schema.snapshot.postgres.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.check.ModelDiff;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.framefork.jooq.schema.snapshot.postgres.PostgresDdlException;
import org.framefork.jooq.schema.snapshot.postgres.PostgresTestcontainers;
import org.framefork.jooq.schema.snapshot.postgres.RenamedFieldLiveDatabase;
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
import org.jooq.meta.postgres.PostgresDatabase;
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
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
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
    private final Map<String, Map<Modes, Generated>> live = new HashMap<>();

    private JdbcDatabaseContainer<?> container;

    @TempDir
    Path dir;

    /** The image to test, pinned to a patch version. */
    abstract String image();

    /** The names of the fixture files. */
    List<String> fixtures()
    {
        return List.of("columns", "constraints", "extension-names", "extensions", "indexes", "names", "partitions", "routine-comments", "routines", "search-path", "search-path-routines", "sequences", "types", "views");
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

    /** How much of the code a dump holds. */
    private record Modes(DumpMode views, DumpMode routines)
    {

        static final Modes SIGNATURES = new Modes(DumpMode.SIGNATURES, DumpMode.SIGNATURES);
        static final Modes FULL = new Modes(DumpMode.FULL, DumpMode.FULL);
        static final Modes NO_VIEWS = new Modes(DumpMode.NONE, DumpMode.SIGNATURES);
        static final Modes NO_ROUTINES = new Modes(DumpMode.SIGNATURES, DumpMode.NONE);

        /** Each mode of views and each of routines. */
        static List<Modes> all()
        {
            return List.of(SIGNATURES, FULL, NO_VIEWS, NO_ROUTINES);
        }

        /** Whether jOOQ puts the selects of views into the generated code. */
        boolean viewSources()
        {
            return views != DumpMode.SIGNATURES;
        }

        boolean hasRoutines()
        {
            return routines != DumpMode.NONE;
        }
    }

    @BeforeAll
    void startTheDatabaseWithTheFixtures(@TempDir Path liveDir) throws Exception
    {
        container = testcontainers.create(DockerImageName.parse(image()));
        container.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
        container.withLabel("purpose", "jooq-schema-snapshot-drift-suite");
        for (String file : List.of("tiny.control", "tiny--1.0.sql")) {
            container.withCopyToContainer(Transferable.of(resource("/extension/" + file)), "/usr/share/postgresql/" + image().replaceFirst("postgres:(\\d+).*", "$1") + "/extension/" + file);
        }
        container.start();
        for (String fixture : fixtures()) {
            load(fixture, sql(fixture));
            for (Modes modes : Modes.all()) {
                String excludes = modes.views() == DumpMode.NONE ? viewNames(fixture) : null;
                live.computeIfAbsent(fixture, f -> new HashMap<>())
                    .put(modes, generateFromLiveDatabase(fixture, modes, schemas(fixture), excludes, liveDir.resolve(fixture).resolve(modes.views().id() + "-" + modes.routines().id())));
            }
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

    @Test
    void anImageWithTheDataInItStarts() throws Exception
    {
        ImageFromDockerfile baked = new ImageFromDockerfile().withDockerfileFromBuilder(builder -> builder.from(image())
            .env(Map.of("PGDATA", "/var/lib/baked", "POSTGRES_USER", "test", "POSTGRES_PASSWORD", "test", "POSTGRES_DB", "test"))
            .run("echo 'CREATE TABLE baked (id int)' > /docker-entrypoint-initdb.d/baked.sql && docker-ensure-initdb.sh").build());
        try (JdbcDatabaseContainer<?> bakedContainer = testcontainers.create(DockerImageName.parse(baked.get()))) {
            bakedContainer.withStartupTimeout(Duration.ofSeconds(30));
            bakedContainer.start();
            try (Connection connection = testcontainers.privilegedConnection(bakedContainer)) {
                assertThat(dialect.dumper().dump(connection, DumpOptions.defaults())).contains("CREATE TABLE public.baked");
            }
        }
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void everyCaseOfTheFixtureShowsInTheJavaGeneratedFromTheLiveDatabase(String fixture) throws Exception
    {
        Path java = live(fixture, Modes.FULL).java().resolve("com/example/jooq");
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

    /**
     * Without routines, a dump does not hold the comment of a function, which jOOQ generates for a table or sequence of the same name without one. Without
     * views, the drift check leaves out a function with the name of a view, also of an extension's, and the dump holds it.
     */
    Stream<Arguments> fixturesAndModes()
    {
        return fixtures().stream().flatMap(fixture -> Modes.all().stream().filter(modes -> modes.hasRoutines() || !fixture.equals("routine-comments"))
            .filter(modes -> modes.views() != DumpMode.NONE || !fixture.equals("extension-names")).map(modes -> arguments(fixture, modes)));
    }

    @ParameterizedTest
    @MethodSource("fixturesAndModes")
    void jooqReadsTheDumpAsItReadsTheLiveDatabase(String fixture, Modes modes) throws Exception
    {
        assertThat(differences(fixture, modes, dump(fixture, modes))).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void aSecondDumpIsTheSame(String fixture) throws Exception
    {
        String signatures = dump(fixture, Modes.SIGNATURES);
        String full = dump(fixture, Modes.FULL);

        assertThat(dump(fixture, Modes.SIGNATURES)).isEqualTo(signatures);
        assertThat(dump(fixture, Modes.FULL)).isEqualTo(full);
        // The OIDs of the objects are other ones here.
        load(fixture + "-again", sql(fixture));
        assertThat(dump(fixture + "-again", options(fixture, Modes.SIGNATURES).build())).isEqualTo(signatures);
        assertThat(dump(fixture + "-again", options(fixture, Modes.FULL).build())).isEqualTo(full);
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
            arguments("types", "-- @array-type app.odd _odd_1\n", ""),
            arguments("routines", "CREATE FUNCTION app.scalar(a integer, b text)", "CREATE FUNCTION app.scalar(a bigint, b text)"),
            arguments("routines", "CREATE FUNCTION app.scalar(a integer, b text) RETURNS numeric", "CREATE FUNCTION app.scalar(a integer, b text) RETURNS text"),
            arguments("routines", "app.out_between(a integer, OUT b integer, c integer)", "app.out_between(a integer, b integer, OUT c integer)"),
            arguments("routines", "a integer DEFAULT 5,", "a integer DEFAULT 6,"),
            arguments("routines", "RETURNS SETOF bigint", "RETURNS bigint"),
            arguments("routines", "RETURNS SETOF app.customer_view ", "RETURNS SETOF app.customer "),
            arguments("routines", "  number elsewhere.number,\n  matrix integer[][]", "  number elsewhere.number,\n  matrix integer"),
            arguments("routines", "-- @overload 2\nCREATE FUNCTION app.over(a text)", "-- @overload 8\nCREATE FUNCTION app.over(a text)"),
            arguments("routines", "-- @overload 1\nCREATE FUNCTION app.mixed() RETURNS trigger", "-- @overload 8\nCREATE FUNCTION app.mixed() RETURNS trigger"),
            arguments("routines", "-- @returns numeric\nCREATE AGGREGATE app.average(", "-- @returns text\nCREATE AGGREGATE app.average("),
            arguments("routines", "SUBTYPE = double precision", "SUBTYPE = integer"),
            arguments("routines", "MULTIRANGE_TYPE_NAME = app_reporting.reported_multi", "MULTIRANGE_TYPE_NAME = app_reporting.reported_multi_2"),
            arguments("routines", "CREATE PROCEDURE app.run()", "CREATE FUNCTION app.run() RETURNS void"),
            arguments("routine-comments", "'of the other function'", "'of no function'"),
            arguments("views", "SET DEFAULT 'paid'::app.state", "SET DEFAULT 'new'::app.state"),
            arguments("views", "'a column of a materialized view'", "'a column'"),
            arguments("views", "CREATE INDEX stored_name ON app.stored USING btree (name DESC, id)", "CREATE INDEX stored_name ON app.stored USING btree (name, id)"),
            arguments("views", "CREATE MATERIALIZED VIEW app_reporting.stored_rows AS", "CREATE VIEW app_reporting.stored_rows AS"));
    }

    @ParameterizedTest
    @MethodSource("edits")
    void anEditedDumpDiffersFromTheLiveDatabase(String fixture, String text, String replacement) throws Exception
    {
        String dump = dump(fixture, Modes.SIGNATURES);
        assertThat(dump).contains(text);

        assertThat(differences(fixture, Modes.SIGNATURES, dump.replace(text, replacement))).isNotEmpty();
    }

    /** Edits of the dumps with full views. The reader would refuse the second one in a dump with a placeholder, which has the column too. */
    static Stream<Arguments> editsOfFullViews()
    {
        return Stream.of(
            arguments("views", "WHERE (r_1.n < 5)", "WHERE (r_1.n < 6)"),
            arguments("columns", "-- @column c time(3) without time zone\n", "-- @column c time(4) without time zone\n"));
    }

    @ParameterizedTest
    @MethodSource("editsOfFullViews")
    void anEditedDumpOfFullViewsDiffersFromTheLiveDatabase(String fixture, String text, String replacement) throws Exception
    {
        String dump = dump(fixture, Modes.FULL);
        assertThat(dump).contains(text);

        assertThat(differences(fixture, Modes.FULL, dump.replace(text, replacement))).isNotEmpty();
    }

    @Test
    void noPlaceholderReachesTheGeneratedCode() throws Exception
    {
        Generated generated = generateFromSnapshot(dump("views", Modes.SIGNATURES), schemas("views"), new Modes(DumpMode.FULL, DumpMode.SIGNATURES), UnaryOperator.identity());

        try (Stream<Path> files = Files.walk(generated.java())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(Files.readString(file)).doesNotContain("body not dumped", "NULL::", "WHERE false");
            }
        }
        assertThat(generated.model().getViews()).allSatisfy(view -> assertThat(view.getViewDefinition()).isNullOrEmpty());
    }

    @Test
    void aPlaceholderLoadsAndHasNoRows() throws Exception
    {
        try (Connection connection = connection("columns"); Statement statement = connection.createStatement()) {
            List<SnapshotStatement> views = dialect.reader().statements("schema.sql", dump("columns", Modes.SIGNATURES)).stream()
                .filter(view -> dialectViews(connection, "columns").contains(view.qualifiedName())).toList();
            assertThat(views).hasSizeGreaterThan(10);
            connection.setAutoCommit(false);
            for (SnapshotStatement view : views) {
                statement.execute("DROP " + (view.text().contains("CREATE MATERIALIZED VIEW") ? "MATERIALIZED VIEW " : "VIEW ") + view.qualifiedName());
                statement.execute(view.text());
                try (ResultSet rows = statement.executeQuery("SELECT * FROM " + view.qualifiedName())) {
                    assertThat(rows.next()).isFalse();
                }
            }
            connection.rollback();
        }
    }

    @Test
    void aDumpWithoutColumnHeadersHoldsNoColumnTypes() throws Exception
    {
        DumpOptions options = DumpOptions.builder().schemas(schemas("views")).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build();
        Path snapshot = dir.resolve("never.sql");
        Files.writeString(snapshot, dump("views", options));

        assertThat(Files.readString(snapshot)).contains("CREATE VIEW app.plain AS").doesNotContain(ViewColumnHeader.MARKER);
        assertThatThrownBy(() -> dialect.reader().read(List.of(snapshot))).isInstanceOf(PostgresDdlException.class).hasMessageContaining("the columns of the view app.View; 'x' \"y\" are unknown")
            .hasMessageContaining(ViewColumnHeader.MARKER.strip());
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
                Generated again = generateFromLiveDatabase("types", Modes.SIGNATURES, schemas("types"), null, Files.createTempDirectory(dir, "live"));

                assertThat(SourceTreeDiff.compare(again.java(), live("types", Modes.SIGNATURES).java())).isEmpty();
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
        Generated fromLive = generateFromLiveDatabase("constraints", Modes.SIGNATURES, schemas, null, Files.createTempDirectory(dir, "live"));

        assertThat(differences(fromLive, Modes.SIGNATURES, schemas, dump("constraints", Modes.SIGNATURES))).isEmpty();
    }

    private String assertExcluded(String fixture, String excludes) throws Exception
    {
        String dump = dump(fixture, options(fixture, Modes.SIGNATURES).excludes(excludes).build());
        Generated fromLive = generateFromLiveDatabase(fixture, Modes.SIGNATURES, schemas(fixture), excludes, Files.createTempDirectory(dir, "live"));
        assertThat(differences(fromLive, Modes.SIGNATURES, schemas(fixture), dump)).isEmpty();
        return dump;
    }

    @Test
    void theObjectNamesAreTheObjectsOfAFullDump() throws Exception
    {
        for (String fixture : fixtures()) {
            List<String> schemas = schemas(fixture);
            try (Connection connection = connection(fixture)) {
                List<String> dumped = dialect.reader().statements("schema.sql", dump(fixture, withExtensions(fixture, Modes.FULL))).stream()
                    .filter(statement -> statement.schema() != null && schemas.contains(statement.schema())).map(SnapshotStatement::qualifiedName)
                    // The names of routines have the types of their arguments.
                    .map(name -> name.replaceFirst("\\([^()]*\\)$", "")).toList();

                assertThat(dialect.objectNames(connection, schemas)).containsExactlyElementsOf(new TreeSet<>(dumped));
            }
        }
    }

    @Test
    void theViewNamesAreTheObjectsThatADumpWithoutViewsDoesNotHold() throws Exception
    {
        TreeSet<String> views = new TreeSet<>();
        dialect.reader().statements("schema.sql", dump("columns", Modes.FULL)).forEach(statement -> views.add(statement.qualifiedName()));
        dialect.reader().statements("schema.sql", dump("columns", Modes.NO_VIEWS)).forEach(statement -> views.remove(statement.qualifiedName()));

        try (Connection connection = connection("columns")) {
            assertThat(dialect.viewNames(connection, schemas("columns"))).hasSizeGreaterThan(10).containsExactlyElementsOf(views);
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

    /** Every configuration has jOOQ read no routines when a dump holds none, so no comparison would see one that does. */
    @Test
    void aDumpWithoutRoutinesHoldsNone() throws Exception
    {
        for (String fixture : fixtures()) {
            assertThat(dump(fixture, Modes.NO_ROUTINES)).doesNotContain("FUNCTION", "PROCEDURE", "AGGREGATE", "AS RANGE", "@overload", "@not-generated\nCREATE TABLE");
        }
        assertThat(dump("routines", Modes.SIGNATURES)).contains("CREATE FUNCTION", "CREATE PROCEDURE", "CREATE AGGREGATE", "AS RANGE", "@overload", "@not-generated\nCREATE TABLE");
    }

    @Test
    void aPatternLeavesOutEveryOverloadOfARoutine() throws Exception
    {
        String dump = assertExcluded("routines", "app\\.(over|over_rows|customers|span|reported|customer_view|state)");

        assertThat(dump).contains("CREATE FUNCTION app_reporting.over(", "-- @not-generated\nCREATE VIEW app.customer_view", "-- @not-generated\nCREATE TYPE app.reported AS RANGE")
            .doesNotContain("app.over(", "app.over_rows(", "app.customers(", "CREATE FUNCTION app.span(");
        assertExcluded("routines", "app\\.(spans|address|customer)|app_reporting\\.ids_multirange");
        assertExcluded("routines", "app_reporting\\.(ids|over)|app\\.(mixed|reported_multi)");
    }

    static Stream<Modes> modes()
    {
        return Modes.all().stream();
    }

    @ParameterizedTest
    @MethodSource("modes")
    void jooqReadsTheObjectsOfExtensionsWhenTheOptionSaysSo(Modes modes) throws Exception
    {
        String excludes = modes.views() == DumpMode.NONE ? viewNames("extensions") : null;
        Generated fromLive = generateFromLiveDatabase("extensions", modes, schemas("extensions"), Files.createTempDirectory(dir, "live"),
            database -> database.withExcludes(excludes).withProperties(new Property().withKey("postgres.extensionObjects").withValue("true")));

        assertThat(differences(fromLive, modes, schemas("extensions"), dump("extensions", withExtensions("extensions", modes)))).isEmpty();
        assertThat(SourceTreeDiff.compare(fromLive.java(), live("extensions", modes).java())).isNotEmpty();
    }

    @Test
    void theObjectsOfExtensionsAreLeftOutByDefault() throws Exception
    {
        String dump = dump("extensions", Modes.FULL);

        assertThat(dump("extensions", options("extensions", Modes.FULL).dialectOption("postgres.extensionObjects", "false").build())).isEqualTo(dump);
        assertThat(dump).doesNotContain("show_trgm", "CREATE TABLE app.tiny_table (", "CREATE SEQUENCE app.tiny_", "CREATE TYPE app.tiny_state", "AS RANGE")
            .contains("-- @not-generated\nCREATE DOMAIN app.tiny_amount", "-- @not-generated\nCREATE TABLE app.tiny_rowtype", "-- @not-generated\nCREATE TYPE app.tiny_pair");
        assertThatThrownBy(() -> dump("extensions", options("extensions", Modes.FULL).dialectOption("postgres.extensionObjects", "yes").build()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("either true or false");
        assertThatThrownBy(() -> generateFromLiveDatabase("extensions", Modes.FULL, schemas("extensions"), Files.createTempDirectory(dir, "live"),
            database -> database.withProperties(new Property().withKey("postgres.extensionObjects").withValue("yes")))).hasStackTraceContaining("either true or false");
    }

    @Test
    void onlyADatabaseWithAnExtensionNeedsThePrivateFieldOfJooq() throws Exception
    {
        UnaryOperator<Database> renamed = database -> database.withName(RenamedFieldLiveDatabase.class.getName());

        Generated routines = generateFromLiveDatabase("routines", Modes.SIGNATURES, schemas("routines"), Files.createTempDirectory(dir, "live"), renamed);
        assertThat(SourceTreeDiff.compare(routines.java(), live("routines", Modes.SIGNATURES).java())).isEmpty();
        assertThatThrownBy(() -> generateFromLiveDatabase("extensions", Modes.SIGNATURES, schemas("extensions"), Files.createTempDirectory(dir, "live"), renamed))
            .hasStackTraceContaining("no OID in the field renamed of org.jooq.meta.postgres.Postgres");
    }

    /** jOOQ numbers the overloads again without the functions that return rows. The numbers of the extension's scalar overloads still count. */
    @Test
    void overloadsOfAnExtensionCountAlsoWithoutFunctionsThatReturnRows() throws Exception
    {
        UnaryOperator<Database> settings = database -> database.withTableValuedFunctionsAsRoutines(false);
        Generated fromLive = generateFromLiveDatabase("extensions", Modes.FULL, schemas("extensions"), Files.createTempDirectory(dir, "live"), settings);

        assertThat(differences(fromLive, generateFromSnapshot(dump("extensions", Modes.FULL), schemas("extensions"), Modes.FULL, settings), Modes.FULL)).isEmpty();
    }

    private static DumpOptions withExtensions(String fixture, Modes modes) throws IOException
    {
        return options(fixture, modes).dialectOption("postgres.extensionObjects", "true").build();
    }

    /** Nothing this class changes about jOOQ's own one shows in the generated code, but for what jOOQ reads in no order. */
    @Test
    void theLiveDatabaseClassGeneratesWhatJooqsOwnDoes() throws Exception
    {
        Generated fromJooq = generateFromLiveDatabase("routines", Modes.SIGNATURES, schemas("routines"), Files.createTempDirectory(dir, "live"),
            database -> database.withName(PostgresDatabase.class.getName()));

        assertThat(SourceTreeDiff.compare(fromJooq.java(), live("routines", Modes.SIGNATURES).java())).isEmpty();
    }

    @Test
    void aRoleWithoutPrivilegesDumpsEverything() throws Exception
    {
        try (Connection connection = connection("routines"); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("CREATE ROLE nobody");
            statement.execute("SET LOCAL ROLE nobody");
            assertThat(dialect.dumper().dump(connection, options("routines", Modes.FULL).build())).isEqualTo(dump("routines", Modes.FULL));
            connection.rollback();
        }
    }

    /** Settings of jOOQ that leave routines out or take more of them in, which numbers the others of the name differently. */
    static Stream<Arguments> settings()
    {
        return Stream.of(
            arguments("trigger functions", (UnaryOperator<Database>) database -> database.withIncludeTriggerRoutines(true)),
            arguments("functions that return rows as tables only", (UnaryOperator<Database>) database -> database.withTableValuedFunctionsAsRoutines(false)),
            arguments("functions that return rows as routines only", (UnaryOperator<Database>) database -> database.withTableValuedFunctionsAsTables(false)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("settings")
    void jooqsSettingsForRoutinesChangeBothSidesAlike(String name, UnaryOperator<Database> settings) throws Exception
    {
        Generated fromLive = generateFromLiveDatabase("routines", Modes.FULL, schemas("routines"), Files.createTempDirectory(dir, "live"), settings);
        Generated fromSnapshot = generateFromSnapshot(dump("routines", Modes.FULL), schemas("routines"), Modes.FULL, settings);

        assertThat(differences(fromLive, fromSnapshot, Modes.FULL)).isEmpty();
        assertThat(SourceTreeDiff.compare(fromLive.java(), live("routines", Modes.FULL).java())).isNotEmpty();
    }

    /** jOOQ sorts the OIDs of routines as text, where 100000 comes before 99999. */
    @Test
    void overloadsAreNumberedAsJooqNumbersThem() throws Exception
    {
        load("overloads", "CREATE SCHEMA app; CREATE SCHEMA app_reporting; CREATE FUNCTION app.over(a int) RETURNS int LANGUAGE sql AS 'SELECT 1'");
        try (Connection connection = connection("overloads"); Statement statement = connection.createStatement()) {
            statement.execute("DO $$ BEGIN WHILE pg_nextoid('pg_proc', 'oid', 'pg_proc_oid_index')::int8 < 100000 LOOP END LOOP; END $$");
            statement.execute("CREATE FUNCTION app.over(b text) RETURNS text LANGUAGE sql AS 'SELECT 1::text'");
        }
        String dump = dump("overloads", DumpOptions.builder().schemas(SCHEMAS).build());
        Generated fromLive = generateFromLiveDatabase("overloads", Modes.SIGNATURES, SCHEMAS, (String) null, Files.createTempDirectory(dir, "live"));

        assertThat(Files.readString(fromLive.java().resolve("com/example/jooq/app/routines/Over1.java"))).contains("\"b\"");
        assertThat(dump).contains("-- @overload 2\nCREATE FUNCTION app.over(a integer)");
        assertThat(differences(fromLive, Modes.SIGNATURES, SCHEMAS, dump)).isEmpty();
    }

    @Test
    void aRoutineWithoutItsBodyLoadsAndFailsWhenItIsCalled() throws Exception
    {
        try (Connection connection = connection("routines"); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            // The placeholder of a window function is none.
            statement.execute("DROP FUNCTION app.win()");
            replaceRoutines(statement, dump("routines", Modes.SIGNATURES));
            for (String call : List.of("SELECT app.scalar(1, 'x')", "SELECT app.nothing()", "SELECT * FROM app.rows(1)", "SELECT app.any_text(1)", "SELECT * FROM app.shared_name(1)", "CALL app.run()",
                "SELECT app.shared_name(NULL)", "SELECT app.win()")) {
                Savepoint savepoint = connection.setSavepoint();
                assertThatThrownBy(() -> statement.execute(call)).as(call).isInstanceOf(SQLException.class).hasMessageMatching("(?s).*(body not dumped|cannot accept a value of type any|is not a window function).*");
                connection.rollback(savepoint);
            }
            connection.rollback();
        }
    }

    /** A statement that loads, and leaves every routine as it was, is all of the routine's statement. */
    @Test
    void aDumpWithTheBodiesOfRoutinesHoldsAllOfThem() throws Exception
    {
        try (Connection connection = scriptConnection("routines"); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            String dump = dump("routines", Modes.FULL);
            List<String> before = definitions(statement);
            statement.execute("SET LOCAL check_function_bodies = off");
            assertThat(replaceRoutines(statement, dump)).isEqualTo(before.size()).isGreaterThan(80);

            assertThat(definitions(statement)).isEqualTo(before);
            assertThat(dump).contains("/*$body2$*/\nBEGIN ATOMIC");
            connection.rollback();
        }
    }

    private static List<String> definitions(Statement statement) throws SQLException
    {
        List<String> definitions = new ArrayList<>();
        try (ResultSet rows = statement.executeQuery("""
            SELECT pg_get_functiondef(p.oid)
            FROM pg_proc p
            JOIN pg_language l ON l.oid = p.prolang
            WHERE p.pronamespace IN ('app'::regnamespace, 'app_reporting'::regnamespace) AND p.prokind <> 'a'
                AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.objid = p.oid AND d.refclassid = 'pg_type'::regclass AND d.deptype = 'i')
            ORDER BY p.oid
            """)) {
            while (rows.next()) {
                definitions.add(rows.getString(1).replace("\r\n", "\n"));
            }
        }
        return definitions;
    }

    /** Creates the functions and procedures of the dump again, and returns how many there are. */
    private int replaceRoutines(Statement statement, String dump) throws SQLException
    {
        int replaced = 0;
        for (SnapshotStatement routine : dialect.reader().statements("schema.sql", dump)) {
            Matcher create = Pattern.compile("^CREATE (?=FUNCTION |PROCEDURE )", Pattern.MULTILINE).matcher(routine.text());
            if (create.find() && routine.text().substring(0, create.start()).lines().allMatch(line -> line.startsWith("-- "))) {
                statement.execute(create.replaceFirst("CREATE OR REPLACE "));
                replaced++;
            }
        }
        return replaced;
    }

    /** The differences between what jOOQ generates from the dump and from the fixture's live database. */
    private List<String> differences(String fixture, Modes modes, String dump) throws Exception
    {
        return differences(live(fixture, modes), modes, schemas(fixture), dump);
    }

    private List<String> differences(Generated fromLive, Modes modes, List<String> schemas, String dump) throws Exception
    {
        return differences(fromLive, generateFromSnapshot(dump, schemas, modes, UnaryOperator.identity()), modes);
    }

    private static List<String> differences(Generated fromLive, Generated fromSnapshot, Modes modes) throws Exception
    {
        if (!modes.viewSources()) {
            // As verifyJooqSnapshot compares views whose selects the dump does not hold.
            fromSnapshot.model().getViews().clear();
            fromLive.model().getViews().clear();
        }
        List<String> differences = new ArrayList<>(SourceTreeDiff.compare(fromSnapshot.java(), fromLive.java()));
        ModelDiff.compare(fromSnapshot.model(), fromLive.model()).differentParts().forEach(part -> differences.add("model of " + part));
        return differences;
    }

    /** @param settings sets what jOOQ's configuration has besides what the suite sets */
    private Generated generateFromSnapshot(String dump, List<String> schemas, Modes modes, UnaryOperator<Database> settings) throws Exception
    {
        Path snapshot = Files.createTempDirectory(dir, "snapshot").resolve("schema.sql");
        Files.writeString(snapshot, dump);
        return generate(() -> settings.apply(new Database().withName(dialect.snapshotDatabaseClass()).withProperties(new Property().withKey("scripts").withValue(snapshot.toString()))),
            null, schemas, modes, snapshot.resolveSibling("out"));
    }

    private Generated generateFromLiveDatabase(String name, Modes modes, List<String> schemas, String excludes, Path target) throws Exception
    {
        return generateFromLiveDatabase(name, modes, schemas, target, database -> database.withExcludes(excludes));
    }

    private Generated generateFromLiveDatabase(String name, Modes modes, List<String> schemas, Path target, UnaryOperator<Database> settings) throws Exception
    {
        Jdbc jdbc = new Jdbc().withDriver(dialect.jdbcDriverClass()).withUrl(url(name)).withUser(container.getUsername()).withPassword(container.getPassword());
        Generated generated = generate(() -> settings.apply(new Database().withName(dialect.liveDatabaseClass())), jdbc, schemas, modes, target);
        try (Connection connection = connection(name)) {
            dialect.completeLiveModel(generated.model(), connection);
        }
        return generated;
    }

    /**
     * Runs jOOQ's JavaGenerator and XMLGenerator as a dump in the modes has them run.
     *
     * @param database gives a new configuration each time, since jOOQ changes the one it runs with
     */
    private static Generated generate(Supplier<Database> database, Jdbc jdbc, List<String> schemas, Modes modes, Path target) throws Exception
    {
        Path java = target.resolve("java");
        GenerationTool.generate(configuration(database.get(), jdbc, schemas, modes, new Generator()
            .withGenerate(new Generate().withGeneratedAnnotation(false).withPojos(true).withDaos(true).withSourcesOnViews(modes.viewSources()))
            .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(java.toString()))));
        Path xml = target.resolve("xml");
        GenerationTool.generate(configuration(database.get(), jdbc, schemas, modes, new Generator()
            .withName(XMLGenerator.class.getName())
            .withTarget(new Target().withPackageName("snapshot").withDirectory(xml.toString()))));
        try (Stream<Path> files = Files.walk(xml)) {
            Path export = files.filter(file -> file.toString().endsWith(".xml")).findFirst().orElseThrow();
            return new Generated(java, MiniJAXB.unmarshal(Files.readString(export), InformationSchema.class));
        }
    }

    private static Configuration configuration(Database database, Jdbc jdbc, List<String> schemas, Modes modes, Generator generator)
    {
        if (!modes.hasRoutines()) {
            database.withIncludeRoutines(false).withTableValuedFunctionsAsTables(false);
        }
        return new Configuration()
            .withLogging(Logging.WARN)
            .withOnError(OnError.FAIL)
            .withJdbc(jdbc)
            .withGenerator(generator.withDatabase(database
                .withIncludes(".*")
                .withSchemata(schemas.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList())));
    }

    /** The views of the fixture as a pattern for jOOQ, which would ignore the case of one without the flag. */
    private String viewNames(String fixture) throws Exception
    {
        try (Connection connection = connection(fixture)) {
            return dialectViews(connection, fixture).stream().map(name -> "(?-i:" + Pattern.quote(name) + ")").collect(Collectors.joining("|"));
        }
    }

    private SortedSet<String> dialectViews(Connection connection, String fixture)
    {
        try {
            return dialect.viewNames(connection, schemas(fixture));
        } catch (SQLException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DumpOptions.Builder options(String fixture, Modes modes) throws IOException
    {
        return DumpOptions.builder().schemas(schemas(fixture)).routines(modes.routines()).views(modes.views());
    }

    private String dump(String fixture, Modes modes) throws Exception
    {
        return dump(fixture, options(fixture, modes).build());
    }

    private String dump(String database, DumpOptions options) throws Exception
    {
        try (Connection connection = connection(database)) {
            return dialect.dumper().dump(connection, options);
        }
    }

    private Generated live(String fixture, Modes modes)
    {
        return Objects.requireNonNull(live.get(fixture).get(modes), fixture);
    }

    private static List<String> schemas(String fixture) throws IOException
    {
        Matcher schemas = FIXTURE_SCHEMAS.matcher(sql(fixture));
        return schemas.find() ? List.of(schemas.group(1).split(", ")) : SCHEMAS;
    }

    private static String sql(String fixture) throws IOException
    {
        return resource("/fixture/" + fixture + ".sql");
    }

    private static String resource(String path) throws IOException
    {
        try (InputStream in = PostgresDriftSuite.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void load(String database, String sql) throws Exception
    {
        try (Connection connection = testcontainers.privilegedConnection(container); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE \"" + database + "\"");
        }
        try (Connection connection = scriptConnection(database); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** A connection that sends a text as it is. The driver otherwise splits it at each {@code ;}, also in the body of a function in SQL. */
    private Connection scriptConnection(String database) throws SQLException
    {
        return DriverManager.getConnection(url(database) + "&preferQueryMode=simple", container.getUsername(), container.getPassword());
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
