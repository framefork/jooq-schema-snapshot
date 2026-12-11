package org.framefork.jooq.schema.snapshot.gradle.internal;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkParameters;

/** The parameters of {@link SpringFlywayLocationsWorkAction}, see {@code ResolveSpringFlywayLocations}. */
public interface SpringFlywayLocationsParameters extends WorkParameters
{

    RegularFileProperty getSpringConfig();

    ConfigurableFileCollection getResourceRoots();

    Property<String> getDialect();

    Property<String> getSpringVendor();

    DirectoryProperty getProjectDirectory();

    RegularFileProperty getDirectoriesFile();

}
