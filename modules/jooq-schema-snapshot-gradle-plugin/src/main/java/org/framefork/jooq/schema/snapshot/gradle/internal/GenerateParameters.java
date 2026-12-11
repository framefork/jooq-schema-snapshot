package org.framefork.jooq.schema.snapshot.gradle.internal;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkParameters;

/** The parameters of {@link GenerateFromSnapshotWorkAction}, see {@code GenerateJooqFromSnapshot}. */
public interface GenerateParameters extends WorkParameters
{

    Property<String> getDialect();

    RegularFileProperty getSnapshotFile();

    RegularFileProperty getCodegenConfiguration();

    ListProperty<String> getSchemas();

    Property<String> getRoutines();

    Property<Boolean> getGenerateViews();

    Property<String> getPackageName();

    Property<String> getJooqVersion();

    Property<String> getJooqGroup();

    DirectoryProperty getBasedir();

    DirectoryProperty getOutputDirectory();

}
