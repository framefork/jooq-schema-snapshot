package org.framefork.jooq.schema.snapshot.gradle.internal;

import org.gradle.workers.WorkAction;

/**
 * The work of {@code generateJooqFromSnapshot}, in the isolated class loader of the tooling classpath. It only hands over to {@link SnapshotGeneration},
 * so the plugin's own class loader, which has no jOOQ, never has to resolve a jOOQ type when it inspects this class.
 */
public abstract class GenerateFromSnapshotWorkAction implements WorkAction<GenerateParameters>
{

    @Override
    public void execute()
    {
        Workers.withContextClassLoader(getClass().getClassLoader(), () -> new SnapshotGeneration(getParameters()).run());
    }

}
