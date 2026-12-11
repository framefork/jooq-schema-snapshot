package com.example.drift;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDialect;
import org.jooq.util.xml.jaxb.InformationSchema;

/** MySQL, with a reader that loses the comment of the orders table: a model drift the Java comparison does not see, because the snapshot Database is MySQL's own. */
public class ModelDriftDialect implements SnapshotDialect {

    private final SnapshotDialect mysql = new MySqlSnapshotDialect();

    public String id() { return "mysql-model-drift"; }
    public String snapshotDatabaseClass() { return mysql.snapshotDatabaseClass(); }
    public String liveDatabaseClass() { return mysql.liveDatabaseClass(); }
    public String jdbcDriverClass() { return mysql.jdbcDriverClass(); }
    public SchemaDumper dumper() { return mysql.dumper(); }
    public void completeLiveModel(InformationSchema liveModel, Connection connection) throws SQLException { mysql.completeLiveModel(liveModel, connection); }

    public SnapshotReader reader() {
        SnapshotReader delegate = mysql.reader();
        return new SnapshotReader() {
            public SnapshotReadResult read(Collection<Path> files) throws IOException { return withoutTheComment(delegate.read(files)); }

            public PartialSnapshotReadResult readPartially(Collection<Path> files, String defaultSchema) throws IOException {
                PartialSnapshotReadResult result = delegate.readPartially(files, defaultSchema);
                withoutTheComment(result.result());
                return result;
            }

            private SnapshotReadResult withoutTheComment(SnapshotReadResult result) {
                result.informationSchema().getTables().stream().filter(table -> table.getTableName().equals("orders")).forEach(table -> table.setComment(null));
                return result;
            }

            public List<SnapshotStatement> statements(String fileName, String content) { return delegate.statements(fileName, content); }
        };
    }
}
