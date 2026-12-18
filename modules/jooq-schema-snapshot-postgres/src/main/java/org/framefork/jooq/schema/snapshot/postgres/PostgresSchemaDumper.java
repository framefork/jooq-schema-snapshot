package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.schema.dump.CodeMode;
import org.framefork.schema.dump.DependencyLoadMode;
import org.framefork.schema.dump.DependencyRenderMode;
import org.framefork.schema.dump.LoadOptions;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.RenderOrder;
import org.framefork.schema.dump.SchemaLoader;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.SchemaRenderer;
import org.framefork.schema.dump.UnreadableDefinitionMode;

/**
 * Dumps a live PostgreSQL schema into the snapshot {@link PostgresDdlReader} reads. schema-dump's {@link SchemaLoader} reads the schemas from
 * {@code pg_catalog}, and its {@link SchemaRenderer} writes them with the annotations the reader needs: the schemas' comments, the enums, composite
 * types, range types and domains, the sequences, the tables with their constraints, indexes and comments, the functions, procedures and aggregates, and
 * the views and materialized views. The output is deterministic: the same schema gives the same bytes.
 *
 * <p>Names of objects and of types outside {@code pg_catalog} come with their schema. Expressions, such as defaults and checks, are the text PostgreSQL
 * prints for them. That text names the objects of the connection's {@code search_path} without their schema, and so does the code jOOQ generates from
 * the same database. The dumper therefore never changes the {@code search_path}.
 *
 * <p>What jOOQ does not read is left out: the options of identity columns and their sequences, storage parameters, the options of views and their
 * {@code WITH CHECK OPTION}, triggers, rules, policies, and the comments of indexes and constraints.
 *
 * <p>A view gets a header line per column with its type ({@link ViewColumnHeader}), which no DDL states. With the view mode {@link DumpMode#SIGNATURES}, a
 * placeholder stands for its select; with {@link DumpMode#FULL}, the select is the one PostgreSQL prints. The header mode
 * {@link ViewColumnHeader.Mode#WHEN_NEEDED} is the same as {@link ViewColumnHeader.Mode#ALWAYS}, since the reader never knows the types without.
 *
 * <p>With the routine mode {@link DumpMode#SIGNATURES}, a placeholder stands for the body of a function or procedure, which fails when it is called. With
 * {@link DumpMode#FULL}, the body is the one PostgreSQL prints. With {@link DumpMode#NONE}, the range types are left out too, since jOOQ reads nothing but
 * the functions that PostgreSQL creates with them.
 *
 * <p>The dump also has the domains, composite types, tables and views whose definition the reader needs to know what a column or a function returns,
 * although they are left out or of another schema. A {@code @not-generated} header line marks them.
 *
 * <p>It leaves out what extensions own, unless the dialect option {@value #EXTENSION_OBJECTS_OPTION} is {@code true}.
 *
 * <p>It uses {@code java.sql} only; the caller brings the JDBC driver.
 */
public final class PostgresSchemaDumper implements SchemaDumper
{

    /** The dialect option that has the dump hold what extensions own, with the value {@code true}. */
    public static final String EXTENSION_OBJECTS_OPTION = PostgresExtensionObjects.OPTION;

    private static final Set<String> DIALECT_OPTIONS = Set.of(PostgresExtensionObjects.OPTION);

    /** The kinds a snapshot holds, named one by one, so a kind that a later schema-dump adds does not get into snapshots by an upgrade. */
    private static final Set<ObjectKind> KINDS = Collections.unmodifiableSet(EnumSet.of(ObjectKind.SCHEMA, ObjectKind.TYPE, ObjectKind.DOMAIN, ObjectKind.SEQUENCE,
        ObjectKind.TABLE, ObjectKind.FUNCTION, ObjectKind.PROCEDURE, ObjectKind.VIEW, ObjectKind.MATERIALIZED_VIEW));

