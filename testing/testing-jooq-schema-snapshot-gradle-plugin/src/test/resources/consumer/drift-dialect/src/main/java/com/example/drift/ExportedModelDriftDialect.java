package com.example.drift;

import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDialect;

/** MySQL's own reader, and a snapshot Database that reads with {@link ModelDriftDialect}'s: only the export of the Database shows the drift. */
public class ExportedModelDriftDialect extends ExportedModelDialect {

    public String id() { return "mysql-exported-model-drift"; }
    public SnapshotReader reader() { return new MySqlSnapshotDialect().reader(); }
    public String snapshotDatabaseClass() { return Database.class.getName(); }

    public static class Database extends MySqlSnapshotDatabase {

        @Override
        protected SnapshotReader reader() { return new ModelDriftDialect().reader(); }
    }
}
