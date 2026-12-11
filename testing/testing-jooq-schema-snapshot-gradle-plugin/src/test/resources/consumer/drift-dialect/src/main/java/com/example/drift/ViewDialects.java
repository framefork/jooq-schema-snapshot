package com.example.drift;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase;
import org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDialect;
import org.jooq.util.xml.jaxb.InformationSchema;

/** MySQL dialects whose readers, the snapshot Database's included, read views differently from the database. */
public class ViewDialects {

    /** MySQL's reader, with a model this class changes. */
    public abstract static class EditingReader implements SnapshotReader {

        private final SnapshotReader mysql = new MySqlSnapshotDialect().reader();

        abstract void edit(InformationSchema model);

        public SnapshotReadResult read(Collection<Path> files) throws IOException {
            SnapshotReadResult result = mysql.read(files);
            edit(result.informationSchema());
            return result;
        }

        public List<SnapshotStatement> statements(String fileName, String content) { return mysql.statements(fileName, content); }

        static void removeDefinitions(InformationSchema model) { model.getViews().forEach(view -> view.setViewDefinition(null)); }
    }

    public static class Signatures extends JavaDriftDialect {

        public String id() { return "mysql-view-signatures"; }
        public SnapshotReader reader() { return new SignaturesReader(); }
        public String snapshotDatabaseClass() { return SignaturesDatabase.class.getName(); }
    }

    public static class SignaturesReader extends EditingReader {

        void edit(InformationSchema model) {
            removeDefinitions(model);
        }
    }

    public static class SignaturesDatabase extends MySqlSnapshotDatabase {

        @Override
        protected SnapshotReader reader() { return new SignaturesReader(); }
    }

    public static class SignaturesDrift extends JavaDriftDialect {

        public String id() { return "mysql-view-signatures-drift"; }
        public SnapshotReader reader() { return new SignaturesDriftReader(); }
        public String snapshotDatabaseClass() { return SignaturesDriftDatabase.class.getName(); }
    }

    public static class SignaturesDriftReader extends EditingReader {

        void edit(InformationSchema model) {
            removeDefinitions(model);
            model.getColumns().stream().filter(column -> column.getTableName().equals("customer_totals")).forEach(column -> column.setDataType("int"));
        }
    }

    public static class SignaturesDriftDatabase extends MySqlSnapshotDatabase {

        @Override
        protected SnapshotReader reader() { return new SignaturesDriftReader(); }
    }

    public static class FullDrift extends JavaDriftDialect {

        public String id() { return "mysql-view-full-drift"; }
        public SnapshotReader reader() { return new FullDriftReader(); }
        public String snapshotDatabaseClass() { return FullDriftDatabase.class.getName(); }
        public SchemaDumper dumper() { return new FullDumper(); }
    }

    /** MySQL's dumper, which here writes the SQL of views whatever the mode. */
    public static class FullDumper implements SchemaDumper {

        private final SchemaDumper mysql = new MySqlSnapshotDialect().dumper();

        public String dump(Connection connection, DumpOptions options) throws SQLException {
            return mysql.dump(connection, DumpOptions.builder().schemas(options.schemas()).excludes(options.excludes()).views(DumpMode.FULL).build());
        }

        public List<String> defaultSchemas(Connection connection) throws SQLException { return mysql.defaultSchemas(connection); }
    }

    public static class FullDriftReader extends EditingReader {

        void edit(InformationSchema model) {
            model.getViews().forEach(view -> view.setViewDefinition(view.getViewDefinition() + " limit 1"));
        }
    }

    public static class FullDriftDatabase extends MySqlSnapshotDatabase {

        @Override
        protected SnapshotReader reader() { return new FullDriftReader(); }
    }
}
