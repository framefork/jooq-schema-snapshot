package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.migration.MigrationRunner;
import org.framefork.jooq.schema.snapshot.migration.MigrationTarget;
import org.gradle.api.GradleException;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/**
 * {@code migrations { sqlScripts { } }}: runs each file as one JDBC {@code execute}, in file name order. Its properties are {@value #DRIVER_CLASS},
 * {@value #SCRIPTS} (the files and directories, one per line) and {@value #CONNECTION_PREFIX}{@code <name>} for the dialect's connection properties.
 */
public final class SqlScriptsMigrationRunner implements MigrationRunner
{

    static final String DRIVER_CLASS = "driverClass";
    static final String SCRIPTS = "scripts";
    static final String CONNECTION_PREFIX = "connection.";

    private static final Logger log = Logging.getLogger(SqlScriptsMigrationRunner.class);

    @Override
    public void migrate(MigrationTarget target, Map<String, String> properties) throws Exception
    {
        List<Path> scripts = scripts(properties.getOrDefault(SCRIPTS, ""));
        Properties connectionProperties = new Properties();
        properties.forEach((key, value) -> {
            if (key.startsWith(CONNECTION_PREFIX)) {
                connectionProperties.setProperty(key.substring(CONNECTION_PREFIX.length()), value);
            }
        });
        Driver driver = JdbcSource.driver(properties.getOrDefault(DRIVER_CLASS, ""));
        try (Connection connection = JdbcSource.connect(driver, target.jdbcUrl(), target.username(), target.password(), connectionProperties);
             Statement statement = connection.createStatement()) {
            for (Path script : scripts) {
                try {
                    statement.execute(Files.readString(script, StandardCharsets.UTF_8));
                } catch (SQLException e) {
                    throw new GradleException("The SQL script " + script + " failed: " + e.getMessage(), e);
                }
            }
        }
        log.lifecycle("[jooq-schema-snapshot] ran {} SQL scripts", scripts.size());
    }

    /** The files, with the {@code .sql} files directly in each directory, ordered by file name and then by path. */
    static List<Path> scripts(String paths) throws IOException
    {
        List<Path> result = new ArrayList<>();
        for (String line : paths.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            Path path = Path.of(line);
            if (Files.isDirectory(path)) {
                try (Stream<Path> files = Files.list(path)) {
                    files.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().endsWith(".sql")).forEach(result::add);
                }
            } else {
                result.add(path);
            }
        }
        result.sort(Comparator.comparing((Path file) -> String.valueOf(file.getFileName())).thenComparing(Path::toString));
        return result;
    }

}
