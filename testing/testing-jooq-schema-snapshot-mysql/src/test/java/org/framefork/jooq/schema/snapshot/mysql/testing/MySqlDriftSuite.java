package org.framefork.jooq.schema.snapshot.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.check.ModelDiff;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.framefork.jooq.schema.snapshot.mysql.MySqlDdlException;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSchemaDumper;
import org.framefork.jooq.schema.snapshot.mysql.MySqlTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainersLookup;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.ForcedType;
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
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The drift check as the library's own regression test: for one MySQL image, the fixture schema is dumped, read back and generated from, and every
 * result must equal what jOOQ reads from the live database. A subclass per image runs it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class MySqlDriftSuite
{

    private static final List<String> SCHEMAS = List.of("app", "app_reporting");

    private final SnapshotDialect dialect = SnapshotDialects.find("mysql");
    private final DialectTestcontainers testcontainers = DialectTestcontainersLookup.find("mysql");

    private JdbcDatabaseContainer<?> container;
    private InformationSchema liveModel;

    @TempDir
    Path dir;

    /** The image to test, pinned to a patch version. */
    abstract String image();

    @BeforeAll
    void startTheDatabaseWithTheFixture(@TempDir Path liveDir) throws Exception
    {
        container = testcontainers.create(DockerImageName.parse(image()));
        container.withDatabaseName("app");
        container.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
        container.withLabel("purpose", "jooq-schema-snapshot-drift-suite");
        container.start();
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `app_reporting`");
            String fixture = new String(getClass().getResourceAsStream("/fixture/schema.sql").readAllBytes(), StandardCharsets.UTF_8);
            for (String sql : fixture.split(";\n")) {
                String withoutComments = sql.lines().filter(line -> !line.startsWith("--")).reduce("", (a, b) -> a + "\n" + b).strip();
                if (!withoutComments.isEmpty()) {
                    statement.execute(withoutComments);
                }
            }
        }
        liveModel = liveModel(liveDir);
    }

    @AfterAll
    void stopTheDatabase()
    {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void theTestcontainersFactoryIsFoundForTheDialect()
    {
        assertThat(testcontainers).isInstanceOf(MySqlTestcontainers.class);
        assertThat(testcontainers.defaultImage()).isEqualTo("mysql:8.4");
    }

    @Test
    void theReadersModelOfTheDumpEqualsJooqsModelOfTheLiveDatabase() throws Exception
    {
        for (ViewColumnHeader.Mode mode : List.of(ViewColumnHeader.Mode.ALWAYS, ViewColumnHeader.Mode.WHEN_NEEDED)) {
            Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(mode).build(), "schema-" + mode.id() + ".sql");

            assertModelsEqual(snapshot);
        }
    }

    @Test
    void strippingTheTableOptionsDoesNotChangeTheReadersModel() throws Exception
    {
        Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).dialectOption(MySqlSchemaDumper.STRIP_TABLE_OPTIONS, "true").build(), "stripped.sql");

        assertThat(Files.readString(snapshot)).doesNotContain("ENGINE=", "DEFAULT CHARSET=", "COLLATE=utf8mb4_0900_ai_ci").contains("COLLATE utf8mb4_bin");
        assertModelsEqual(snapshot);
    }

    @Test
    void theJavaGeneratedFromTheSnapshotEqualsTheJavaGeneratedFromTheLiveDatabase() throws Exception
    {
        Path fromLive = dir.resolve("java/live");
        GenerationTool.generate(javaConfiguration(new Database().withName(dialect.liveDatabaseClass()), jdbc(), fromLive));
        try (Stream<Path> files = Files.walk(fromLive)) {
            assertThat(files.filter(Files::isRegularFile).map(file -> fromLive.relativize(file).toString().replace('\\', '/'))).contains(
                "com/example/jooq/app/enums/OrdersStatus.java", "com/example/jooq/app/tables/ItemLines.java", "com/example/jooq/app/tables/OrderTotals.java",
                "com/example/jooq/app_reporting/tables/DailySales.java", "com/example/jooq/app_reporting/tables/MonthlySales.java");
        }
        // jOOQ generates the comments with their leading and trailing spaces, so the reader keeps them, and the live model of the drift check gets
        // back the spaces that reading XMLGenerator's XML trims.
        assertThat(Files.readString(fromLive.resolve("com/example/jooq/app/tables/OrderItems.java"))).contains("\" one row per order line \"", "\"stock keeping unit \"");
        assertThat(Files.readString(fromLive.resolve("com/example/jooq/app/tables/ItemLines.java"))).contains("\"stock keeping unit \"");

        // With every view typed by its header, and with the plain projections typed by the reader from their tables.
        for (ViewColumnHeader.Mode mode : List.of(ViewColumnHeader.Mode.ALWAYS, ViewColumnHeader.Mode.WHEN_NEEDED)) {
            Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(mode).build(), "java-" + mode.id() + ".sql");
            Path fromSnapshot = dir.resolve("java/reader-" + mode.id());

            // The snapshot side as a user of jOOQ's own codegen plugins configures it: the class name and the scripts property, no JDBC.
            GenerationTool.generate(javaConfiguration(new Database().withName(dialect.snapshotDatabaseClass())
                .withProperties(new Property().withKey("scripts").withValue(snapshot.toString())), null, fromSnapshot));

            assertThat(SourceTreeDiff.compare(fromSnapshot, fromLive)).as("generated Java that differs between the " + mode.id() + " snapshot and the live database").isEmpty();
        }
    }

    @Test
    void theDumpLoadsIntoAnEmptyServerAndDumpsBackToTheSameBytes() throws Exception
    {
        DumpOptions options = DumpOptions.builder().schemas(SCHEMAS).build();
        Path snapshot = dump(options, "schema.sql");
        String dumped = Files.readString(snapshot);
        List<SnapshotStatement> statements = dialect.reader().statements("schema.sql", dumped);
        assertThat(statements).extracting(SnapshotStatement::qualifiedName).containsExactly(
            "app.customers", "app.events", "app.flyway_schema_history", "app.order_items", "app.orders", "app_reporting.daily_sales", "app_reporting.notes", "app.active_orders", "app.event_names", "app.item_lines", "app.item_prices", "app.order_totals",
            "app_reporting.busy_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");

        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            // The snapshot orders tables by name, not by their foreign keys, so it loads as mysqldump output does: with the checks off.
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            for (String schema : SCHEMAS) {
                statement.execute("DROP DATABASE `" + schema + "`");
                statement.execute("CREATE DATABASE `" + schema + "`");
            }
            for (SnapshotStatement object : statements) {
                String text = object.text().strip();
                statement.execute(text.substring(0, text.length() - 1));
            }
        }

        assertThat(Files.readString(dump(options, "reloaded.sql"))).isEqualTo(dumped);
    }

    @Test
    void theDumpOptionsSelectSchemasAndObjects() throws Exception
    {
        assertThat(objects(DumpOptions.builder().build())).as("the connection's database")
            .containsExactly("app.customers", "app.events", "app.flyway_schema_history", "app.order_items", "app.orders", "app.active_orders", "app.event_names", "app.item_lines", "app.item_prices", "app.order_totals");
        assertThat(objects(DumpOptions.builder().schemas("app_reporting").build())).containsExactly("app_reporting.daily_sales", "app_reporting.notes", "app_reporting.busy_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(objects(DumpOptions.builder().schemas(SCHEMAS).excludes("app\\.flyway_schema_history", "app_reporting\\..*").build()))
            .containsExactly("app.customers", "app.events", "app.order_items", "app.orders", "app.active_orders", "app.event_names", "app.item_lines", "app.item_prices", "app.order_totals");
        assertThat(objects(DumpOptions.builder().schemas(SCHEMAS).includes("app\\.order.*").excludes("app\\.order_totals").build()))
            .containsExactly("app.order_items", "app.orders");
    }

    @Test
    void theObjectNamesAreTheObjectsOfAFullDump() throws Exception
    {
        try (Connection connection = root()) {
            assertThat(dialect.objectNames(connection, SCHEMAS)).containsExactlyElementsOf(new TreeSet<>(objects(DumpOptions.builder().schemas(SCHEMAS).build())));
        }
    }

    @Test
    void theHeaderModesDecideWhichViewsGetAHeader() throws Exception
    {
        assertThat(headedViews(ViewColumnHeader.Mode.ALWAYS)).containsExactly("app.active_orders", "app.event_names", "app.item_lines", "app.item_prices", "app.order_totals", "app_reporting.busy_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(headedViews(ViewColumnHeader.Mode.WHEN_NEEDED)).containsExactly("app.order_totals", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(headedViews(ViewColumnHeader.Mode.NEVER)).isEmpty();

        Path never = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build(), "never.sql");
        assertThatThrownBy(() -> dialect.reader().read(List.of(never)))
            .isInstanceOf(MySqlDdlException.class)
            .hasMessageContaining("the column types of view app.order_totals cannot be inferred")
            .hasMessageContaining(ViewColumnHeader.MARKER);
        // Without the views the reader cannot type, a snapshot without headers reads.
        Path neverWithoutComputedViews = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(ViewColumnHeader.Mode.NEVER).excludes("app\\.order_totals", "app_reporting\\.(monthly_sales|sales_totals)").build(), "never-2.sql");
        assertThat(dialect.reader().read(List.of(neverWithoutComputedViews)).informationSchema().getViews()).hasSize(5);
    }

    private void assertModelsEqual(Path snapshot) throws IOException
    {
        InformationSchema readerModel = dialect.reader().read(List.of(snapshot)).informationSchema();
        ModelDiff diff = ModelDiff.compare(readerModel, liveModel);
        if (!diff.isEmpty()) {
            Path report = dir.resolve("model-" + snapshot.getFileName());
            diff.write(report);
            StringBuilder sides = new StringBuilder();
            for (String part : diff.differentParts()) {
                sides.append("\n--- ").append(part).append(" reader:\n").append(diff.readerXml().get(part)).append("\n--- ").append(part).append(" live:\n").append(diff.liveXml().get(part));
            }
            throw new AssertionError("The reader's model of " + snapshot.getFileName() + " differs from jOOQ's live model in " + diff.differentParts() + sides);
        }
    }

    private List<String> objects(DumpOptions options) throws Exception
    {
        String content;
        try (Connection connection = root()) {
            content = dialect.dumper().dump(connection, options);
        }
        return dialect.reader().statements("schema.sql", content).stream().map(SnapshotStatement::qualifiedName).toList();
    }

    private List<String> headedViews(ViewColumnHeader.Mode mode) throws Exception
    {
        String content;
        try (Connection connection = root()) {
            content = dialect.dumper().dump(connection, DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(mode).build());
        }
        return dialect.reader().statements("schema.sql", content).stream()
            .filter(statement -> statement.text().lines().anyMatch(ViewColumnHeader::isHeaderLine))
            .map(SnapshotStatement::qualifiedName)
            .toList();
    }

    private Path dump(DumpOptions options, String fileName) throws Exception
    {
        Path file = dir.resolve("snapshots").resolve(fileName);
        try (Connection connection = root()) {
            dialect.dumper().dump(connection, options, file);
        }
        return file;
    }

    /** jOOQ's XMLGenerator on the live MySQLDatabase with neutral settings, the ENUM literals put back: the live side of the model comparison. */
    private InformationSchema liveModel(Path target) throws Exception
    {
        GenerationTool.generate(new Configuration()
            .withLogging(Logging.WARN)
            .withOnError(OnError.FAIL)
            .withJdbc(jdbc())
            .withGenerator(new Generator()
                .withName("org.jooq.codegen.XMLGenerator")
                .withDatabase(new Database().withName(dialect.liveDatabaseClass()).withUnsignedTypes(true).withIncludes(".*").withSchemata(schemata()))
                .withTarget(new Target().withPackageName("snapshot").withDirectory(target.toString()))));
        Path xml;
        try (Stream<Path> files = Files.walk(target)) {
            xml = files.filter(file -> file.toString().endsWith(".xml")).findFirst().orElseThrow();
        }
        InformationSchema model = MiniJAXB.unmarshal(Files.readString(xml), InformationSchema.class);
        try (Connection connection = root()) {
            dialect.completeLiveModel(model, connection);
        }
        return model;
    }

    private static Configuration javaConfiguration(Database database, Jdbc jdbc, Path target)
    {
        return new Configuration()
            .withLogging(Logging.WARN)
            .withOnError(OnError.FAIL)
            .withJdbc(jdbc)
            .withGenerator(new Generator()
                .withDatabase(database
                    .withIncludes(".*")
                    .withSchemata(schemata())
                    .withForcedTypes(new ForcedType().withName("BOOLEAN").withIncludeTypes("(?i:tinyint\\(1\\))")))
                .withGenerate(new Generate().withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(target.toString())));
    }

    private static List<SchemaMappingType> schemata()
    {
        return SCHEMAS.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList();
    }

    private Jdbc jdbc()
    {
        return new Jdbc().withDriver(dialect.jdbcDriverClass()).withUrl(container.getJdbcUrl()).withUser("root").withPassword(container.getPassword());
    }

    private Connection root() throws SQLException
    {
        return testcontainers.privilegedConnection(container);
    }
}
