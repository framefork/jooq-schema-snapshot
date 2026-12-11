package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Objects;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** What the plugin does for PostgreSQL: the worker classpath, the migrations and the dump options. Needs Docker. */
class PostgresTest
{

    @TempDir
    Path dir;

    @Test
    void exportsVerifiesAndGeneratesWhatFlywayAndASqlScriptCreate()
    {
        ConsumerBuild build = flywayConsumer("")
            .write("src/main/java/com/example/UsesTheClasses.java", """
                package com.example;

                import static com.example.jooq.Tables.ORDERS;
                import static com.example.jooq.Tables.PAID_ORDERS;

                import com.example.jooq.Routines;
                import com.example.jooq.enums.OrderStatus;
                import com.example.jooq.tables.records.OrdersRecord;
                import java.math.BigDecimal;
                import org.jooq.DSLContext;

                class UsesTheClasses {
                    BigDecimal use(DSLContext db) {
                        OrdersRecord order = db.selectFrom(ORDERS).where(ORDERS.STATUS.eq(OrderStatus.PAID)).fetchSingle();
                        OrdersRecord same = db.selectFrom(com.example.jooq.Tables.ORDERS_OF(order.getCustomerId())).fetchAny();
                        Routines.closeOrder(db.configuration(), same.getId());
                        return db.select(Routines.discount(PAID_ORDERS.TOTAL, PAID_ORDERS.ID.cast(Integer.class))).from(PAID_ORDERS).fetchSingle().value1();
                    }
                }
                """);

        BuildResult exported = build.build("exportJooqSnapshot");
        assertThat(exported.getOutput()).contains("[jooq-schema-snapshot] Flyway applied 1 migrations", "[jooq-schema-snapshot] ran 1 SQL scripts");
        assertThat(build.read("src/main/jooq/schema.sql"))
            .contains("CREATE TYPE public.order_status AS ENUM", "CREATE FUNCTION public.discount(rate numeric, days integer DEFAULT 1)", "CREATE PROCEDURE public.close_order(")
            .doesNotContain("flyway_schema_history", "show_trgm");

        BuildResult verified = build.build("verifyJooqSnapshot", "compileJava");
        assertThat(verified.getOutput()).contains("the committed snapshot matches the schema the migrations produce, and the reader reads it as jOOQ reads the database");
        assertThat(verified.getOutput()).doesNotContain("SAXParseException");

        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/PaidOrders.java")).isTrue();
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dialect = \"postgres\"", "dialect = \"postgres\"\n    generateViews = false"));
        build.build("verifyJooqSnapshot", "generateJooqFromSnapshot");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/PaidOrders.java")).isFalse();
    }

    @Test
    void theOptionForExtensionsReachesTheDumpAndTheDriftCheck()
    {
        ConsumerBuild build = flywayConsumer("dialectOptions.put(\"postgres.extensionObjects\", \"true\")");

        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE FUNCTION public.show_trgm(text)");

        BuildResult verified = build.build("verifyJooqSnapshot", "compileJava");
        assertThat(verified.getOutput()).contains("the reader reads it as jOOQ reads the database");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines/ShowTrgm.java")).isTrue();
    }

    /** As the owner of the schema, who is no superuser. */
    @Test
    void exportsAndVerifiesAnExistingDatabase() throws IOException, SQLException
    {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(ConsumerBuild.POSTGRES_IMAGE))) {
            postgres.withTmpFs(Map.of("/var/lib/postgresql", "rw"));
            postgres.withLabel("purpose", "jooq-schema-snapshot-gradle-plugin-test");
            postgres.start();
            try (Connection connection = postgres.createConnection("?preferQueryMode=simple"); Statement statement = connection.createStatement()) {
                statement.execute("CREATE EXTENSION pg_trgm; CREATE ROLE app_owner LOGIN PASSWORD 'secret'; CREATE SCHEMA app AUTHORIZATION app_owner;");
                statement.execute("SET ROLE app_owner; SET search_path = app, public;");
                statement.execute(resource("V1__orders.sql"));
                statement.execute(resource("01_functions.sql").replace("CREATE EXTENSION pg_trgm;", ""));
            }
            ConsumerBuild build = new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "postgres"
                    schemas = listOf("app")
                    database {
                        jdbc {
                            url = "%s"
                            username = "app_owner"
                            password = providers.environmentVariable("SCHEMA_READER_PASSWORD")
                        }
                    }
                }

                tasks.register("printDatabaseClasspath") {
                    val files = configurations.named("jooqSchemaSnapshotDatabaseClasspath").map { classpath -> classpath.files.map { it.name }.sorted() }
                    doLast { println("DATABASE CLASSPATH " + files.get()) }
                }
                """.formatted(postgres.getJdbcUrl()))
                .environment("SCHEMA_READER_PASSWORD", "secret");

            BuildResult exported = build.build("exportJooqSnapshot", "printDatabaseClasspath");
            String classpath = exported.getOutput().lines().filter(line -> line.startsWith("DATABASE CLASSPATH ")).findFirst().orElseThrow();
            assertThat(classpath).contains("postgresql-", "jooq-schema-snapshot-postgres-").doesNotContain("testcontainers", "flyway", "mysql");
            assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE app.orders", "CREATE FUNCTION app.discount(");

            BuildResult verified = build.build("verifyJooqSnapshot", "compileJava");
            assertThat(verified.getOutput()).contains("the committed snapshot matches the database schema, and the reader reads it as jOOQ reads the database");
        }
    }

    /** @param dump more lines of the {@code dump} block */
    private ConsumerBuild flywayConsumer(String dump)
    {
        return new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "postgres"
                    database {
                        testcontainers {
                            image = "%s"
                        }
                    }
                    migrations {
                        flyway { }
                        sqlScripts {
                            scripts.from(layout.projectDirectory.dir("db/after"))
                        }
                    }
                    dump {
                        excludes = listOf(".*\\\\.flyway_schema_history")
                        %s
                    }
                }
                """.formatted(ConsumerBuild.POSTGRES_IMAGE, dump))
            .copy("postgres/V1__orders.sql", "src/main/resources/db/migration/V1__orders.sql")
            .copy("postgres/01_functions.sql", "db/after/01_functions.sql");
    }

    private static String resource(String name) throws IOException
    {
        try (InputStream in = Objects.requireNonNull(PostgresTest.class.getResourceAsStream("/consumer/postgres/" + name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
