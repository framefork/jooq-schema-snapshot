package org.framefork.jooq.schema.snapshot.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.UntypedView;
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
import org.jooq.util.xml.jaxb.Table;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container.ExecResult;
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

    /** The views whose column types the reader does not get from mysqldump's output, or not as the database reports them. */
    private static final Set<String> NOT_IN_MYSQLDUMP = Set.of("big_orders", "counts", "event_marks", "expensive", "first_ids", "measures", "numbers", "order_labels", "order_totals",
        "site_extremes", "value_rows", "labelled_days", "monthly_sales", "sales_totals");

    final SnapshotDialect dialect = SnapshotDialects.find("mysql");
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
        container = newContainer();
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
            String routines = new String(getClass().getResourceAsStream("/fixture/routines.sql").readAllBytes(), StandardCharsets.UTF_8);
            for (String sql : routines.split("\n//\n")) {
                String withoutComments = sql.lines().dropWhile(line -> line.startsWith("--") || line.isEmpty()).collect(Collectors.joining("\n"));
                if (withoutComments.isEmpty()) {
                    continue;
                }
                // A view resolves an unqualified function in the connection's current database.
                connection.setCatalog(withoutComments.startsWith("CREATE VIEW `app_reporting`") ? "app_reporting" : "app");
                try (Statement inCatalog = connection.createStatement()) {
                    inCatalog.execute(withoutComments);
                }
            }
        }
        extendTheFixture();
        liveModel = liveModel(liveDir, SCHEMAS);
    }

    /** Adds what only this version of MySQL has. */
    void extendTheFixture() throws SQLException
    {
    }

    private JdbcDatabaseContainer<?> newContainer()
    {
        JdbcDatabaseContainer<?> result = testcontainers.create(DockerImageName.parse(image()));
        result.withDatabaseName("app");
        result.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
        result.withLabel("purpose", "jooq-schema-snapshot-drift-suite");
        return result;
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
            Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.FULL).viewColumnHeader(mode).build(), "schema-" + mode.id() + ".sql");

            assertModelsEqual(snapshot);
        }
    }

    @Test
    void theModelDoesNotDependOnWhetherTheDumpHoldsTheBodiesOfRoutines() throws Exception
    {
        assertModelsEqual(dump(DumpOptions.builder().schemas(SCHEMAS).routines(DumpMode.FULL).views(DumpMode.FULL).build(), "full.sql"));
    }

    @Test
    void theModelOfADumpWithoutTheSqlOfViewsEqualsTheLiveOneWithoutIt(@TempDir Path target) throws Exception
    {
        InformationSchema liveWithoutSources = liveModel(target, SCHEMAS);
        liveWithoutSources.getViews().clear();

        Path signatures = dump(DumpOptions.builder().schemas(SCHEMAS).build(), "view-signatures.sql");
        assertThat(Files.readString(signatures)).contains("CREATE VIEW `app`.`order_totals` AS select NULL AS `order_id`, NULL AS `items`, NULL AS `total`, NULL AS `ordered_on` from DUAL where false;\n")
            .doesNotContain("count(", "sum(", "SQL SECURITY DEFINER VIEW");
        assertThat(dialect.reader().statements("schema.sql", Files.readString(signatures)).stream().filter(statement -> statement.text().contains("CREATE VIEW ")))
            .hasSize(20).allMatch(statement -> ViewColumnHeader.isHeaderLine(statement.text()));
        assertModelsEqual(signatures, liveWithoutSources);

        String views = viewNames();
        Path none = dump(DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.NONE).build(), "view-none.sql");
        assertThat(Files.readString(none)).doesNotContain("VIEW");
        assertModelsEqual(none, liveModel(target.resolve("none"), SCHEMAS, views));
    }

    @Test
    void theJavaGeneratedFromADumpWithoutTheSqlOfViewsEqualsTheLiveOneWithoutIt() throws Exception
    {
        Path signatures = dump(DumpOptions.builder().schemas(SCHEMAS).build(), "java-view-signatures.sql");
        Path live = dir.resolve("java/live-signatures");
        Configuration liveConfiguration = javaConfiguration(new Database().withName(dialect.liveDatabaseClass()), jdbc(), live);
        liveConfiguration.getGenerator().getGenerate().setSourcesOnViews(false);
        GenerationTool.generate(liveConfiguration);
        Path reader = dir.resolve("java/reader-signatures");
        Configuration readerConfiguration = javaConfiguration(snapshotDatabase(signatures), null, reader);
        readerConfiguration.getGenerator().getGenerate().setSourcesOnViews(false);
        GenerationTool.generate(readerConfiguration);
        assertThat(SourceTreeDiff.compare(reader, live)).isEmpty();

        // No placeholder reaches a class either when the configuration asks for the SQL of views.
        Path readerWithSources = dir.resolve("java/reader-signatures-sources");
        GenerationTool.generate(javaConfiguration(snapshotDatabase(signatures), null, readerWithSources));
        assertThat(Files.readString(readerWithSources.resolve("com/example/jooq/app/tables/OrderTotals.java"))).doesNotContainIgnoringCase("DUAL", "create view");

        Path none = dump(DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.NONE).build(), "java-view-none.sql");
        Path liveNone = dir.resolve("java/live-none");
        Configuration liveNoneConfiguration = javaConfiguration(new Database().withName(dialect.liveDatabaseClass()), jdbc(), liveNone);
        liveNoneConfiguration.getGenerator().getDatabase().setExcludes(viewNames());
        GenerationTool.generate(liveNoneConfiguration);
        Path readerNone = dir.resolve("java/reader-none");
        GenerationTool.generate(javaConfiguration(snapshotDatabase(none), null, readerNone));
        assertThat(SourceTreeDiff.compare(readerNone, liveNone)).isEmpty();
    }

    /** What the drift check excludes from the live side with the view mode none. */
    private String viewNames() throws SQLException
    {
        try (Connection connection = root()) {
            return dialect.viewNames(connection, SCHEMAS).stream().map(Pattern::quote).collect(Collectors.joining("|"));
        }
    }

    private Database snapshotDatabase(Path snapshot)
    {
        return new Database().withName(dialect.snapshotDatabaseClass()).withProperties(new Property().withKey("scripts").withValue(snapshot.toString()));
    }

    @Test
    void aFloatingPointColumnThatAnExpressionCreatedIsNoDriftAndAChangeOfOneIs(@TempDir Path target) throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `floats`");
            try {
                statement.execute("CREATE TABLE `floats`.`copied` AS SELECT sum(`depth`) AS `a`, ifnull(max(`depth`), 1) AS `b`, 1e3 AS `c`, sum(`height`) AS `d`, max(`width`) AS `e` FROM `app`.`sites`");
                Path snapshot = dump(DumpOptions.builder().schemas("floats").build(), "floats.sql");
                assertModelsEqual(snapshot, liveModel(target.resolve("unchanged"), List.of("floats")));

                InformationSchema readerModel = dialect.reader().read(List.of(snapshot)).informationSchema();
                for (String change : List.of("`a` float", "`a` double(10,2)", "`b` double NOT NULL DEFAULT '0'", "`b` float(7,3) NOT NULL DEFAULT '0'", "`d` double", "`e` float")) {
                    statement.execute("RENAME TABLE `floats`.`copied` TO `floats`.`kept`");
                    statement.execute("CREATE TABLE `floats`.`copied` LIKE `floats`.`kept`");
                    statement.execute("ALTER TABLE `floats`.`copied` MODIFY " + change);
                    InformationSchema changed = liveModel(target.resolve("changed"), List.of("floats"), "kept");
                    assertThat(ModelDiff.compare(readerModel, changed).differentParts()).as(change).containsExactly("floats.copied");
                    statement.execute("DROP TABLE `floats`.`copied`");
                    statement.execute("RENAME TABLE `floats`.`kept` TO `floats`.`copied`");
                }
            } finally {
                statement.execute("DROP DATABASE `floats`");
            }
        }
    }

    @Test
    void theRoutineModeDecidesWhatTheDumpHoldsOfTheRoutines() throws Exception
    {
        String signatures = Files.readString(dump(DumpOptions.builder().schemas(SCHEMAS).build(), "signatures.sql"));
        assertThat(signatures).contains("""
            CREATE PROCEDURE `app`.`close_orders`(
              IN `older_than` datetime(6),
              OUT `closed` int unsigned,
              INOUT `note` varchar(200),
              OUT `state` enum('DONE','FAILED')
            )
                COMMENT ' closes the customer''s "old" orders; */ with \\\\ and ünïcode\\nin two lines '
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The jOOQ schema snapshot holds only the signature of this procedure';
            """, """
            CREATE FUNCTION `app`.`is_open`() RETURNS tinyint(1)
                NO SQL
            RETURN (SELECT 1 UNION ALL SELECT 2);
            """, "  IN `a_vcl` varchar(20) CHARACTER SET latin1 COLLATE latin1_bin,\n", "  IN `a_vc` varchar(50),\n");
        // Every body is a stub.
        assertThat(signatures).doesNotContain("DELIMITER", "BEGIN", "INVOKER", "concat(", "DEFINER=");
        assertThat(signatures.split("The jOOQ schema snapshot holds only the signature of this procedure", -1)).hasSize(8);
        assertThat(signatures.split("RETURN \\(SELECT 1 UNION ALL SELECT 2\\);", -1)).hasSize(13);

        String full = Files.readString(dump(DumpOptions.builder().schemas(SCHEMAS).routines(DumpMode.FULL).build(), "full.sql"));
        assertThat(full).contains("""
                COMMENT ' closes the customer''s "old" orders; */ with \\\\ and ünïcode\\nin two lines '
                MODIFIES SQL DATA
                SQL SECURITY INVOKER
            BEGIN
              -- a comment; with a quote ' and
              -- DELIMITER ;
              DECLARE marker varchar(50) DEFAULT 'x;;';
              IF note IS NULL THEN
                SET note = 'it\\'s $$ // \\\\ ;', marker = _utf8mb4'a''b;
            DELIMITER ;
            ';
              END IF;
              /* a block; comment */
              SET closed = 0, state = 'DONE';
            END
            $3$
            DELIMITER ;
            """, """
            DELIMITER ;;
            CREATE PROCEDURE `app`.`close_order`(
              IN `a` int,
              IN `b` int
            )
            SELECT a
            ;;
            DELIMITER ;
            """);
        assertThat(full).doesNotContain("DEFINER=", "The jOOQ schema snapshot", "UNION ALL");
        assertThat(dialect.reader().statements("full.sql", full)).extracting(SnapshotStatement::qualifiedName)
            .isEqualTo(dialect.reader().statements("signatures.sql", signatures).stream().map(SnapshotStatement::qualifiedName).toList());

        String none = Files.readString(dump(DumpOptions.builder().schemas(SCHEMAS).routines(DumpMode.NONE).build(), "none.sql"));
        assertThat(none).doesNotContain("CREATE FUNCTION", "CREATE PROCEDURE").contains("CREATE TABLE `app`.`orders`", "VIEW `app`.`order_labels`");
    }

    @Test
    void aRoutineOfADatabaseLoadedFromSignaturesFails() throws Exception
    {
        Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).build(), "stubs.sql");
        List<SnapshotStatement> statements = dialect.reader().statements("stubs.sql", Files.readString(snapshot));
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `stubs`");
            try {
                for (SnapshotStatement object : statements) {
                    if (object.text().startsWith("CREATE FUNCTION `app`.") || object.text().startsWith("CREATE PROCEDURE `app`.`recalculate`")) {
                        statement.execute(sql(object).replaceFirst("`app`\\.", "`stubs`."));
                    }
                }
                for (String call : List.of("recalculate(1)", "Order_Label(1)", "orderLabels()", "discount(1, 1)", "is_open()", "total_items()", "origin()", "seen_at()", "settings()", "orders()")) {
                    assertThatThrownBy(() -> statement.executeQuery("SELECT `stubs`." + call)).as(call).isInstanceOf(SQLException.class).hasMessageContaining("Subquery returns more than 1 row");
                }
                assertThatThrownBy(() -> statement.execute("CALL `stubs`.`recalculate`(1, 2)")).isInstanceOf(SQLException.class).hasMessageContaining("only the signature");
            } finally {
                statement.execute("DROP DATABASE `stubs`");
            }
        }
    }

    @Test
    void aRoutineNamesItsCharacterSetsWhenTheDumpedSchemasDifferInTheirDefault() throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `legacy` CHARACTER SET latin1");
            try {
                statement.execute("CREATE FUNCTION `legacy`.`upper_name`(name varchar(20) CHARACTER SET latin1) RETURNS varchar(20) CHARACTER SET latin1 NO SQL RETURN upper(name)");

                // Whatever schema is current when the routines are created, their types come out right.
                assertThat(dialect.dumper().dump(connection, DumpOptions.builder().schemas("app", "legacy").build()))
                    .contains("  `name` varchar(20) CHARACTER SET latin1 COLLATE latin1_swedish_ci\n) RETURNS varchar(20) CHARACTER SET latin1 COLLATE latin1_swedish_ci\n")
                    .contains("  IN `a_vc` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci,\n");
                assertThat(dialect.dumper().dump(connection, DumpOptions.builder().schemas("legacy").build())).contains("  `name` varchar(20)\n) RETURNS varchar(20)\n");
            } finally {
                statement.execute("DROP DATABASE `legacy`");
            }
        }
    }

    @Test
    void aUserWhoMayNotSeeBodiesGetsSignaturesAndAnExplanationInsteadOfAFullDump() throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE USER 'reader'@'%' IDENTIFIED BY 'reader'");
            statement.execute("GRANT SELECT, EXECUTE ON `app`.* TO 'reader'@'%'");
        }
        try (Connection connection = DriverManager.getConnection(container.getJdbcUrl(), "reader", "reader")) {
            DumpOptions.Builder options = DumpOptions.builder().schemas("app");
            assertThat(dialect.dumper().dump(connection, options.build())).contains("CREATE FUNCTION `app`.`is_open`()", "CREATE VIEW `app`.`order_totals` AS select NULL");
            assertThatThrownBy(() -> dialect.dumper().dump(connection, options.routines(DumpMode.FULL).build()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("MySQL does not show this user the body of app.")
                .hasMessageContaining("SHOW_ROUTINE");
        } finally {
            try (Connection connection = root(); Statement statement = connection.createStatement()) {
                statement.execute("DROP USER 'reader'@'%'");
            }
        }
    }

    @Test
    void strippingTheTableOptionsDoesNotChangeTheReadersModel() throws Exception
    {
        Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.FULL).dialectOption(MySqlSchemaDumper.STRIP_TABLE_OPTIONS, "true").build(), "stripped.sql");

        assertThat(Files.readString(snapshot)).doesNotContain("ENGINE=", "DEFAULT CHARSET=utf8mb4", "COLLATE=utf8mb4_0900_ai_ci").contains("COLLATE utf8mb4_bin", "DEFAULT CHARSET=utf16");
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
                "com/example/jooq/app_reporting/tables/DailySales.java", "com/example/jooq/app_reporting/tables/MonthlySales.java",
                "com/example/jooq/app/routines/CloseOrders.java", "com/example/jooq/app/routines/Recalculate_FUNCTION.java", "com/example/jooq/app/routines/Recalculate_PROCEDURE.java",
                "com/example/jooq/app_reporting/routines/Recalculate.java");
        }
        // jOOQ generates the comments with their leading and trailing spaces, so the reader keeps them, and the live model of the drift check gets
        // back the spaces that reading XMLGenerator's XML trims.
        assertThat(Files.readString(fromLive.resolve("com/example/jooq/app/tables/OrderItems.java"))).contains("\" one row per order line \"", "\"stock keeping unit \"");
        assertThat(Files.readString(fromLive.resolve("com/example/jooq/app/tables/ItemLines.java"))).contains("\"stock keeping unit \"");

        // With every view typed by its header, and with the plain projections typed by the reader from their tables.
        for (ViewColumnHeader.Mode mode : List.of(ViewColumnHeader.Mode.ALWAYS, ViewColumnHeader.Mode.WHEN_NEEDED)) {
            Path snapshot = dump(DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.FULL).viewColumnHeader(mode).build(), "java-" + mode.id() + ".sql");
            Path fromSnapshot = dir.resolve("java/reader-" + mode.id());

            // The snapshot side as a user of jOOQ's own codegen plugins configures it: the class name and the scripts property, no JDBC.
            GenerationTool.generate(javaConfiguration(new Database().withName(dialect.snapshotDatabaseClass())
                .withProperties(new Property().withKey("scripts").withValue(snapshot.toString())), null, fromSnapshot));

            assertThat(SourceTreeDiff.compare(fromSnapshot, fromLive)).as("generated Java that differs between the " + mode.id() + " snapshot and the live database").isEmpty();
        }
    }

    @Test
    void theDumpLoadsIntoAnEmptyServer() throws Exception
    {
        try (JdbcDatabaseContainer<?> empty = newContainer()) {
            empty.start();
            for (DumpMode mode : List.of(DumpMode.SIGNATURES, DumpMode.FULL)) {
                // The snapshot does not hold the SQL mode of a routine, so this routine's body does not load.
                List<String> excludes = mode == DumpMode.FULL ? List.of("app\\.ansi") : List.of();
                DumpOptions options = DumpOptions.builder().schemas(SCHEMAS).routines(mode).views(mode).excludes(excludes).build();
                String dumped = Files.readString(dump(options, "schema-" + mode.id() + ".sql"));

                try (Connection connection = testcontainers.privilegedConnection(empty); Statement statement = connection.createStatement()) {
                    // The snapshot orders tables by name, not by their foreign keys, so it loads as mysqldump output does: with the checks off.
                    statement.execute("SET FOREIGN_KEY_CHECKS = 0");
                    for (String schema : SCHEMAS) {
                        statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
                        statement.execute("CREATE DATABASE `" + schema + "`");
                    }
                    for (SnapshotStatement object : dialect.reader().statements("schema.sql", dumped)) {
                        // MySQL's definition of a view leaves the schema out of a function it calls.
                        connection.setCatalog(object.schema());
                        try (Statement inCatalog = connection.createStatement()) {
                            inCatalog.execute(sql(object));
                        }
                    }
                    if (mode == DumpMode.FULL) {
                        assertThat(dialect.dumper().dump(connection, options)).isEqualTo(dumped);
                        continue;
                    }
                    // A placeholder has no column types, so a view loaded from a signature has others.
                    DumpOptions withoutViews = DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.NONE).build();
                    assertThat(dialect.dumper().dump(connection, withoutViews)).isEqualTo(Files.readString(dump(withoutViews, "without-views.sql")));
                    for (String view : dialect.viewNames(connection, SCHEMAS)) {
                        try (Statement select = connection.createStatement(); ResultSet rows = select.executeQuery("SELECT * FROM " + view)) {
                            assertThat(rows.next()).as("rows of " + view).isFalse();
                        }
                    }
                }
            }
        }
    }

    @Test
    void theTablesOfMysqldumpsOutputAreTheTablesOfOurDump(@TempDir Path dumps) throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER `app`.`orders_bi` BEFORE INSERT ON `app`.`orders` FOR EACH ROW BEGIN SET NEW.note = coalesce(NEW.note, 'n;a'); SET NEW.express = 0; END");
            statement.execute("CREATE EVENT `app`.`purge` ON SCHEDULE EVERY 1 DAY DO BEGIN UPDATE `app`.`orders` SET note = 'a;'; END");
            statement.execute("CREATE VIEW `app`.`expensive` AS SELECT `id`, `total` FROM `app`.`order_items` WHERE `total` > 10 WITH CHECK OPTION");
            statement.execute("CREATE USER 'dumper'@'%' IDENTIFIED BY 'dumper'");
            statement.execute("GRANT SELECT, SHOW VIEW, TRIGGER ON `app`.* TO 'dumper'@'%'");
            try {
                InformationSchema app = tablesOfOurDump("app");
                InformationSchema both = tablesOfOurDump("app", "app_reporting");
                String full = "--routines --triggers --events ";
                // Every run gets a schema, as a file without USE does not hold it.
                for (String arguments : List.of("app", "--databases app", "--compact app", "--skip-comments --skip-triggers app", full + "app", full + "--compact app",
                    "--set-gtid-purged=OFF app", "--skip-opt app", "--add-drop-database --add-drop-trigger --databases app")) {
                    assertModelsEqual(tablesOf(mysqldump(dumps, "root", arguments), "app"), app, arguments);
                }
                assertModelsEqual(tablesOf(mysqldump(dumps, "root", "--databases app app_reporting"), null), both, "two databases");
                assertModelsEqual(tablesOf(mysqldump(dumps, "root", full + "--compact --databases app app_reporting"), null), both, "two databases, compact");
                assertModelsEqual(tablesOf(mysqldump(dumps, "dumper", "--single-transaction --no-tablespaces --set-gtid-purged=OFF app"), "app"), app, "a user without privileges");

                Path dump = mysqldump(dumps, "root", full + "--databases app app_reporting");
                assertThat(Files.readString(dump)).contains("EVENT `purge`", "TRIGGER `orders_bi`", "PROCEDURE `all_types`", "WITH CASCADED CHECK OPTION");
                PartialSnapshotReadResult read = dialect.reader().readPartially(List.of(dump), null);
                assertThat(read.untypedViews()).extracting(UntypedView::name).containsExactlyInAnyOrder("big_orders", "counts", "expensive", "first_ids", "measures", "numbers",
                    "order_labels", "order_totals", "site_extremes", "value_rows", "labelled_days", "monthly_sales", "sales_totals");
                assertThat(read.result().warnings()).singleElement().asString().contains("app.all_types", "app.ansi", "app.it's a `proc`; žluť", "app_reporting.day_label");
                assertThat(dialect.reader().foreignFormat("schema.sql", Files.readString(dump))).isEqualTo("mysqldump output");
            } finally {
                statement.execute("DROP TRIGGER `app`.`orders_bi`");
                statement.execute("DROP EVENT `app`.`purge`");
                statement.execute("DROP VIEW `app`.`expensive`");
                statement.execute("DROP USER 'dumper'@'%'");
            }
        }
    }

    @Test
    void mysqldumpsOutputOfADatabaseWhoseCharacterSetChangedReads(@TempDir Path dumps) throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `changed` CHARACTER SET latin1");
            try {
                statement.execute("CREATE TABLE `changed`.`t` (`id` int NOT NULL)");
                statement.execute("CREATE PROCEDURE `changed`.`p`() SELECT 1");
                statement.execute("CREATE TRIGGER `changed`.`t_bi` BEFORE INSERT ON `changed`.`t` FOR EACH ROW SET NEW.id = 1");
                statement.execute("CREATE EVENT `changed`.`e` ON SCHEDULE EVERY 1 DAY DO SELECT 1");
                statement.execute("ALTER DATABASE `changed` CHARACTER SET utf8mb4");

                Path dump = mysqldump(dumps, "root", "--routines --triggers --events changed");

                assertThat(Files.readString(dump)).contains("ALTER DATABASE `changed`");
                assertThat(dialect.reader().readPartially(List.of(dump), "changed").result().informationSchema().getTables()).extracting(Table::getTableName).containsExactly("t");
            } finally {
                statement.execute("DROP DATABASE `changed`");
            }
        }
    }

    @Test
    void theJavaGeneratedFromMysqldumpsOutputEqualsTheJavaGeneratedFromTheLiveDatabase(@TempDir Path dumps) throws Exception
    {
        Path dump = mysqldump(dumps, "root", "--databases app app_reporting");
        Path fromDump = dir.resolve("java/mysqldump");
        GenerationTool.generate(forMysqldump(javaConfiguration(snapshotDatabase(dump), null, fromDump)));
        Path fromLive = dir.resolve("java/live-for-mysqldump");
        GenerationTool.generate(forMysqldump(javaConfiguration(new Database().withName(dialect.liveDatabaseClass()), jdbc(), fromLive)));

        assertThat(SourceTreeDiff.compare(fromDump, fromLive)).isEmpty();
        assertThat(fromDump.resolve("com/example/jooq/app/tables/SiteList.java")).exists();
        // To a table later in the file, in another schema.
        assertThat(Files.readString(fromDump.resolve("com/example/jooq/app/tables/OrderItems.java"))).contains("ORDER_ITEMS_DAY");
    }

    /** The configuration without what mysqldump's output does not tell. */
    private static Configuration forMysqldump(Configuration configuration)
    {
        configuration.getGenerator().getDatabase().withIncludeRoutines(false).withExcludes(String.join("|", NOT_IN_MYSQLDUMP));
        configuration.getGenerator().getGenerate().setSourcesOnViews(false);
        return configuration;
    }

    /** The README's way from a mysqldump file to a full snapshot: the plugin runs the file as one statement. */
    @Test
    void mysqldumpsOutputWithoutItsSqlModeLoadsWithTheColumnTypesOfTheOriginalViews(@TempDir Path dumps) throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `original`");
            try {
                statement.execute("CREATE TABLE `original`.`a` (`id` int NOT NULL, `email` varchar(255) NOT NULL, PRIMARY KEY (`id`))");
                statement.execute("CREATE VIEW `original`.`v` AS SELECT `id`, upper(`email`) AS `email_upper` FROM `original`.`a`");
                DumpOptions options = DumpOptions.builder().schemas("original").build();
                String original = dialect.dumper().dump(connection, options);
                String dumped = Files.readString(mysqldump(dumps, "root", "--skip-triggers --set-gtid-purged=OFF original"));
                String withoutSqlMode = dumped.replace(", SQL_MODE='NO_AUTO_VALUE_ON_ZERO'", "");

                assertThat(reloaded(withoutSqlMode)).isEqualTo(original);
                assertThat(reloaded(dumped)).as("with mysqldump's SQL mode").isNotEqualTo(original);
            } finally {
                statement.execute("DROP DATABASE `original`");
            }
        }
    }

    /** Our dump of a database that the script has created, with the name of the original. */
    private String reloaded(String script) throws Exception
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `reloaded`");
            try {
                String url = "jdbc:mysql://" + container.getHost() + ":" + container.getMappedPort(3306) + "/reloaded?allowMultiQueries=true";
                try (Connection multi = DriverManager.getConnection(url, "root", container.getPassword()); Statement all = multi.createStatement()) {
                    all.execute(script);
                }
                return dialect.dumper().dump(connection, DumpOptions.builder().schemas("reloaded").build()).replace("`reloaded`", "`original`");
            } finally {
                statement.execute("DROP DATABASE `reloaded`");
            }
        }
    }

    /** The model of our own dump, as {@link #tablesOf(Path, String)} gives that of mysqldump's. */
    private InformationSchema tablesOfOurDump(String... schemas) throws Exception
    {
        return tablesOf(dump(DumpOptions.builder().schemas(schemas).views(DumpMode.FULL).routines(DumpMode.NONE).build(), "ours-" + schemas.length + ".sql"), null);
    }

    /**
     * The tables and the plain projections in the file. Their definitions are left out: mysqldump's name no schema. So is {@code event_marks}, since a view
     * over a bit column reports another default than the column.
     */
    private InformationSchema tablesOf(Path file, String defaultSchema) throws IOException
    {
        InformationSchema model = dialect.reader().readPartially(List.of(file), defaultSchema).result().informationSchema();
        model.getViews().clear();
        model.getTables().removeIf(table -> NOT_IN_MYSQLDUMP.contains(table.getTableName()));
        model.getColumns().removeIf(column -> NOT_IN_MYSQLDUMP.contains(column.getTableName()));
        return model;
    }

    private static void assertModelsEqual(InformationSchema dumped, InformationSchema ours, String arguments)
    {
        ModelDiff diff = ModelDiff.compare(dumped, ours);
        assertThat(diff.readerXml()).as("mysqldump " + arguments).isEqualTo(diff.liveXml());
        assertThat(ours.getTables()).hasSizeGreaterThan(6);
    }

    /** What the container's own {@code mysqldump --no-data} prints. */
    private Path mysqldump(Path directory, String user, String arguments) throws Exception
    {
        ExecResult result = container.execInContainer(StandardCharsets.UTF_8, "sh", "-c",
            "MYSQL_PWD=" + (user.equals("root") ? container.getPassword() : user) + " mysqldump -u" + user + " --default-character-set=utf8mb4 --no-data " + arguments);
        assertThat(result.getExitCode()).as(arguments + ": " + result.getStderr()).isZero();
        return Files.writeString(Files.createTempFile(directory, "dump", ".sql"), result.getStdout());
    }

    @Test
    void theDumpHoldsTheObjectsInLoadOrder() throws Exception
    {
        assertThat(objects(DumpOptions.builder().schemas(SCHEMAS).build())).containsExactly(
            "app.customers", "app.events", "app.flyway_schema_history", "app.order_items", "app.orders", "app.sites", "app_reporting.daily_sales", "app_reporting.notes",
            "app.Order_Label", "app.discount", "app.is_open", "app.orderLabels", "app.orders", "app.origin", "app.recalculate", "app.seen_at", "app.settings", "app.total_items",
            "app_reporting.day_label", "app_reporting.day_labels",
            "app.all_types", "app.ansi", "app.close_order", "app.close_orders", "app.it's a `proc`; žluť", "app.recalculate", "app_reporting.recalculate",
            "app.active_orders", "app.big_orders", "app.counts", "app.event_marks", "app.event_names", "app.first_ids", "app.item_lines", "app.item_prices", "app.measures", "app.numbers", "app.odd_names", "app.order_labels", "app.order_totals", "app.site_extremes", "app.site_list", "app.value_rows",
            "app_reporting.busy_days", "app_reporting.labelled_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
    }

    @Test
    void theDumpOptionsSelectSchemasAndObjects() throws Exception
    {
        assertThat(objects(DumpOptions.builder().build())).as("the connection's database").isNotEmpty().allMatch(name -> name.startsWith("app."));
        assertThat(objects(DumpOptions.builder().schemas("app_reporting").build())).containsExactly("app_reporting.daily_sales", "app_reporting.notes",
            "app_reporting.day_label", "app_reporting.day_labels", "app_reporting.recalculate",
            "app_reporting.busy_days", "app_reporting.labelled_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(objects(DumpOptions.builder().schemas(SCHEMAS).excludes("app\\.flyway_schema_history", "app_reporting\\..*").routines(DumpMode.NONE).build()))
            .containsExactly("app.customers", "app.events", "app.order_items", "app.orders", "app.sites", "app.active_orders", "app.big_orders", "app.counts", "app.event_marks", "app.event_names", "app.first_ids", "app.item_lines", "app.item_prices", "app.measures", "app.numbers", "app.odd_names", "app.order_labels", "app.order_totals", "app.site_extremes", "app.site_list", "app.value_rows");
        // A pattern selects the table, the function and the procedure of one name alike.
        assertThat(objects(DumpOptions.builder().schemas(SCHEMAS).includes("app\\.(order.*|recalculate)").excludes("app\\.(order_totals|orderLabels)").build()))
            .containsExactly("app.order_items", "app.orders", "app.orders", "app.recalculate", "app.recalculate", "app.order_labels");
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
        assertThat(headedViews(ViewColumnHeader.Mode.ALWAYS)).containsExactly("app.active_orders", "app.big_orders", "app.counts", "app.event_marks", "app.event_names", "app.first_ids", "app.item_lines", "app.item_prices", "app.measures", "app.numbers", "app.odd_names", "app.order_labels", "app.order_totals", "app.site_extremes", "app.site_list", "app.value_rows", "app_reporting.busy_days", "app_reporting.labelled_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(headedViews(ViewColumnHeader.Mode.WHEN_NEEDED)).containsExactly("app.big_orders", "app.counts", "app.event_marks", "app.first_ids", "app.measures", "app.numbers",
            "app.order_labels", "app.order_totals", "app.site_extremes", "app.value_rows", "app_reporting.labelled_days", "app_reporting.monthly_sales", "app_reporting.sales_totals");
        assertThat(headedViews(ViewColumnHeader.Mode.NEVER)).isEmpty();

        Path never = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build(), "never.sql");
        assertThatThrownBy(() -> dialect.reader().read(List.of(never)))
            .isInstanceOf(MySqlDdlException.class)
            .hasMessageContaining("the column types of view app.big_orders cannot be inferred")
            .hasMessageContaining(ViewColumnHeader.MARKER);
        // Without the views the reader cannot type, a snapshot without headers reads.
        Path neverWithoutComputedViews = dump(DumpOptions.builder().schemas(SCHEMAS).viewColumnHeader(ViewColumnHeader.Mode.NEVER).excludes("app\\.(big_orders|counts|first_ids|measures|numbers|order_totals|order_labels|site_extremes|value_rows)", "app_reporting\\.(labelled_days|monthly_sales|sales_totals)").build(), "never-2.sql");
        assertThat(dialect.reader().read(List.of(neverWithoutComputedViews)).informationSchema().getViews()).hasSize(8);
    }

    private void assertModelsEqual(Path snapshot) throws IOException
    {
        assertModelsEqual(snapshot, liveModel);
    }

    void assertModelsEqual(Path snapshot, InformationSchema liveModel) throws IOException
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

    /** The statement as a JDBC connection takes it: without its terminator or its DELIMITER block. */
    static String sql(SnapshotStatement statement)
    {
        String text = statement.text().strip();
        if (!text.startsWith("DELIMITER ")) {
            return text.substring(0, text.length() - 1);
        }
        List<String> lines = text.lines().toList();
        return String.join("\n", lines.subList(1, lines.size() - 2));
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
            content = dialect.dumper().dump(connection, DumpOptions.builder().schemas(SCHEMAS).views(DumpMode.FULL).viewColumnHeader(mode).build());
        }
        return dialect.reader().statements("schema.sql", content).stream()
            .filter(statement -> statement.text().lines().anyMatch(ViewColumnHeader::isHeaderLine))
            .map(SnapshotStatement::qualifiedName)
            .toList();
    }

    Path dump(DumpOptions options, String fileName) throws Exception
    {
        Path file = dir.resolve("snapshots").resolve(fileName);
        try (Connection connection = root()) {
            dialect.dumper().dump(connection, options, file);
        }
        return file;
    }

    /** jOOQ's XMLGenerator on the live MySQLDatabase with neutral settings, the ENUM literals put back: the live side of the model comparison. */
    InformationSchema liveModel(Path target, List<String> schemas) throws Exception
    {
        return liveModel(target, schemas, "");
    }

    private InformationSchema liveModel(Path target, List<String> schemas, String excludes) throws Exception
    {
        GenerationTool.generate(new Configuration()
            .withLogging(Logging.WARN)
            .withOnError(OnError.FAIL)
            .withJdbc(jdbc())
            .withGenerator(new Generator()
                .withName("org.jooq.codegen.XMLGenerator")
                .withDatabase(new Database().withName(dialect.liveDatabaseClass()).withUnsignedTypes(true).withIncludes(".*").withExcludes(excludes).withSchemata(schemata(schemas)))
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
                    .withSchemata(schemata(SCHEMAS))
                    .withForcedTypes(new ForcedType().withName("BOOLEAN").withIncludeTypes("(?i:tinyint\\(1\\))")))
                .withGenerate(new Generate().withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(target.toString())));
    }

    private static List<SchemaMappingType> schemata(List<String> schemas)
    {
        return schemas.stream().map(schema -> new SchemaMappingType().withInputSchema(schema)).toList();
    }

    private Jdbc jdbc()
    {
        return new Jdbc().withDriver(dialect.jdbcDriverClass()).withUrl(container.getJdbcUrl()).withUser("root").withPassword(container.getPassword());
    }

    Connection root() throws SQLException
    {
        return testcontainers.privilegedConnection(container);
    }
}
