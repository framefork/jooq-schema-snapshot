package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlDdlReader.SchemaObject;
import org.framefork.schema.dump.CodeMode;
import org.framefork.schema.dump.DefinerMode;
import org.framefork.schema.dump.DependencyLoadMode;
import org.framefork.schema.dump.DependencyRenderMode;
import org.framefork.schema.dump.GeneratedInvisiblePrimaryKeyMode;
import org.framefork.schema.dump.LoadOptions;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.RenderOptions;
import org.framefork.schema.dump.RenderOrder;
import org.framefork.schema.dump.SchemaLoader;
import org.framefork.schema.dump.SchemaModel;
import org.framefork.schema.dump.SchemaRenderer;
import org.framefork.schema.dump.Table;
import org.framefork.schema.dump.UnreadableDefinitionMode;
import org.framefork.schema.dump.View;
import org.jspecify.annotations.Nullable;

/**
 * Dumps a live MySQL 8.4+ schema into the snapshot {@link MySqlDdlReader} reads. schema-dump's {@link SchemaLoader} reads the schemas, and its
 * {@link SchemaRenderer} writes them: the {@code SHOW CREATE TABLE} of every table, then the functions and procedures, then the views, each qualified by
 * its schema. The output is deterministic: the same schema gives the same bytes.
 *
 * <p>Each statement depends only on the schema: {@code AUTO_INCREMENT=n} and {@code DEFINER=…} are left out. A view's select is the one
 * {@code information_schema.VIEWS} stores, which qualifies every table with its schema; jOOQ reads that one. Views get a {@link ViewColumnHeader} with
 * the column types MySQL derived for them, as {@link DumpOptions#viewColumnHeader()} says. With the view mode {@link DumpMode#SIGNATURES}, the default,
 * every view gets a header, and a placeholder stands for its select.
 *
 * <p>With the routine mode {@link DumpMode#SIGNATURES}, a routine's body is a placeholder that fails when the routine is called; with
 * {@link DumpMode#FULL}, it is the routine's own, which loads as it did only in the SQL mode the routine was created with.
 *
 * <p>Dialect options: {@value #STRIP_TABLE_OPTIONS} ({@code true} or {@code false}, the default) leaves {@code ENGINE=}, {@code DEFAULT CHARSET=},
 * {@code COLLATE=} and {@code ROW_FORMAT=} out of every {@code CREATE TABLE}, for teams whose servers differ in those defaults. jOOQ's generated code
 * does not use them. A {@code DEFAULT CHARSET=} that decides the length of text columns, such as {@code utf16}, stays.
 *
 * <p>The connection needs to see the tables and views of the schemas: {@code SELECT} on them, and for the view mode {@link DumpMode#FULL} {@code SHOW VIEW}.
 * {@code EXECUTE} on the schemas lets it see their routines; the dump has none, and does not fail, when the connection sees none. The global
 * privilege {@code SHOW_ROUTINE} lets it see their bodies, for the mode {@link DumpMode#FULL}.
 * It uses {@code java.sql} only; the caller brings the JDBC driver.
 */
public final class MySqlSchemaDumper implements SchemaDumper
{

    /** The dialect option that leaves the storage options out of every {@code CREATE TABLE}. */
    public static final String STRIP_TABLE_OPTIONS = "mysql.stripTableOptions";

    /** What calling a procedure that the snapshot holds without its body fails with. */
    private static final String PROCEDURE_PLACEHOLDER_MESSAGE = "The jOOQ schema snapshot holds only the signature of this procedure";

    private static final Set<String> DIALECT_OPTIONS = Set.of(STRIP_TABLE_OPTIONS);

    /** The kinds a snapshot holds, named one by one, so a kind that a later schema-dump adds does not get into snapshots by an upgrade. */
    private static final Set<ObjectKind> KINDS = Collections.unmodifiableSet(EnumSet.of(ObjectKind.SCHEMA, ObjectKind.TYPE, ObjectKind.DOMAIN, ObjectKind.SEQUENCE, ObjectKind.TABLE,
        ObjectKind.FUNCTION, ObjectKind.PROCEDURE, ObjectKind.VIEW, ObjectKind.MATERIALIZED_VIEW));

