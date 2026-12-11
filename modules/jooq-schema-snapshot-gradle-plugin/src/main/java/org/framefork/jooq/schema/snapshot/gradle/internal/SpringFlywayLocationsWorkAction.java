package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.gradle.workers.WorkAction;

/** The work of {@code resolveSpringFlywayLocations}, in the isolated class loader of the tooling classpath, which holds SnakeYAML. */
public abstract class SpringFlywayLocationsWorkAction implements WorkAction<SpringFlywayLocationsParameters>
{

    private static final Logger log = Logging.getLogger(SpringFlywayLocationsWorkAction.class);

    @Override
    public void execute()
    {
        Workers.withContextClassLoader(getClass().getClassLoader(), this::resolve);
    }

    private void resolve() throws Exception
    {
        SpringFlywayLocationsParameters parameters = getParameters();
        Path springConfig = parameters.getSpringConfig().get().getAsFile().toPath();
        SpringFlywayLocations locations = new SpringFlywayLocations(
            springConfig,
            parameters.getProjectDirectory().get().getAsFile().toPath(),
            parameters.getResourceRoots().getFiles().stream().map(File::toPath).toList(),
            parameters.getDialect().get(),
            parameters.getSpringVendor().getOrNull());
        Set<Path> directories = locations.directories(SpringConfigFile.flywayLocations(springConfig, warning -> log.warn("[jooq-schema-snapshot] {}", warning)));
        log.info("[jooq-schema-snapshot] the Flyway locations of {} are {}", springConfig, directories);
        Files.write(parameters.getDirectoriesFile().get().getAsFile().toPath(), directories.stream().map(Path::toString).toList(), StandardCharsets.UTF_8);
    }

}
