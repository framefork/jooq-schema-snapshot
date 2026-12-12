package org.framefork.jooq.schema.snapshot.gradle;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The tooling the plugin adds to the worker classpath for a dialect it knows, so the plugin itself depends on no dialect. For any other dialect id,
 * the consumer adds the dialect's artifact, its JDBC driver and, as needed, its Testcontainers module and Flyway support to
 * {@code jooqSchemaSnapshotTooling}.
 *
 * @param dialectArtifact the dialect's artifact as {@code group:name}, at the plugin's own version
 * @param jdbcDriver the JDBC driver, always needed
 * @param testcontainers what the Testcontainers source needs
 * @param flyway what {@code migrations { flyway { } }} needs
 * @param springVendor the vendor id of the database in Spring Boot, which <code>{vendor}</code> stands for in {@code spring.flyway.locations}
 * @param sqlScriptsConnectionProperties the JDBC connection properties that let one script hold several statements
 */
record DialectDefaults(String dialectArtifact, String jdbcDriver, List<String> testcontainers, List<String> flyway, String springVendor, Map<String, String> sqlScriptsConnectionProperties)
{

    static Optional<DialectDefaults> of(String dialectId, PluginProperties versions)
    {
        if ("mysql".equals(dialectId)) {
            return Optional.of(new DialectDefaults(
                "org.framefork:jooq-schema-snapshot-mysql",
                "com.mysql:mysql-connector-j:" + versions.mysqlConnectorVersion(),
                List.of("org.testcontainers:testcontainers-mysql:" + versions.testcontainersVersion()),
                List.of("org.flywaydb:flyway-core:" + versions.flywayVersion(), "org.flywaydb:flyway-mysql:" + versions.flywayVersion()),
                "mysql",
                Map.of("allowMultiQueries", "true")));
        }
        if ("postgres".equals(dialectId)) {
            return Optional.of(new DialectDefaults(
                "org.framefork:jooq-schema-snapshot-postgres",
                "org.postgresql:postgresql:" + versions.postgresqlVersion(),
                List.of("org.testcontainers:testcontainers-postgresql:" + versions.testcontainersVersion()),
                List.of("org.flywaydb:flyway-core:" + versions.flywayVersion(), "org.flywaydb:flyway-database-postgresql:" + versions.flywayVersion()),
                "postgresql",
                // The driver sends a script as it is. Otherwise it splits it at each semicolon, also inside a BEGIN ATOMIC body.
                Map.of("preferQueryMode", "simple")));
        }
        return Optional.empty();
    }

}