    @Override
    public String dump(Connection connection, DumpOptions options) throws SQLException
    {
        options.requireKnownDialectOptions(MySqlSnapshotDialect.ID, DIALECT_OPTIONS);
        boolean stripTableOptions = booleanOption(options, STRIP_TABLE_OPTIONS);
        List<String> schemas = options.schemas().isEmpty() ? defaultSchemas(connection) : options.schemas();

        SchemaModel model = SchemaLoader.load(connection, loadOptions(schemas, options));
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
            .dependencies(DependencyRenderMode.SKIP)
            .views(codeMode(options.views()))
            .routines(codeMode(options.routines()))
            .annotations(true)
            .columnAnnotations(viewsWithHeader(options, model))
            .stripAutoIncrement(true)
            .stripTableOptions(stripTableOptions)
            .definer(DefinerMode.STRIP)
            .mysqlProcedurePlaceholderMessage(PROCEDURE_PLACEHOLDER_MESSAGE)
            .build();
        try {
            return SchemaRenderer.render(model, render);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    /** The connection's current database. */
    @Override
    public List<String> defaultSchemas(Connection connection) throws SQLException
    {
        String catalog = connection.getCatalog();
        if (catalog == null || catalog.isEmpty()) {
            throw new SQLException("The connection has no current database to dump; name the schemas in the dump options");
        }
        return List.of(catalog);
    }

    /**
     * The objects of the {@code KINDS} the options select. The loader skips the views when the dump leaves them out, and the routines likewise, so it reads no definition the
     * dump does not hold. A definition the user may not read is loaded as a signature: the renderer fails on it only where the dump needs it.
     */
    static LoadOptions loadOptions(List<String> schemas, DumpOptions options)
    {
        Set<ObjectKind> kinds = EnumSet.copyOf(KINDS);
        if (options.views() == DumpMode.NONE) {
            kinds.removeAll(List.of(ObjectKind.VIEW, ObjectKind.MATERIALIZED_VIEW));
        }
        if (options.routines() == DumpMode.NONE) {
            kinds.removeAll(List.of(ObjectKind.FUNCTION, ObjectKind.PROCEDURE));
        }
        return LoadOptions.builder()
            .schemas(schemas)
            .includes(options.includes())
            .excludes(options.excludes())
            .kinds(kinds)
            .unreadableDefinitions(UnreadableDefinitionMode.SIGNATURES)
            .dependencies(DependencyLoadMode.IGNORE)
            // jOOQ reads the live database in a session of its own, with the server's setting, so the snapshot holds a generated invisible primary key only where jOOQ sees it.
            .generatedInvisiblePrimaryKeys(GeneratedInvisiblePrimaryKeyMode.SERVER)
            .build();
    }

    static CodeMode codeMode(DumpMode mode)
    {
        return switch (mode) {
            case NONE -> CodeMode.NONE;
            case SIGNATURES -> CodeMode.SIGNATURES;
            case FULL -> CodeMode.FULL;
        };
    }

    /**
     * The views that get a header. With the view mode {@link DumpMode#SIGNATURES}, every view does, as the placeholder select states no types.
     * {@link ViewColumnHeader.Mode#WHEN_NEEDED} leaves it out only above a view that {@link MySqlDdlReader} types by itself, see {@link #needsHeader}, and
     * that has no {@code bit} column: through a view, MySQL 8.4 reports the default of such a table column and MySQL 9.7 another one, so the reader cannot
     * know it.
     */
    static Predicate<View> viewsWithHeader(DumpOptions options, SchemaModel model)
    {
        if (options.views() == DumpMode.SIGNATURES) {
            return view -> true;
        }
        return switch (options.viewColumnHeader()) {
            case ALWAYS -> view -> true;
            case NEVER -> view -> false;
            case WHEN_NEEDED -> {
                Set<SchemaObject> tables = model.objects(Table.class).stream().map(table -> new SchemaObject(table.name().schema(), table.name().name()))
                    .collect(Collectors.toSet());
                yield view -> needsHeader(view.definition(), tables) || view.columns().stream().anyMatch(column -> column.type().name().name().equals("bit"));
            }
        };
    }

    /**
     * Whether a view with this select needs a header in the mode {@link ViewColumnHeader.Mode#WHEN_NEEDED}: unless it is a plain projection of a table
     * that is in the dump, which {@link MySqlDdlReader} types by itself.
     *
     * @param select the view's select, or null when the user may not read it
     * @param dumpedTables the tables of the dump
     */
    static boolean needsHeader(@Nullable String select, Set<SchemaObject> dumpedTables)
    {
        if (select == null) {
            return true;
        }
        MySqlDdlReader.PlainProjection projection = MySqlDdlReader.plainProjection(select);
        return projection == null || !dumpedTables.contains(projection.source());
    }

    private static boolean booleanOption(DumpOptions options, String key)
    {
        String value = options.dialectOption(key);
        if (value == null) {
            return false;
        }
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("The dump option " + key + " takes true or false, not '" + value + "'");
        };
    }

    /**
     * The qualified names ({@code schema.name}) of the tables, views and routines of the schemas, the objects {@link #dump} dumps when no include or
     * exclude pattern applies, from {@code information_schema.TABLES} and {@code ROUTINES} only. It does not depend on the dump modes.
     */
    public static SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        for (String schema : schemas) {
            names.addAll(names(connection, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE IN ('BASE TABLE', 'VIEW')", schema));
            names.addAll(names(connection, "SELECT ROUTINE_NAME FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ? AND ROUTINE_TYPE IN ('FUNCTION', 'PROCEDURE')", schema));
        }
        return names;
    }

    /** The qualified names ({@code schema.name}) of the views of the schemas, from {@code information_schema.TABLES} only. */
    static SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        for (String schema : schemas) {
            names.addAll(names(connection, "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'VIEW'", schema));
        }
        return names;
    }

    /** The qualified names of the objects a query of one schema finds, by the names in its first column. */
    private static List<String> names(Connection connection, String sql, String schema) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name == null) {
                        throw new SQLException("MySQL returned no name of an object of " + schema);
                    }
                    names.add(schema + "." + name);
                }
            }
        }
        return List.copyOf(names);
    }
}
