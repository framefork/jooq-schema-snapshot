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
 * @param sqlScriptsConnectionProperties the JDBC connection properties that let one script hold several statements
 */
record DialectDefaults(String dialectArtifact, String jdbcDriver, List<String> testcontainers, List<String> flyway, Map<String, String> sqlScriptsConnectionProperties)
{

    static Optional<DialectDefaults> of(String dialectId, PluginProperties versions)
    {
        if ("mysql".equals(dialectId)) {
            return Optional.of(new DialectDefaults(
                "org.framefork:jooq-schema-snapshot-mysql",
                "com.mysql:mysql-connector-j:" + versions.mysqlConnectorVersion(),
                List.of("org.testcontainers:testcontainers-mysql:" + versions.testcontainersVersion()),
                List.of("org.flywaydb:flyway-core:" + versions.flywayVersion(), "org.flywaydb:flyway-mysql:" + versions.flywayVersion()),
                Map.of("allowMultiQueries", "true")));
        }
        return Optional.empty();
    }

}
