package org.framefork.jooq.schema.snapshot.gradle;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import javax.inject.Inject;
import org.framefork.jooq.schema.snapshot.gradle.internal.SpringFlywayLocationsWorkAction;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFile;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.gradle.workers.WorkerExecutor;

/**
 * Finds the directories that {@code spring.flyway.locations} of a Spring Boot configuration file names. A task, because reading YAML needs the worker
 * classpath; {@link ExportJooqSnapshot} and {@link VerifyJooqSnapshot} depend on it only when
 * {@code migrations { flyway { locationsFromSpringConfig } }} is set.
 */
@UntrackedTask(because = "The result depends on which directories exist, also outside of the resource roots")
public abstract class ResolveSpringFlywayLocations extends DefaultTask
{

    /** Required, but optional to Gradle, so that a missing one fails with a message that says what to set. */
    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getSpringConfig();

    /** Where {@code classpath:} locations are looked up. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getResourceRoots();

    @Input
    public abstract Property<String> getDialect();

    /** Spring's vendor id of the dialect, which <code>{vendor}</code> in a location stands for. */
    @Input
    @Optional
    public abstract Property<String> getSpringVendor();

    /** The worker classpath, with SnakeYAML on it. */
    @Classpath
    public abstract ConfigurableFileCollection getToolingClasspath();

    /** What relative {@code filesystem:} locations resolve against. */
    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    /** The directories, one absolute path per line. */
    @OutputFile
    public abstract RegularFileProperty getDirectoriesFile();

    // Gradle injects services into abstract getters of its managed types.
    @Inject
    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    protected abstract WorkerExecutor getWorkerExecutor();

    @TaskAction
    public void resolve()
    {
        if (!getSpringConfig().isPresent()) {
            throw new GradleException("There is no Spring Boot configuration file to read. Set jooqSchemaSnapshot { migrations { flyway { locationsFromSpringConfig } } }.");
        }
        getWorkerExecutor().classLoaderIsolation(spec -> spec.getClasspath().from(getToolingClasspath())).submit(SpringFlywayLocationsWorkAction.class, parameters -> {
            parameters.getSpringConfig().set(getSpringConfig());
            parameters.getResourceRoots().from(getResourceRoots());
            parameters.getDialect().set(getDialect());
            parameters.getSpringVendor().set(getSpringVendor());
            parameters.getProjectDirectory().set(getProjectDirectory());
            parameters.getDirectoriesFile().set(getDirectoriesFile());
        });
    }

    /** The directories in a {@link #getDirectoriesFile()}. */
    static List<File> directories(RegularFile directoriesFile)
    {
        try {
            return Files.readAllLines(directoriesFile.getAsFile().toPath(), StandardCharsets.UTF_8).stream().map(File::new).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

}
