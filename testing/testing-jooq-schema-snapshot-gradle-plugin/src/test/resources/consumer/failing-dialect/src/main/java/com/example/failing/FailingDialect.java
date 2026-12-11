package com.example.failing;

import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReader;

/** Fails with an exception that only the worker's class loader has, wherever a task first uses it. */
public class FailingDialect implements SnapshotDialect {

    public String id() { return "failing"; }
    public String snapshotDatabaseClass() { throw WorkerOnlyException.create("snapshotDatabaseClass failed"); }
    public String liveDatabaseClass() { throw WorkerOnlyException.create("liveDatabaseClass failed"); }
    public String jdbcDriverClass() { throw WorkerOnlyException.create("jdbcDriverClass failed"); }
    public SnapshotReader reader() { throw WorkerOnlyException.create("reader failed"); }
    public SchemaDumper dumper() { throw WorkerOnlyException.create("dumper failed"); }
}
