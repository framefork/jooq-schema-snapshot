package com.example.drift;

import java.sql.Connection;
import java.sql.SQLException;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDialect;
import org.jooq.util.xml.jaxb.InformationSchema;

/** MySQL, with a snapshot Database that declares no enums: a Java drift the model comparison does not see, because the reader is MySQL's own. */
public class JavaDriftDialect implements SnapshotDialect {

    private final SnapshotDialect mysql = new MySqlSnapshotDialect();

    public String id() { return "mysql-java-drift"; }
    public String snapshotDatabaseClass() { return NoEnumsSnapshotDatabase.class.getName(); }
    public String liveDatabaseClass() { return mysql.liveDatabaseClass(); }
    public String jdbcDriverClass() { return mysql.jdbcDriverClass(); }
    public SnapshotReader reader() { return mysql.reader(); }
    public SchemaDumper dumper() { return mysql.dumper(); }
    public void completeLiveModel(InformationSchema liveModel, Connection connection) throws SQLException { mysql.completeLiveModel(liveModel, connection); }
}