    private static final String OBJECT_NAMES = """
        SELECT n.nspname, o.name
        FROM (
            SELECT c.relnamespace AS namespace, c.relname AS name
            FROM pg_class c
            WHERE c.relkind IN ('r', 'p', 'f', 'v', 'm')
                OR (c.relkind = 'S' AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'i'))
            UNION
            SELECT t.typnamespace, t.typname
            FROM pg_type t
            LEFT JOIN pg_class c ON c.oid = t.typrelid
            WHERE t.typtype IN ('e', 'd', 'r') OR (t.typtype = 'c' AND c.relkind = 'c')
            UNION
            SELECT p.pronamespace, p.proname
            FROM pg_proc p
            WHERE NOT EXISTS (
                SELECT FROM pg_depend d
                WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.refclassid = 'pg_type'::regclass AND d.deptype = 'i'
            )
        ) o
        JOIN pg_namespace n ON n.oid = o.namespace
        WHERE n.nspname = ANY (?)
        """;

    private static final String VIEW_NAMES = """
        SELECT n.nspname, c.relname AS name
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?) AND c.relkind IN ('v', 'm')
        """;

    @Override
    public String dump(Connection connection, DumpOptions options) throws SQLException
    {
        options.requireKnownDialectOptions(PostgresSnapshotDialect.ID, DIALECT_OPTIONS);
        boolean extensionObjects = PostgresExtensionObjects.areIncluded(options.dialectOption(PostgresExtensionObjects.OPTION));
        List<String> schemas = options.schemas().isEmpty() ? defaultSchemas(connection) : options.schemas();

        SchemaModel model = SchemaLoader.load(connection, LoadOptions.builder()
            .schemas(schemas)
            .includes(options.includes())
            .excludes(options.excludes())
            .kinds(KINDS)
            .extensionObjects(extensionObjects)
            .unreadableDefinitions(UnreadableDefinitionMode.SIGNATURES)
            .dependencies(DependencyLoadMode.LOAD)
            .build());
        RenderOptions render = RenderOptions.builder()
            .order(RenderOrder.CANONICAL)
            .fullAggregates(false)
            .viewOptions(false)
            .sequenceOptions(false)
            .typedTables(false)
            .notNullConstraints(false)
            .foreignServerOptions(false)
            .extensionVersions(false)
            .sessionPreamble(false)
            .separateConstraints(false)
            .inheritedColumns(true)
            .foreignTableOptions(false)
            .systemObjects(true)
            .owners(false)
            .grants(false)
            .rowLevelSecurity(false)
            .sequenceValues(false)
            .storedSqlModes(false)
            .databaseStatements(false)
            .dependencies(DependencyRenderMode.RENDER)
            .views(codeMode(options.views()))
            .routines(codeMode(options.routines()))
            .annotations(true)
            .columnAnnotations(options.views() == DumpMode.SIGNATURES || options.viewColumnHeader() != ViewColumnHeader.Mode.NEVER)
            .build();
        try {
            return SchemaRenderer.render(model, render);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    /** The connection's current schema, the first one of its {@code search_path} that exists. */
    @Override
    public List<String> defaultSchemas(Connection connection) throws SQLException
    {
        String schema = connection.getSchema();
        if (schema == null || schema.isEmpty()) {
            throw new SQLException("The connection has no current schema to dump; name the schemas in the dump options");
        }
        return List.of(schema);
    }

    private static CodeMode codeMode(DumpMode mode)
    {
        return switch (mode) {
            case NONE -> CodeMode.NONE;
            case SIGNATURES -> CodeMode.SIGNATURES;
            case FULL -> CodeMode.FULL;
        };
    }

    /**
     * The qualified names ({@code schema.name}) of everything in the schemas that {@link #dump} can dump: tables, views, sequences, enums, composite types,
     * range types, domains and routines. They do not depend on patterns, dump modes or the option for extensions, and no definition is read. Overloaded
     * routines have one name.
     */
    public static SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return names(connection, OBJECT_NAMES, schemas);
    }

    /** The qualified names ({@code schema.name}) of the views and materialized views of the schemas. */
    static SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        return names(connection, VIEW_NAMES, schemas);
    }

    private static SortedSet<String> names(Connection connection, String sql, List<String> schemas) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("text", schemas.toArray()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    names.add(rows.getString("nspname") + "." + rows.getString("name"));
                }
            }
        }
        return names;
    }
}
