package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlDdlReader.SchemaObject;
import org.jspecify.annotations.Nullable;

/**
 * Dumps a live MySQL 8.4+ schema into the snapshot {@link MySqlDdlReader} reads: the {@code SHOW CREATE TABLE} of every table of the schemas, then
 * its functions and procedures, then the {@code SHOW CREATE VIEW} of every view, laid out by {@link SnapshotFile}, with the object's name qualified
 * by its schema.
 *
 * <p>Each statement is normalized so it depends only on the schema: {@code AUTO_INCREMENT=n} and {@code DEFINER=…} are removed. A view's select is
 * the one {@code information_schema.VIEWS} stores, which qualifies every table with its schema, where {@code SHOW CREATE VIEW} leaves out the view's
 * own schema; jOOQ reads the former. Views get a {@link ViewColumnHeader} with the column types MySQL derived for them, as
 * {@link DumpOptions#viewColumnHeader()} says. With the view mode {@link DumpMode#SIGNATURES}, the default, every view gets a header, and a placeholder
 * stands for its select, see {@link MySqlViewPlaceholder}. The output is deterministic: the same schema gives the same bytes.
 *
 * <p>A routine's statement is built from {@code information_schema}. With the mode {@link DumpMode#SIGNATURES}, its body is a stub that fails when the
 * routine is called; with {@link DumpMode#FULL}, it is the routine's own, which loads as it did only in the SQL mode the routine was created with.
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

    private static final Set<String> DIALECT_OPTIONS = Set.of(STRIP_TABLE_OPTIONS);
    /** The definer of a view, in front of which only the algorithm stands. */
    private static final Pattern DEFINER = Pattern.compile("^(CREATE(?: ALGORITHM=\\w+)?) DEFINER=`(?:[^`]|``)*`@`(?:[^`]|``)*`");
    private static final Set<String> AUTO_INCREMENT = Set.of("AUTO_INCREMENT=");
    private static final Set<String> STRIPPED_TABLE_OPTIONS = Set.of("ENGINE=", "DEFAULT CHARSET=", "COLLATE=", "ROW_FORMAT=");

    @Override
    public String dump(Connection connection, DumpOptions options) throws SQLException
    {
        options.requireKnownDialectOptions(MySqlSnapshotDialect.ID, DIALECT_OPTIONS);
        boolean stripTableOptions = booleanOption(options, STRIP_TABLE_OPTIONS);
        List<String> schemas = options.schemas().isEmpty() ? defaultSchemas(connection) : options.schemas();

        List<DumpedObject> objects = new ArrayList<>();
        for (String schema : schemas) {
            for (DumpedObject object : objects(connection, schema)) {
                if (options.selects(object.schema(), object.name()) && !(object.view() && options.views() == DumpMode.NONE)) {
                    objects.add(object);
                }
            }
        }
        Set<SchemaObject> tables = new HashSet<>();
        objects.stream().filter(object -> !object.view()).forEach(object -> tables.add(new SchemaObject(object.schema(), object.name())));

        List<SnapshotObject> result = new ArrayList<>();
        for (DumpedObject object : objects) {
            if (object.view() && options.views() == DumpMode.SIGNATURES) {
                result.add(viewSignature(connection, object));
            } else if (object.view()) {
                String definition = viewDefinition(connection, object.schema(), object.name());
                String statement = qualify(normalize(withViewDefinition(showCreate(connection, "VIEW", object.schema(), object.name()), definition)), object);
                List<String> header = needsHeader(options.viewColumnHeader(), definition, tables)
                    || (options.viewColumnHeader() == ViewColumnHeader.Mode.WHEN_NEEDED && hasBitColumn(connection, object.schema(), object.name()))
                    ? viewColumnHeader(connection, object.schema(), object.name()) : List.of();
                result.add(SnapshotObject.view(object.schema(), object.name(), header, statement));
            } else {
                String statement = qualify(normalize(showCreate(connection, "TABLE", object.schema(), object.name())), object);
                result.add(SnapshotObject.table(object.schema(), object.name(), stripTableOptions ? stripTableOptions(statement) : statement));
            }
        }
        result.addAll(MySqlRoutineDumper.dump(connection, schemas, options));
        return SnapshotFile.join(result);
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

    /** A table or view to dump. */
    record DumpedObject(String schema, String name, boolean view)
    {
    }

    /**
     * Whether a view gets a header in this mode. {@link ViewColumnHeader.Mode#WHEN_NEEDED} leaves it out only for a plain projection of a table that is
     * in the dump, without a {@code bit} column, the one kind of view {@link MySqlDdlReader} types by itself.
     */
    static boolean needsHeader(ViewColumnHeader.Mode mode, String select, Set<SchemaObject> dumpedTables)
    {
        return switch (mode) {
            case ALWAYS -> true;
            case NEVER -> false;
            case WHEN_NEEDED -> {
                MySqlDdlReader.PlainProjection projection = MySqlDdlReader.plainProjection(select);
                yield projection == null || !dumpedTables.contains(projection.source());
            }
        };
    }

    /**
     * {@code CREATE TABLE `t`} and {@code VIEW `v` AS} or {@code VIEW `v` (`x`,`y`) AS} as {@code SHOW CREATE} prints them, with the schema added to the name. {@code SHOW CREATE VIEW}
     * adds it by itself to a view outside the connection's current database.
     */
    static String qualify(String statement, DumpedObject object)
    {
        String unqualified = MySqlViewColumnHeader.quoteIdentifier(object.name());
        String qualified = MySqlViewColumnHeader.quoteIdentifier(object.schema()) + "." + unqualified;
        String prefix = object.view() ? " VIEW " : "CREATE TABLE ";
        int at = statement.indexOf(prefix);
        int name = at + prefix.length();
        if (at >= 0 && startsWithName(statement, name, qualified, object.view())) {
            return statement;
        }
        if (at >= 0 && startsWithName(statement, name, unqualified, object.view())) {
            return statement.substring(0, name) + qualified + statement.substring(name + unqualified.length());
        }
        throw new IllegalArgumentException("Not a SHOW CREATE statement of " + object.schema() + "." + object.name() + ": " + statement);
    }

    /** Whether {@code identifier} stands at {@code at}, followed by a table's elements, or by a view's select or column list. */
    private static boolean startsWithName(String statement, int at, String identifier, boolean view)
    {
        return statement.startsWith(identifier + " (", at) || (view && statement.startsWith(identifier + " AS ", at));
    }

    /** {@code SHOW CREATE} output without what depends on the data or on who created the object. */
    static String normalize(String showCreate)
    {
        return showCreate.startsWith("CREATE TABLE ") ? withoutTableOptions(showCreate, AUTO_INCREMENT) : DEFINER.matcher(showCreate).replaceFirst("$1");
    }

    /** The {@code SHOW CREATE VIEW} statement with its select replaced by {@code definition}. */
    static String withViewDefinition(String showCreateView, String definition)
    {
        return showCreateView.substring(0, MySqlDdlReader.viewHead(showCreateView).selectStart()) + definition;
    }

    /**
     * The {@code CREATE TABLE} without {@code ENGINE=}, {@code DEFAULT CHARSET=}, {@code COLLATE=} and {@code ROW_FORMAT=} on its closing line. The
     * options are tokenized, so a quoted value such as a table {@code COMMENT='…'} that contains such text is not touched.
     */
    static String stripTableOptions(String createTable)
    {
        return withoutTableOptions(createTable, STRIPPED_TABLE_OPTIONS);
    }

    private static String withoutTableOptions(String createTable, Set<String> options)
    {
        String[] lines = createTable.split("\n", -1);
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].startsWith(")")) {
                lines[i] = withoutTableOptionsOfClosingLine(lines[i], options);
                break;
            }
        }
        return String.join("\n", lines);
    }

    private static String withoutTableOptionsOfClosingLine(String line, Set<String> options)
    {
        MySqlLexer lexer = new MySqlLexer(line);
        StringBuilder result = new StringBuilder();
        int copied = 0;
        while (!lexer.done()) {
            int start = lexer.position();
            // The lexer reads ENGINE=InnoDB as one word; a quoted value, such as COMMENT='…', is a token of its own after the word COMMENT=.
            String token = lexer.next();
            if (token.equalsIgnoreCase("DEFAULT") && lexer.peek().toUpperCase(Locale.ROOT).startsWith("CHARSET=")) {
                token = "DEFAULT " + lexer.next();
                if (MySqlTextTypes.affectsLength(token.substring("DEFAULT CHARSET=".length()))) {
                    continue;
                }
            }
            int equals = token.indexOf('=');
            if (equals < 0 || !options.contains(token.substring(0, equals + 1).toUpperCase(Locale.ROOT))) {
                continue;
            }
            if (equals == token.length() - 1) {
                lexer.next();
            }
            // The option goes together with the space in front of it.
            int from = start > 0 && line.charAt(start - 1) == ' ' ? start - 1 : start;
            result.append(line, copied, from);
            copied = lexer.offset();
        }
        return result.append(line, Math.min(copied, line.length()), line.length()).toString().stripTrailing();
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

    private static String viewDefinition(Connection connection, String schema, String view) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("SELECT VIEW_DEFINITION FROM information_schema.VIEWS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?")) {
            statement.setString(1, schema);
            statement.setString(2, view);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("information_schema.VIEWS has no definition of " + schema + "." + view);
                }
                return requireValue(rs.getString(1), "VIEW_DEFINITION of " + schema + "." + view);
            }
        }
    }

    /**
     * The qualified names ({@code schema.name}) of the tables, views and routines of the schemas, the objects {@link #dump} dumps when no include or
     * exclude pattern applies, from {@code information_schema.TABLES} and {@code ROUTINES} only. It does not depend on the dump modes.
     */
    public static SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        for (String schema : schemas) {
            for (DumpedObject object : objects(connection, schema)) {
                names.add(object.schema() + "." + object.name());
            }
            for (String routine : MySqlRoutineDumper.names(connection, schema)) {
                names.add(schema + "." + routine);
            }
        }
        return names;
    }

    /** The qualified names ({@code schema.name}) of the views of the schemas, from {@code information_schema.TABLES} only. */
    static SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        for (String schema : schemas) {
            for (DumpedObject object : objects(connection, schema)) {
                if (object.view()) {
                    names.add(object.schema() + "." + object.name());
                }
            }
        }
        return names;
    }

    private static List<DumpedObject> objects(Connection connection, String schema) throws SQLException
    {
        List<DumpedObject> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT TABLE_NAME, TABLE_TYPE FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE IN ('BASE TABLE', 'VIEW')")) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.add(new DumpedObject(schema, requireValue(rs.getString(1), "TABLE_NAME"), "VIEW".equals(rs.getString(2))));
                }
            }
        }
        return result;
    }

    /** The view with a header and a placeholder select. It needs no privilege to see the view's definition. */
    private static SnapshotObject viewSignature(Connection connection, DumpedObject view) throws SQLException
    {
        Map<String, String> columns = viewColumns(connection, view.schema(), view.name());
        if (columns.isEmpty()) {
            throw new SQLException("MySQL reports no columns of the view " + view.schema() + "." + view.name()
                + ". The view may use a table or column that does not exist, or the user may have no SELECT privilege on it."
                + " Fix the view or grant the privilege, leave the view out with the dump's excludes, or leave out all views with the view mode none");
        }
        String name = MySqlViewColumnHeader.quoteIdentifier(view.schema()) + "." + MySqlViewColumnHeader.quoteIdentifier(view.name());
        return SnapshotObject.view(view.schema(), view.name(), List.copyOf(columns.values()),
            "CREATE VIEW " + name + " AS " + MySqlViewPlaceholder.select(List.copyOf(columns.keySet())));
    }

    /**
     * Whether the view has a {@code bit} column. Through a view, MySQL 8.4 reports the default of such a table column and MySQL 9.7 another one, so the
     * reader cannot know it.
     */
    private static boolean hasBitColumn(Connection connection, String schema, String view) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND DATA_TYPE = 'bit'")) {
            statement.setString(1, schema);
            statement.setString(2, view);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static List<String> viewColumnHeader(Connection connection, String schema, String view) throws SQLException
    {
        return List.copyOf(viewColumns(connection, schema, view).values());
    }

    /** The header line of each column of the view, by the column's name, in the view's column order. */
    private static Map<String, String> viewColumns(Connection connection, String schema, String view) throws SQLException
    {
        Map<String, String> lines = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, COLUMN_COMMENT, CHARACTER_SET_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
            statement.setString(1, schema);
            statement.setString(2, view);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String name = requireValue(rs.getString(1), "COLUMN_NAME");
                    String type = requireValue(rs.getString(2), "COLUMN_TYPE");
                    String characterSet = rs.getString(6);
                    if (type.endsWith("text") && MySqlTextTypes.affectsLength(characterSet)) {
                        type += " CHARACTER SET " + characterSet;
                    }
                    lines.put(name, MySqlViewColumnHeader.line(name, type,
                        "YES".equals(rs.getString(3)), rs.getString(4), Objects.requireNonNullElse(rs.getString(5), "")));
                }
            }
        }
        return lines;
    }

    private static String showCreate(Connection connection, String kind, String schema, String name) throws SQLException
    {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW CREATE " + kind + " " + MySqlViewColumnHeader.quoteIdentifier(schema) + "." + MySqlViewColumnHeader.quoteIdentifier(name))) {
            if (!rs.next()) {
                throw new SQLException("SHOW CREATE " + kind + " returned nothing for " + schema + "." + name);
            }
            return requireValue(rs.getString(2), "SHOW CREATE " + kind + " of " + schema + "." + name);
        }
    }

    private static String requireValue(@Nullable String value, String what) throws SQLException
    {
        if (value == null) {
            throw new SQLException("MySQL returned no " + what);
        }
        return value;
    }
}
