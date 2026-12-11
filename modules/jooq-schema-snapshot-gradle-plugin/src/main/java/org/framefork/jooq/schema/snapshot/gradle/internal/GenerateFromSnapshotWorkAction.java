package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.util.function.Consumer;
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
        WorkerClassLoader.run(Task.class, GenerateParameters.class, getParameters());
    }

    static final class Task implements Consumer<GenerateParameters>
    {

        @Override
        public void accept(GenerateParameters parameters)
        {
            Workers.withContextClassLoader(getClass().getClassLoader(), () -> new SnapshotGeneration(parameters).run());
        }

    }

}
