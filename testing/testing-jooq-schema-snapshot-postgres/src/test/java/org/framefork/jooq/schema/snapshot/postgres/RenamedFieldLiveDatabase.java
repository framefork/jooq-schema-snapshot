package org.framefork.jooq.schema.snapshot.postgres;

/** The live side with a version of jOOQ that renamed the private field the class reads. */
public class RenamedFieldLiveDatabase extends PostgresLiveDatabase
{

    @Override
    String specificNameField()
    {
        return "renamed";
    }
}
