package org.framefork.jooq.schema.snapshot.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.check.SourceTreeDiff;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainersLookup;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.OnError;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.jooq.meta.jaxb.Target;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One schema, dumped by the mysqldump of MySQL 8.4 and 9.7 in all the ways that change the file and not the schema. The generated Java has to be the
 * same, byte for byte.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlDumpGenerationTest
{

    /** Foreign keys across the schemas in both directions, and a table that both have. */
    private static final List<String> SCHEMA = List.of(
        "SET FOREIGN_KEY_CHECKS = 0",
        "CREATE DATABASE `audit`",
        "CREATE DATABASE `shop`",
        """
            CREATE TABLE `audit`.`notes` (
              `id` int NOT NULL AUTO_INCREMENT,
              `text` varchar(100) CHARACTER SET latin1 DEFAULT NULL COMMENT 'it''s; a note',
              `order_id` bigint unsigned DEFAULT NULL,
              `parent_id` int DEFAULT NULL,
              PRIMARY KEY (`id`),
              CONSTRAINT `notes_order` FOREIGN KEY (`order_id`) REFERENCES `shop`.`orders` (`id`),
              CONSTRAINT `notes_self` FOREIGN KEY (`parent_id`) REFERENCES `audit`.`notes` (`id`)
            )""",
        """
            CREATE TABLE `shop`.`notes` (
              `id` int NOT NULL,
              `body` varbinary(20) DEFAULT NULL,
              PRIMARY KEY (`id`),
              CONSTRAINT `shop_note` FOREIGN KEY (`id`) REFERENCES `audit`.`notes` (`id`)
            ) COMMENT='the shop''s'""",
        """
            CREATE TABLE `shop`.`orders` (
              `id` bigint unsigned NOT NULL AUTO_INCREMENT,
              `state` enum('NEW','SENT') NOT NULL DEFAULT 'NEW',
              `price` decimal(10,2) DEFAULT NULL,
              `placed_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
              `note_id` int DEFAULT NULL,
              `settings` json DEFAULT NULL,
              PRIMARY KEY (`id`),
              KEY `placed` (`placed_at` DESC),
              CONSTRAINT `order_note` FOREIGN KEY (`note_id`) REFERENCES `audit`.`notes` (`id`),
              CONSTRAINT `order_shop_note` FOREIGN KEY (`note_id`) REFERENCES `shop`.`notes` (`id`),
              CONSTRAINT `price_positive` CHECK ((`price` > 0))
            )""",
        "CREATE VIEW `shop`.`order_ids` AS SELECT `id`, `state` FROM `shop`.`orders` WITH CHECK OPTION",
        "CREATE VIEW `shop`.`all_notes` AS SELECT `id`, `text` FROM `audit`.`notes`",
        "CREATE VIEW `shop`.`totals` AS SELECT count(*) AS `orders` FROM `shop`.`orders`");

    private static final List<String> NOISE = List.of(
        "INSERT INTO `audit`.`notes` (`text`) VALUES ('it''s\\na; note'), (NULL), ('CREATE TABLE `x` (')",
        "INSERT INTO `shop`.`notes` VALUES (1, 'a;\\n'), (2, NULL)",
        "INSERT INTO `shop`.`orders` (`state`, `price`, `note_id`, `settings`) VALUES ('SENT', 1.5, 1, '{\"a\": \";\"}'), ('NEW', NULL, NULL, NULL)",
        "CREATE TRIGGER `shop`.`orders_bi` BEFORE INSERT ON `shop`.`orders` FOR EACH ROW BEGIN SET NEW.price = 2; SET NEW.state = 'NEW'; END",
        "CREATE EVENT `shop`.`purge` ON SCHEDULE EVERY 1 DAY DO DELETE FROM `shop`.`notes`",
        "CREATE PROCEDURE `shop`.`decoy`() BEGIN\nCREATE TABLE `decoy` (\n  `id` int NOT NULL\n);\nEND",
        "CREATE FUNCTION `audit`.`one`() RETURNS int NO SQL RETURN 1");

    private static final String BOTH = "--no-data --databases shop audit";

    private final SnapshotDialect dialect = SnapshotDialects.find("mysql");
    private final DialectTestcontainers testcontainers = DialectTestcontainersLookup.find("mysql");
    private final Map<String, JdbcDatabaseContainer<?>> servers = new LinkedHashMap<>();

    @TempDir
    static Path dir;

    /** What MySQL 8.4's dump of both schemas, with the tables still empty, generates. */
    private Path expected;

    private int generations;

    @BeforeAll
    void startTheServers() throws Exception
    {
        for (String image : List.of("mysql:8.4.10", "mysql:9.7.4")) {
            JdbcDatabaseContainer<?> server = testcontainers.create(DockerImageName.parse(image));
            server.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
            server.withLabel("purpose", "jooq-schema-snapshot-mysqldump-test");
            servers.put(image, server);
            server.start();
            execute(server, SCHEMA);
        }
        expected = generate(mysqldump(servers.get("mysql:8.4.10"), BOTH));
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            execute(server, NOISE);
        }
    }

    @AfterAll
    void stopTheServers()
    {
        servers.values().forEach(JdbcDatabaseContainer::stop);
    }

    @Test
    void theGeneratedJavaHoldsTheForeignKeysAcrossSchemasAndTheTablesOfOneName() throws Exception
    {
        assertThat(Files.readString(expected.resolve("com/example/jooq/shop/Keys.java"))).contains("DSL.name(\"order_note\")", "DSL.name(\"order_shop_note\")", "DSL.name(\"shop_note\")", "com.example.jooq.audit.tables.Notes");
        assertThat(Files.readString(expected.resolve("com/example/jooq/audit/Keys.java"))).contains("DSL.name(\"notes_order\")", "DSL.name(\"notes_self\")", "com.example.jooq.shop.tables.Orders");
        assertThat(Files.readString(expected.resolve("com/example/jooq/shop/tables/Notes.java"))).contains("> BODY").doesNotContain("> TEXT");
        assertThat(Files.readString(expected.resolve("com/example/jooq/audit/tables/Notes.java"))).contains("> TEXT").doesNotContain("> BODY");
        assertThat(expected.resolve("com/example/jooq/shop/tables/OrderIds.java")).exists();
        assertThat(expected.resolve("com/example/jooq/shop/tables/AllNotes.java")).exists();
    }

    @Test
    void theOptionsOfMysqldumpDoNotChangeTheGeneratedJava() throws Exception
    {
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            assertThat(mysqldump(server, BOTH)).contains(" AUTO_INCREMENT=").doesNotContain("INSERT INTO");
            for (String options : List.of("", "--skip-comments", "--compact", "--skip-opt", "--skip-add-drop-table", "--add-drop-database", "--no-create-db", "--set-gtid-purged=OFF", "--skip-dump-date",
                "--default-character-set=latin1", "--skip-set-charset", "--single-transaction", "--no-tablespaces", "--skip-tz-utc", "--routines --triggers --events", "--skip-triggers",
                "--routines --triggers --events --compact", "--routines --triggers --events --skip-comments")) {
                assertGeneratesTheSame(server, mysqldump(server, options + " " + BOTH), options);
            }
        }
    }

    @Test
    void theRowsDoNotChangeTheGeneratedJava() throws Exception
    {
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            for (String options : List.of("", "--hex-blob", "--skip-extended-insert", "--complete-insert", "--insert-ignore", "--replace", "--no-autocommit", "--compact", "--skip-opt")) {
                String dump = mysqldump(server, options + " --databases shop audit");
                assertThat(dump).as(options).containsPattern("(INSERT|REPLACE) +(IGNORE )?INTO `orders`");
                assertGeneratesTheSame(server, dump, options + " with rows");
            }
        }
    }

    @Test
    void theDefinerDoesNotChangeTheGeneratedJava() throws Exception
    {
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            String dump = mysqldump(server, "--routines " + BOTH);
            assertGeneratesTheSame(server, dump.replace("DEFINER=`root`@`%`", "DEFINER=`o``ps; VIEW`@`10.0.%`"), "another definer");
            assertGeneratesTheSame(server, dump.replaceAll(" DEFINER=`[^`]*`@`[^`]*`", ""), "without definers");
        }
    }

    @Test
    void theOrderOfTheDatabasesAndWhatElseIsInTheFileDoNotChangeTheGeneratedJava() throws Exception
    {
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            assertGeneratesTheSame(server, mysqldump(server, "--no-data --databases audit shop"), "the other order");
            assertGeneratesTheSame(server, mysqldump(server, "--no-data --all-databases"), "all databases");
            String flushing = mysqldump(server, "--no-data --all-databases --flush-privileges");
            assertThat(flushing).contains("FLUSH PRIVILEGES");
            assertGeneratesTheSame(server, flushing, "all databases with FLUSH PRIVILEGES");
            assertGeneratesTheSame(server, mysqldump(server, "--no-data --all-databases --routines --triggers --events --set-gtid-purged=OFF"), "all databases with code");
        }
    }

    @Test
    void dumpsOfOneDatabaseJoinedByHandGenerateTheSameJava() throws Exception
    {
        for (JdbcDatabaseContainer<?> server : servers.values()) {
            String shop = mysqldump(server, "--no-data shop");
            String audit = mysqldump(server, "--no-data audit");
            assertThat(shop + audit).doesNotContain("USE ");
            assertGeneratesTheSame(server, shop + audit, "told apart by their headers");
            assertGeneratesTheSame(server, audit + "\n" + shop, "told apart by their headers, in the other order");

            String compactShop = mysqldump(server, "--no-data --compact shop");
            String compactAudit = mysqldump(server, "--no-data --skip-comments audit");
            assertGeneratesTheSame(server, "use shop;\n" + compactShop + "\nUSE `audit` ; -- by hand\n" + compactAudit, "told apart by USE");
            // A qualified name goes before USE.
            String qualified = compactAudit.replace("CREATE TABLE `", "CREATE TABLE `audit`.`");
            assertGeneratesTheSame(server, "USE shop;\n" + qualified + compactShop, "told apart by qualified names");
        }
    }

    private void assertGeneratesTheSame(JdbcDatabaseContainer<?> server, String dump, String what) throws Exception
    {
        List<String> different = new ArrayList<>(SourceTreeDiff.compare(generate(dump), expected));
        assertThat(different).as(server.getDockerImageName() + ": " + what).isEmpty();
    }

    /** Generates both schemas, without the view whose column types no mysqldump output tells. */
    private Path generate(String dump) throws Exception
    {
        Path run = Files.createDirectories(dir.resolve("run" + generations++));
        Files.writeString(run.resolve("dump.sql"), dump);
        GenerationTool.generate(new Configuration()
            .withBasedir(run.toString())
            .withLogging(Logging.ERROR)
            .withOnError(OnError.FAIL)
            .withGenerator(new Generator()
                .withDatabase(new Database()
                    .withName(dialect.snapshotDatabaseClass())
                    .withProperties(new Property().withKey("scripts").withValue("dump.sql"))
                    .withExcludes("totals")
                    .withSchemata(new SchemaMappingType().withInputSchema("shop"), new SchemaMappingType().withInputSchema("audit")))
                .withGenerate(new Generate().withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("com.example.jooq").withDirectory(run.resolve("java").toString()))));
        return run.resolve("java");
    }

    private void execute(JdbcDatabaseContainer<?> server, List<String> statements) throws Exception
    {
        try (Connection connection = testcontainers.privilegedConnection(server); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static String mysqldump(JdbcDatabaseContainer<?> server, String arguments) throws Exception
    {
        ExecResult result = server.execInContainer(StandardCharsets.UTF_8, "sh", "-c", "MYSQL_PWD=" + server.getPassword() + " mysqldump -uroot " + arguments);
        assertThat(result.getExitCode()).as(arguments + ": " + result.getStderr()).isZero();
        return result.getStdout();
    }
}
