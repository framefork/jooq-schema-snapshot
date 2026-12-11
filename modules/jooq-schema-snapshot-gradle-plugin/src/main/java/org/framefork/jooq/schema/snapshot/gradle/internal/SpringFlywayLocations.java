package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.gradle.api.GradleException;
import org.jspecify.annotations.Nullable;

/**
 * Finds the directories of the Flyway locations from a Spring Boot configuration file. Every location has to name at least one existing directory,
 * because a location left out would give an incomplete snapshot.
 *
 * @param springConfig the file the locations come from, for the messages
 * @param projectDirectory what relative {@code filesystem:} locations resolve against
 * @param resourceRoots where {@code classpath:} locations are looked up
 * @param springVendor what <code>{vendor}</code> stands for, {@code null} when the plugin does not know it for the dialect
 */
record SpringFlywayLocations(Path springConfig, Path projectDirectory, List<Path> resourceRoots, String dialect, @Nullable String springVendor)
{

    private static final String CLASSPATH = "classpath:";
    private static final String FILESYSTEM = "filesystem:";
    private static final String DEFAULT_PATH = "db/migration";

    /**
     * The directories of the locations.
     *
     * @param locations the locations that the file sets; when it sets none, Spring Boot's default applies
     */
    Set<Path> directories(List<String> locations)
    {
        if (locations.isEmpty()) {
            return new LinkedHashSet<>(inResourceRoots(springConfig + " sets no spring.flyway.locations, and Spring Boot's default '" + CLASSPATH + DEFAULT_PATH + "'", DEFAULT_PATH));
        }
        Set<Path> directories = new LinkedHashSet<>();
        for (String location : locations) {
            directories.addAll(directories(location));
        }
        return directories;
    }

    private List<Path> directories(String location)
    {
        String subject = "The Flyway location '" + location + "' in " + springConfig;
        if (location.contains("${")) {
            throw failure(subject, "has a placeholder, which only the running application can resolve. Set locations instead of locationsFromSpringConfig.");
        }
        String resolved = location;
        if (location.contains("{vendor}")) {
            if (springVendor == null) {
                throw failure(subject, "has {vendor}, and the plugin does not know Spring's vendor id for the dialect " + dialect
                    + ". Set locations instead of locationsFromSpringConfig.");
            }
            resolved = location.replace("{vendor}", springVendor);
        }
        if (resolved.contains("*") || resolved.contains("?")) {
            throw failure(subject, "has a wildcard, which the plugin does not support. Set locations instead of locationsFromSpringConfig.");
        }
        if (resolved.startsWith(FILESYSTEM)) {
            Path directory = projectDirectory.resolve(resolved.substring(FILESYSTEM.length())).normalize();
            if (!Files.isDirectory(directory)) {
                throw failure(subject, "names " + directory + ", which is not a directory.");
            }
            return List.of(directory);
        }
        if (resolved.startsWith(CLASSPATH)) {
            return inResourceRoots(subject, resolved.substring(CLASSPATH.length()));
        }
        if (resolved.contains(":")) {
            throw failure(subject, "has a prefix other than classpath: and filesystem:.");
        }
        return inResourceRoots(subject, resolved);
    }

    /** All of them, because {@code classpath:} covers all classpath roots. */
    private List<Path> inResourceRoots(String subject, String path)
    {
        String relative = path.replaceFirst("^/+", "");
        List<Path> directories = resourceRoots.stream()
            .filter(root -> root.resolve(relative).normalize().startsWith(root.normalize()))
            .map(root -> root.resolve(relative).normalize())
            .filter(Files::isDirectory)
            .toList();
        if (directories.isEmpty()) {
            throw failure(subject, "names a directory that is in none of the resource roots " + resourceRoots
                + ". If it is in another source set or project, add its resource root to springResourceRoots.");
        }
        return directories;
    }

    private static GradleException failure(String subject, String problem)
    {
        return new GradleException(subject + " " + problem);
    }

}
