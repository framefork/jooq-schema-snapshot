package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The export command the stale-snapshot message suggests, runnable from the repository root: a developer or CI log reads the message there, while
 * Gradle may run from a subdirectory of the repository.
 */
public final class ExportCommands
{

    private static final Pattern SHELL_SAFE = Pattern.compile("[A-Za-z0-9._/+-]+");

    private ExportCommands()
    {
    }

    /**
     * {@code ./gradlew <taskPath>}, prefixed with {@code cd <dir> && } when the Gradle root project directory is below the directory that holds
     * the repository's {@code .git}. Without a {@code .git} above it, or with the {@code .git} in the root project directory itself, there is no
     * prefix. Runs at configuration time; with the configuration cache, the {@code .git} lookups are inputs of the cache entry.
     *
     * @param gradleRootDirectory the root project directory
     * @param taskPath the task as the command line names it from the root project directory
     */
    public static String suggested(Path gradleRootDirectory, String taskPath)
    {
        String command = "./gradlew " + taskPath;
        Path root = gradleRootDirectory.toAbsolutePath().normalize();
        Path repository = repositoryRoot(root);
        if (repository == null || repository.equals(root)) {
            return command;
        }
        String relative = repository.relativize(root).toString().replace('\\', '/');
        return "cd " + shellQuoted(relative) + " && " + command;
    }

    /** The nearest directory at or above {@code directory} that has a {@code .git} entry, a directory or a worktree's file. */
    static @Nullable Path repositoryRoot(Path directory)
    {
        for (Path current = directory; current != null; current = current.getParent()) {
            if (Files.exists(current.resolve(".git"))) {
                return current;
            }
        }
        return null;
    }

    private static String shellQuoted(String value)
    {
        return SHELL_SAFE.matcher(value).matches() ? value : "'" + value.replace("'", "'\\''") + "'";
    }
}
