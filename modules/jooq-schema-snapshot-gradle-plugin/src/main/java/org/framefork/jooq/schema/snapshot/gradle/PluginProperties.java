package org.framefork.jooq.schema.snapshot.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * The versions written into the plugin jar at build time: the plugin's own, for the dialect artifact, and those of the tooling the plugin is tested
 * with, its defaults on the worker classpath.
 */
record PluginProperties(String version, String flywayVersion, String mysqlConnectorVersion, String postgresqlVersion, String snakeyamlVersion, String testcontainersVersion)
{

    private static final String RESOURCE = "jooq-schema-snapshot-plugin.properties";

    static PluginProperties load()
    {
        Properties properties = new Properties();
        try (InputStream in = PluginProperties.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("The plugin jar misses its resource " + RESOURCE);
            }
            properties.load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new PluginProperties(
            required(properties, "version"),
            required(properties, "flywayVersion"),
            required(properties, "mysqlConnectorVersion"),
            required(properties, "postgresqlVersion"),
            required(properties, "snakeyamlVersion"),
            required(properties, "testcontainersVersion"));
    }

    private static String required(Properties properties, String key)
    {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalStateException("The plugin's " + RESOURCE + " misses " + key);
        }
        return value;
    }

}
