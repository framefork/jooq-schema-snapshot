package org.framefork.jooq.schema.snapshot.mysql;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.SortedSet;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jspecify.annotations.Nullable;

/** The MySQL dialect, id {@value #ID}: MySQL 8.4 and later, read and generated as jOOQ's {@code MySQLDatabase} reads a live database. */
public final class MySqlSnapshotDialect implements SnapshotDialect
{

    /** The dialect's id. */
    public static final String ID = "mysql";

    /** {@link MySqlDdlReader}'s static API as a {@link SnapshotReader}. */
    static final SnapshotReader READER = new SnapshotReader() {

        @Override
        public SnapshotReadResult read(Collection<Path> filesOrDirectories) throws IOException
        {
            return MySqlDdlReader.read(filesOrDirectories);
        }

        @Override
        public PartialSnapshotReadResult readPartially(Collection<Path> filesOrDirectories, @Nullable String defaultSchema) throws IOException
        {
            return MySqlDdlReader.readPartially(filesOrDirectories, defaultSchema);
        }

        @Override
        public List<SnapshotStatement> statements(String fileName, String content)
        {
            return MySqlDdlReader.statements(fileName, content);
        }

        @Override
        public @Nullable String foreignFormat(String fileName, String content)
        {
            return MySqlDdlReader.isMysqldump(fileName, content) ? "mysqldump output" : null;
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
        return MySqlSnapshotDatabase.class.getName();
    }

    @Override
    public String liveDatabaseClass()
    {
        return "org.jooq.meta.mysql.MySQLDatabase";
    }

    @Override
    public String jdbcDriverClass()
    {
        return "com.mysql.cj.jdbc.Driver";
    }

    @Override
    public SnapshotReader reader()
    {
        return READER;
    }

    @Override
    public SchemaDumper dumper()
    {
        return new MySqlSchemaDumper();
    }

    /**
     * Puts back the ENUM literals and user types jOOQ's XMLGenerator loses, see {@link MySqlEnumColumns}, the user types of other columns, see
     * {@link MySqlUserTypes}, and the comment whitespace that reading its XML back loses, see {@link MySqlLiveComments}. Gives the floating-point columns
     * the precision the reader gives them, see {@link MySqlFloats}.
     */
    @Override
    public void completeLiveModel(InformationSchema liveModel, Connection connection) throws SQLException
    {
        MySqlEnumColumns.addLiterals(liveModel, connection);
        MySqlUserTypes.addTo(liveModel);
        MySqlFloats.normalizePrecisions(liveModel, connection);
        MySqlLiveComments.restoreWhitespace(liveModel, connection);
    }

    /** From {@code information_schema.TABLES} and {@code ROUTINES}, without reading any definition, see {@link MySqlSchemaDumper#objectNames}. */
    @Override
    public SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return MySqlSchemaDumper.objectNames(connection, schemas);
    }

    /** From {@code information_schema.TABLES}. */
    @Override
    public SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        return MySqlSchemaDumper.viewNames(connection, schemas);
    }
}
