package org.framefork.jooq.schema.snapshot.postgres;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jooq.util.xml.jaxb.Attribute;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;

/** The PostgreSQL dialect, id {@value #ID}: PostgreSQL 17 and 18, read and generated as jOOQ's {@code PostgresDatabase} reads a live database. */
public final class PostgresSnapshotDialect implements SnapshotDialect
{

    /** The dialect's id. */
    public static final String ID = "postgres";

    /** {@link PostgresDdlReader}'s static API as a {@link SnapshotReader}. */
    static final SnapshotReader READER = new SnapshotReader() {

        @Override
        public SnapshotReadResult read(Collection<Path> filesOrDirectories) throws IOException
        {
            return PostgresDdlReader.read(filesOrDirectories);
        }

        @Override
        public List<SnapshotStatement> statements(String fileName, String content)
        {
            return PostgresDdlReader.statements(fileName, content);
        }
    };

    @Override
    public String id()
    {
        return ID;
    }

    @Override
    public String snapshotDatabaseClass()
    {
        return PostgresSnapshotDatabase.class.getName();
    }

    @Override
    public String liveDatabaseClass()
    {
        return PostgresLiveDatabase.class.getName();
    }

    @Override
    public String jdbcDriverClass()
    {
        return "org.postgresql.Driver";
    }

    @Override
    public SnapshotReader reader()
    {
        return READER;
    }

    @Override
    public SchemaDumper dumper()
    {
        return new PostgresSchemaDumper();
    }

    /**
     * True: the reader's model names the table of a constraint where jOOQ's export leaves the catalog empty, see {@link PostgresModelBuilder}. Such a model
     * never equals a live export, while exports of both sides do.
     */
    @Override
    public boolean comparesExportedModels()
    {
        return true;
    }

    /**
     * Numbers the columns of each table, and the attributes of each composite type, from 1. jOOQ takes a column's position from {@code pg_attribute},
     * where a dropped column keeps its number, and the snapshot does not say which columns were dropped. The position does not get into the generated
     * Java. Functions that return rows can share a name with each other and with a table, so a position that is not higher starts another one's columns.
     */
    @Override
    public void completeLiveModel(InformationSchema liveModel, Connection connection)
    {
        Map<PostgresName, Integer> positions = new HashMap<>();
        for (Attribute attribute : liveModel.getAttributes()) {
            attribute.setOrdinalPosition(positions.merge(new PostgresName(attribute.getUdtSchema(), attribute.getUdtName()), 1, Integer::sum));
        }
        positions.clear();
        Map<PostgresName, Integer> livePositions = new HashMap<>();
        for (Column column : liveModel.getColumns()) {
            PostgresName table = new PostgresName(column.getTableSchema(), column.getTableName());
            int livePosition = column.getOrdinalPosition();
            if (livePosition <= livePositions.getOrDefault(table, 0)) {
                positions.remove(table);
            }
            livePositions.put(table, livePosition);
            column.setOrdinalPosition(positions.merge(table, 1, Integer::sum));
        }
    }

    /** From {@code pg_class} and {@code pg_type}, without reading any definition, see {@link PostgresSchemaDumper#objectNames}. */
    @Override
    public SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return PostgresSchemaDumper.objectNames(connection, schemas);
    }

    /** From {@code pg_class}, without reading any definition, see {@link PostgresSchemaDumper#viewNames}. */
    @Override
    public SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        return PostgresSchemaDumper.viewNames(connection, schemas);
    }
}
