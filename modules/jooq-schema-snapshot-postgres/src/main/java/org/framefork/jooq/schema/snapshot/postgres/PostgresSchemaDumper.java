package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.jspecify.annotations.Nullable;

/**
 * Dumps a live PostgreSQL schema into the snapshot {@link PostgresDdlReader} reads: the schemas' comments, the enums, composite types, range types and
 * domains, the sequences, the tables with their constraints, indexes and comments, the functions, procedures and aggregates, and the views and
 * materialized views, as DDL laid out by {@link SnapshotFile}. The output is deterministic: the same schema gives the same bytes.
 *
 * <p>Names of objects and of types outside {@code pg_catalog} come with their schema. Expressions, such as defaults and checks, are the text PostgreSQL
 * prints for them. That text names the objects of the connection's {@code search_path} without their schema, and so does the code jOOQ generates from
 * the same database. The dumper therefore never changes the {@code search_path}.
 *
 * <p>What jOOQ does not read is left out: the options of identity columns and their sequences, storage parameters, the options of views and their
 * {@code WITH CHECK OPTION}, triggers, rules, policies, and the comments of indexes and constraints.
 *
 * <p>A view gets a header line per column with its type ({@link ViewColumnHeader}), which no DDL states. With the view mode {@link DumpMode#SIGNATURES}, a
 * placeholder stands for its select, see {@link PostgresViewPlaceholder}; with {@link DumpMode#FULL}, the select is the one PostgreSQL prints. The header
 * mode {@link ViewColumnHeader.Mode#WHEN_NEEDED} is the same as {@link ViewColumnHeader.Mode#ALWAYS}, since the reader never knows the types without.
 *
 * <p>With the routine mode {@link DumpMode#SIGNATURES}, a placeholder stands for the body of a function or procedure, which fails when it is called. With
 * {@link DumpMode#FULL}, the body is the one PostgreSQL prints. An aggregate is the same in both, with the names of the functions it is made of. With
 * {@link DumpMode#NONE}, the range types are left out too, since jOOQ reads nothing but the functions that PostgreSQL creates with them.
 *
 * <p>The dump also has the domains, composite types, tables and views whose definition the reader needs to know what a column or a function returns,
 * although they are left out or of another schema. A header line marks them.
 *
 * <p>It leaves out what extensions own, unless the dialect option {@value #EXTENSION_OBJECTS_OPTION} is {@code true}.
 *
 * <p>It uses {@code java.sql} only; the caller brings the JDBC driver.
 */
public final class PostgresSchemaDumper implements SchemaDumper
{

    /** The dialect option that has the dump hold what extensions own, with the value {@code true}. */
    public static final String EXTENSION_OBJECTS_OPTION = PostgresExtensionObjects.OPTION;

    /** Above a table: a foreign key that PostgreSQL made of one into a partitioned table, one per partition, and that no DDL creates. */
    static final String CONSTRAINT_HEADER = "@constraint";

    /** Above a table: the index of the referenced table that a foreign key uses, where several cover its columns. */
    static final String REFERENCES_HEADER = "@references";

    /** Above a view: the name and the type of a column. */
    static final String COLUMN_HEADER = "@column";

    /** Above a view that has no columns, since a view without {@link #COLUMN_HEADER} looks like one whose columns were left out of the dump. */
    static final String NO_COLUMNS_HEADER = "@no-columns";

    private static final Set<String> DIALECT_OPTIONS = Set.of(PostgresExtensionObjects.OPTION);

    private static final String SCHEMAS = """
        SELECT nspname, quote_ident(nspname) AS quoted, obj_description(oid, 'pg_namespace') AS comment
        FROM pg_namespace
        WHERE nspname = ANY (?)
        """;

    /** Without the sequences of identity columns, whose sequence depends on the column. */
    private static final String SEQUENCES = """
        SELECT c.oid, n.nspname, c.relname, quote_ident(n.nspname) || '.' || quote_ident(c.relname) AS quoted, obj_description(c.oid, 'pg_class') AS comment,
            format_type(s.seqtypid, NULL) AS type, s.seqstart, s.seqincrement, s.seqmin, s.seqmax, s.seqcycle
        FROM pg_sequence s
        JOIN pg_class c ON c.oid = s.seqrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?)
            AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'i')
        """;

    private static final String SELECT_TABLES = """
        SELECT c.oid, n.nspname, c.relname, quote_ident(n.nspname) || '.' || quote_ident(c.relname) AS quoted, obj_description(c.oid, 'pg_class') AS comment,
            c.relkind, c.relpersistence, c.relispartition, pg_get_expr(c.relpartbound, c.oid) AS partition_bound,
            CASE WHEN c.relkind = 'p' THEN pg_get_partkeydef(c.oid) END AS partition_key,
            (SELECT quote_ident(fs.srvname) FROM pg_foreign_table ft JOIN pg_foreign_server fs ON fs.oid = ft.ftserver WHERE ft.ftrelid = c.oid) AS server
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        """;

    /** Ordinary, partitioned and foreign tables, views and materialized views. */
    private static final String TABLES = SELECT_TABLES + "WHERE n.nspname = ANY (?) AND c.relkind IN ('r', 'p', 'f', 'v', 'm')";

    private static final String TABLES_BY_OID = SELECT_TABLES + "WHERE c.oid = ANY (?) AND c.relkind IN ('r', 'p', 'f', 'v')";

    private static final String SELECTS = """
        SELECT oid, pg_get_viewdef(oid) AS definition
        FROM pg_class
        WHERE oid = ANY (?)
        """;

    /** The types with the schema of any type outside pg_catalog, and with the dimensions of an array, neither of which format_type prints. */
    private static final String COLUMNS = """
        SELECT a.attrelid, quote_ident(a.attname) AS quoted, col_description(a.attrelid, a.attnum) AS comment,
            a.atttypid, format_type(a.atttypid, a.atttypmod) AS formatted_type,
            CASE WHEN en.nspname <> 'pg_catalog' THEN quote_ident(en.nspname) || '.' || quote_ident(e.typname) END AS qualified_type,
            CASE WHEN e.oid <> t.oid THEN greatest(1, a.attndims) ELSE 0 END AS dimensions,
            CASE WHEN e.oid <> t.oid AND t.typname <> '_' || e.typname THEN quote_ident(t.typname) END AS array_type,
            CASE WHEN a.attcollation <> t.typcollation THEN quote_ident(cn.nspname) || '.' || quote_ident(co.collname) END AS collation,
            a.attnotnull, a.attidentity, a.attgenerated, pg_get_expr(d.adbin, d.adrelid) AS expression
        FROM pg_attribute a
        JOIN pg_type t ON t.oid = a.atttypid
        JOIN pg_type e ON e.oid = CASE WHEN EXISTS (SELECT FROM pg_type x WHERE x.oid = t.typelem AND x.typarray = t.oid) THEN t.typelem ELSE t.oid END
        JOIN pg_namespace en ON en.oid = e.typnamespace
        LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
        LEFT JOIN pg_collation co ON co.oid = a.attcollation
        LEFT JOIN pg_namespace cn ON cn.oid = co.collnamespace
        WHERE a.attrelid = ANY (?) AND a.attnum > 0 AND NOT a.attisdropped
        ORDER BY a.attrelid, a.attnum
        """;

    /**
     * Primary keys, unique constraints, exclusion constraints, foreign keys and checks. PostgreSQL makes a foreign key into a partitioned table out of
     * several: the declared one and one per partition, which are children of the declared one on the same table.
     */
    private static final String CONSTRAINTS = """
        SELECT c.conrelid, c.contype, quote_ident(c.conname) AS quoted, pg_get_constraintdef(c.oid) AS definition,
            c.confrelid::regclass::text AS referenced, quote_ident(fn.nspname) || '.' || quote_ident(f.relname) AS qualified_referenced,
            (SELECT quote_ident(i.relname) FROM pg_class i WHERE i.oid = c.conindid) AS used_index,
            EXISTS (SELECT FROM pg_constraint p WHERE p.oid = c.conparentid AND p.conrelid = c.conrelid) AS made_by_postgres,
            (
                SELECT count(*)
                FROM pg_index u
                WHERE u.indrelid = c.confrelid AND u.indisunique AND u.indpred IS NULL AND u.indexprs IS NULL
                    AND (SELECT array_agg(k ORDER BY k) FROM unnest((u.indkey::int2[])[0:u.indnkeyatts - 1]) k) = (SELECT array_agg(k ORDER BY k) FROM unnest(c.confkey) k)
            ) AS usable_indexes
        FROM pg_constraint c
        LEFT JOIN pg_class f ON f.oid = c.confrelid
        LEFT JOIN pg_namespace fn ON fn.oid = f.relnamespace
        WHERE c.conrelid = ANY (?) AND c.contype IN ('p', 'u', 'x', 'f', 'c')
        ORDER BY c.conrelid, array_position(ARRAY['p', 'u', 'x', 'f', 'c'], c.contype::text), c.conname
        """;

    /** Without the ones that belong to a constraint. */
    private static final String INDEXES = """
        SELECT i.indrelid, pg_get_indexdef(i.indexrelid) AS definition
        FROM pg_index i
        JOIN pg_class c ON c.oid = i.indexrelid
        WHERE i.indrelid = ANY (?)
            AND NOT EXISTS (SELECT FROM pg_constraint k WHERE k.conindid = i.indexrelid AND k.conrelid = i.indrelid AND k.contype IN ('p', 'u', 'x'))
        ORDER BY i.indrelid, c.relname
        """;

    private static final String PARENTS = """
        SELECT i.inhrelid, quote_ident(n.nspname) || '.' || quote_ident(c.relname) AS quoted
        FROM pg_inherits i
        JOIN pg_class c ON c.oid = i.inhparent
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE i.inhrelid = ANY (?)
        ORDER BY i.inhrelid, i.inhseqno
        """;

    private static final String DEFAULTS = """
        SELECT c.oid, n.nspname, c.relname, c.relkind, a.attname, pg_get_expr(d.adbin, d.adrelid) AS expression
        FROM pg_attrdef d
        JOIN pg_attribute a ON a.attrelid = d.adrelid AND a.attnum = d.adnum
        JOIN pg_class c ON c.oid = d.adrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?)
        """;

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
        SELECT n.nspname, c.relname
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?) AND c.relkind IN ('v', 'm')
        """;

    @Override
    public String dump(Connection connection, DumpOptions options) throws SQLException
    {
        options.requireKnownDialectOptions(PostgresSnapshotDialect.ID, DIALECT_OPTIONS);
        List<String> schemas = options.schemas().isEmpty() ? defaultSchemas(connection) : options.schemas();
        PostgresCatalog catalog = new PostgresCatalog(connection);
        PostgresExtensionObjects leftOut = PostgresExtensionObjects.leftOut(catalog, options);
        List<Table> tables = new ArrayList<>(tables(catalog, schemas, options, leftOut));
        List<PostgresTypeDumper.Type> types = new ArrayList<>(PostgresTypeDumper.types(catalog, schemas, options, leftOut));
        List<PostgresRoutineDumper.Routine> routines = PostgresRoutineDumper.routines(catalog, schemas, options, leftOut);
        // The reader needs the columns of the rows that a function returns, also of what is not dumped otherwise.
        Set<Long> rowRelations = routines.stream().map(PostgresRoutineDumper.Routine::rowRelation).collect(Collectors.toSet());
        Stream.concat(tables.stream().map(Table::oid), types.stream().map(PostgresTypeDumper.Type::relation)).forEach(rowRelations::remove);
        tables.addAll(catalog.byOid(TABLES_BY_OID, rowRelations, row -> table(row).withColumnsOnly()).values().stream().flatMap(List::stream).toList());
        types.addAll(PostgresTypeDumper.typesNotGenerated(catalog, rowRelations));
        List<Long> relations = Stream.concat(tables.stream().map(Table::oid), types.stream().map(PostgresTypeDumper.Type::relation)).toList();
        Map<Long, List<Column>> columns = catalog.byOid(COLUMNS, relations, PostgresSchemaDumper::column);
        for (Table table : tables) {
            if (!table.generated()) {
                columns.computeIfPresent(table.oid(), (oid, list) -> list.stream().map(Column::withoutComment).toList());
            }
        }
        Set<Long> columnTypes = columns.values().stream().flatMap(List::stream).map(Column::type).collect(Collectors.toSet());

        List<SnapshotObject> objects = new ArrayList<>();
        objects.addAll(schemas(catalog, schemas));
        objects.addAll(PostgresTypeDumper.objects(catalog, types, columns));
        objects.addAll(PostgresTypeDumper.domains(catalog, schemas, options, leftOut, columnTypes));
        objects.addAll(PostgresTypeDumper.ranges(catalog, schemas, options, leftOut));
        objects.addAll(sequences(catalog, schemas, options, leftOut));
        objects.addAll(tableObjects(catalog, tables.stream().filter(table -> !table.isView()).toList(), columns));
        objects.addAll(PostgresRoutineDumper.objects(catalog, routines, options));
        objects.addAll(viewObjects(catalog, options, tables.stream().filter(Table::isView).toList(), columns));
        return SnapshotFile.join(objects);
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

    /**
     * The qualified names ({@code schema.name}) of everything in the schemas that {@link #dump} can dump: tables, views, sequences, enums, composite types,
     * range types, domains and routines. They do not depend on patterns, dump modes or the option for extensions, and no definition is read. Overloaded
     * routines have one name.
     */
    public static SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return new TreeSet<>(new PostgresCatalog(connection).inSchemas(OBJECT_NAMES, schemas, row -> row.getString("nspname") + "." + row.getString("name")));
    }

    /** The qualified names ({@code schema.name}) of the views and materialized views of the schemas. */
    static SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        return new TreeSet<>(new PostgresCatalog(connection).inSchemas(VIEW_NAMES, schemas, row -> row.getString("nspname") + "." + row.getString("relname")));
    }

    private static List<SnapshotObject> schemas(PostgresCatalog catalog, List<String> schemas) throws SQLException
    {
        return catalog.inSchemas(SCHEMAS, schemas, row -> {
            String name = row.getString("nspname");
            String statement = "CREATE SCHEMA IF NOT EXISTS " + row.getString("quoted") + comment("SCHEMA", row.getString("quoted"), row.getString("comment"));
            return SnapshotObject.of(SnapshotObject.Kind.SCHEMA, name, name, statement);
        });
    }

    private static List<SnapshotObject> sequences(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut) throws SQLException
    {
        Set<PostgresName> hidden = sequencesHiddenByTablesLeftOut(catalog, schemas, options, leftOut);
        return catalog.inSchemas(SEQUENCES, schemas, PostgresSchemaDumper::sequence).stream()
            .filter(sequence -> options.selects(sequence.name().schema(), sequence.name().name()) && !leftOut.relations().contains(sequence.oid()) && !hidden.contains(sequence.name()))
            .map(sequence -> SnapshotObject.of(SnapshotObject.Kind.SEQUENCE, sequence.name().schema(), sequence.name().name(), sequence.statement())).toList();
    }

    private record Sequence(long oid, PostgresName name, String statement)
    {
    }

    private static Sequence sequence(ResultSet row) throws SQLException
    {
        String statement = "CREATE SEQUENCE " + row.getString("quoted") + " AS " + row.getString("type")
            + " START " + row.getLong("seqstart") + " INCREMENT " + row.getLong("seqincrement")
            + " MINVALUE " + row.getLong("seqmin") + " MAXVALUE " + row.getLong("seqmax") + (row.getBoolean("seqcycle") ? " CYCLE" : "")
            + comment("SEQUENCE", row.getString("quoted"), row.getString("comment"));
        return new Sequence(row.getLong("oid"), new PostgresName(row.getString("nspname"), row.getString("relname")), statement);
    }

    /**
     * jOOQ hides the sequence of a serial column because of the column's default (see {@link SerialSequence}), also when its configuration excludes the
     * column's table. The reader cannot see that in a file without the table, so the sequence goes with the table.
     */
    private static Set<PostgresName> sequencesHiddenByTablesLeftOut(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut)
        throws SQLException
    {
        return catalog.inSchemas(DEFAULTS, schemas, PostgresSchemaDumper::columnDefault).stream()
            .filter(column -> !selects(options, leftOut, column.relation(), column.table().schema(), column.table().name(), column.kind()))
            .flatMap(column -> SerialSequence.hiddenBy(column.table(), column.name(), column.expression()).stream()).collect(Collectors.toSet());
    }

    /**
     * A column with a default.
     *
     * @param relation the OID of its table
     */
    private record ColumnDefault(long relation, PostgresName table, String kind, String name, String expression)
    {
    }

    private static ColumnDefault columnDefault(ResultSet row) throws SQLException
    {
        return new ColumnDefault(row.getLong("oid"), new PostgresName(row.getString("nspname"), row.getString("relname")), row.getString("relkind"), row.getString("attname"), row.getString("expression"));
    }

    /**
     * A table or view.
     *
     * @param generated whether jOOQ generates it, or only reads its columns for a function that returns rows of it
     */
    private record Table(long oid, String schema, String name, String quoted, @Nullable String comment, String kind, boolean unlogged, boolean partition,
        @Nullable String partitionBound, @Nullable String partitionKey, @Nullable String server, boolean generated)
    {

        /** The same one, not generated, as an ordinary table or a view. */
        Table withColumnsOnly()
        {
            return new Table(oid, schema, name, quoted, null, isView() ? kind : "r", false, false, null, null, null, false);
        }

        boolean foreign()
        {
            return kind.equals("f");
        }

        boolean isView()
        {
            return PostgresSchemaDumper.isView(kind);
        }
    }

    /**
     * A column of a table or view, or an attribute of a composite type.
     *
     * @param type the OID of its type
     * @param arrayTypeHeader the header line for its type, or null when it needs none
     * @param expression its default, or how it is generated, or null
     * @param item the line of the CREATE TABLE or CREATE TYPE
     */
    record Column(String quoted, long type, String typeName, @Nullable String arrayTypeHeader, @Nullable String expression, String item, @Nullable String comment)
    {

        Column withoutComment()
        {
            return new Column(quoted, type, typeName, arrayTypeHeader, expression, item, null);
        }
    }

    /**
     * A constraint of a table.
     *
     * @param headers the header lines that the constraint adds above the table
     * @param item the line of the CREATE TABLE, or null when a header line stands for it
     */
    private record Constraint(List<String> headers, @Nullable String item)
    {
    }

    private static List<Table> tables(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut) throws SQLException
    {
        return catalog.inSchemas(TABLES, schemas, PostgresSchemaDumper::table).stream().filter(table -> selects(options, leftOut, table.oid(), table.schema(), table.name(), table.kind())).toList();
    }

    private static Table table(ResultSet row) throws SQLException
    {
        return new Table(row.getLong("oid"), row.getString("nspname"), row.getString("relname"), row.getString("quoted"), row.getString("comment"), row.getString("relkind"),
            row.getString("relpersistence").equals("u"), row.getBoolean("relispartition"), row.getString("partition_bound"), row.getString("partition_key"), row.getString("server"), true);
    }

    /** Whether the dump holds the table or view. */
    private static boolean selects(DumpOptions options, PostgresExtensionObjects leftOut, long oid, String schema, String name, String kind)
    {
        return options.selects(schema, name) && !leftOut.relations().contains(oid) && !(isView(kind) && options.views() == DumpMode.NONE);
    }

    private static boolean isView(String kind)
    {
        return kind.equals("v") || kind.equals("m");
    }

    private static List<SnapshotObject> tableObjects(PostgresCatalog catalog, List<Table> tables, Map<Long, List<Column>> columns) throws SQLException
    {
        List<Long> oids = tables.stream().filter(Table::generated).map(Table::oid).toList();
        Map<Long, List<Constraint>> constraints = catalog.byOid(CONSTRAINTS, oids, PostgresSchemaDumper::constraint);
        Map<Long, List<String>> indexes = catalog.byOid(INDEXES, oids, row -> row.getString("definition"));
        Map<Long, List<String>> parents = catalog.byOid(PARENTS, oids, row -> row.getString("quoted"));

        List<SnapshotObject> result = new ArrayList<>();
        for (Table table : tables) {
            List<Constraint> ofTable = constraints.getOrDefault(table.oid(), List.of());
            List<String> headers = new ArrayList<>(arrayTypeHeaders(columns.getOrDefault(table.oid(), List.of())));
            ofTable.forEach(constraint -> headers.addAll(constraint.headers()));
            if (!table.generated()) {
                headers.add("-- " + PostgresTypeDumper.NOT_GENERATED_HEADER);
            }
            String statement = tableStatement(table, columns.getOrDefault(table.oid(), List.of()), ofTable, indexes.getOrDefault(table.oid(), List.of()),
                parents.getOrDefault(table.oid(), List.of()));
            result.add(new SnapshotObject(table.schema(), table.name(), SnapshotObject.Kind.TABLE, headers, statement));
        }
        return result;
    }

    private static List<SnapshotObject> viewObjects(PostgresCatalog catalog, DumpOptions options, List<Table> views, Map<Long, List<Column>> columns) throws SQLException
    {
        List<Long> oids = views.stream().filter(Table::generated).map(Table::oid).toList();
        Map<Long, List<String>> indexes = catalog.byOid(INDEXES, oids, row -> row.getString("definition"));
        Map<Long, List<String>> selects = options.views() == DumpMode.FULL ? catalog.byOid(SELECTS, oids, row -> row.getString("definition")) : Map.of();

        List<SnapshotObject> result = new ArrayList<>();
        for (Table view : views) {
            List<Column> ofView = columns.getOrDefault(view.oid(), List.of());
            List<String> headers = new ArrayList<>(arrayTypeHeaders(ofView));
            if (options.viewColumnHeader() != ViewColumnHeader.Mode.NEVER) {
                for (Column column : ofView) {
                    headers.add(viewColumnHeader(view.quoted(), column.quoted(), column.typeName()));
                }
                if (ofView.isEmpty()) {
                    headers.add("-- " + NO_COLUMNS_HEADER);
                }
            }
            if (!view.generated()) {
                headers.add("-- " + PostgresTypeDumper.NOT_GENERATED_HEADER);
            }
            String select = options.views() == DumpMode.FULL && view.generated()
                ? Objects.requireNonNull(selects.get(view.oid()), "the select of a view").getFirst()
                : PostgresViewPlaceholder.select(ofView.stream().map(column -> new PostgresViewPlaceholder.Column(column.quoted(), column.typeName())).toList());
            result.add(new SnapshotObject(view.schema(), view.name(), view.kind().equals("v") ? SnapshotObject.Kind.VIEW : SnapshotObject.Kind.MATERIALIZED_VIEW, headers,
                viewStatement(view, select, ofView, indexes.getOrDefault(view.oid(), List.of()))));
        }
        return result;
    }

    static String viewColumnHeader(String view, String column, String type) throws SQLException
    {
        try {
            return ViewColumnHeader.line(column + " " + type);
        } catch (IllegalArgumentException e) {
            throw new SQLException("The view " + view + " has a column whose name or type has a line break in its name, " + column + " " + type
                + ", which the snapshot cannot hold. Exclude the view from the dump, or set the view mode none", e);
        }
    }

    private static String viewStatement(Table view, String select, List<Column> columns, List<String> indexes)
    {
        String kind = view.kind().equals("v") ? "VIEW" : "MATERIALIZED VIEW";
        StringBuilder statement = new StringBuilder("CREATE ").append(kind).append(' ').append(view.quoted()).append(" AS\n")
            .append(select.endsWith(";") ? select.substring(0, select.length() - 1) : select);
        for (Column column : columns) {
            if (column.expression() != null) {
                statement.append(";\nALTER VIEW ").append(view.quoted()).append(" ALTER COLUMN ").append(column.quoted()).append(" SET DEFAULT ").append(column.expression());
            }
        }
        for (String index : indexes) {
            statement.append(";\n").append(index);
        }
        statement.append(comment(kind, view.quoted(), view.comment()));
        statement.append(columnComments(view.quoted(), columns));
        return statement.toString();
    }

    private static Column column(ResultSet row) throws SQLException
    {
        String quoted = row.getString("quoted");
        String expression = row.getString("expression");
        String generated = row.getString("attgenerated");
        String type = PostgresTypeDumper.type(row.getString("formatted_type"), row.getString("qualified_type"), row.getInt("dimensions"));
        StringBuilder item = new StringBuilder(quoted).append(' ').append(type);
        String collation = row.getString("collation");
        if (collation != null) {
            item.append(" COLLATE ").append(collation);
        }
        switch (row.getString("attidentity")) {
            case "a" -> item.append(" GENERATED ALWAYS AS IDENTITY");
            case "d" -> item.append(" GENERATED BY DEFAULT AS IDENTITY");
            default -> {
            }
        }
        if (!generated.isEmpty()) {
            item.append(" GENERATED ALWAYS AS (").append(expression).append(") ").append(generated.equals("v") ? "VIRTUAL" : "STORED");
        }
        if (row.getBoolean("attnotnull")) {
            item.append(" NOT NULL");
        }
        if (expression != null && generated.isEmpty()) {
            // Last, so the reader does not have to parse the expression to find its end.
            item.append(" DEFAULT ").append(expression);
        }
        return new Column(quoted, row.getLong("atttypid"), type, PostgresTypeDumper.arrayTypeHeader(row.getString("qualified_type"), row.getString("array_type")), expression, item.toString(), row.getString("comment"));
    }

    private static Constraint constraint(ResultSet row) throws SQLException
    {
        String name = row.getString("quoted");
        String definition = row.getString("definition");
        if (!row.getString("contype").equals("f")) {
            return new Constraint(List.of(), "CONSTRAINT " + name + " " + definition);
        }
        definition = qualifyReferencedTable(definition, row.getString("referenced"), row.getString("qualified_referenced"));
        List<String> headers = new ArrayList<>();
        if (row.getInt("usable_indexes") > 1) {
            headers.add("-- " + REFERENCES_HEADER + " " + name + " " + row.getString("used_index"));
        }
        if (row.getBoolean("made_by_postgres")) {
            headers.add("-- " + CONSTRAINT_HEADER + " " + name + " " + definition);
            return new Constraint(headers, null);
        }
        return new Constraint(headers, "CONSTRAINT " + name + " " + definition);
    }

    /** A foreign key's definition with the schema of the table it references, which PostgreSQL leaves out when it is on the {@code search_path}. */
    static String qualifyReferencedTable(String definition, String referenced, String qualified)
    {
        String references = " REFERENCES " + referenced + "(";
        int at = definition.indexOf(references);
        if (at < 0) {
            throw new IllegalArgumentException("Not a foreign key that references " + referenced + ": " + definition);
        }
        return definition.substring(0, at) + " REFERENCES " + qualified + "(" + definition.substring(at + references.length());
    }

    private static String tableStatement(Table table, List<Column> columns, List<Constraint> constraints, List<String> indexes, List<String> parents)
    {
        List<String> items = new ArrayList<>();
        columns.forEach(column -> items.add(column.item()));
        for (Constraint constraint : constraints) {
            if (constraint.item() != null) {
                items.add(constraint.item());
            }
        }
        StringBuilder statement = new StringBuilder(table.foreign() ? "CREATE FOREIGN TABLE " : table.unlogged() ? "CREATE UNLOGGED TABLE " : "CREATE TABLE ")
            .append(table.quoted()).append(' ').append(lines(items));
        if (table.partitionKey() != null) {
            statement.append(" PARTITION BY ").append(table.partitionKey());
        }
        if (!parents.isEmpty() && !table.partition()) {
            statement.append(" INHERITS (").append(String.join(", ", parents)).append(')');
        }
        if (table.server() != null) {
            statement.append(" SERVER ").append(table.server());
        }
        for (String index : indexes) {
            statement.append(";\n").append(index);
        }
        if (table.partition()) {
            statement.append(";\nALTER TABLE ONLY ").append(parents.getFirst()).append(" ATTACH PARTITION ").append(table.quoted()).append(' ').append(table.partitionBound());
        }
        statement.append(comment(table.foreign() ? "FOREIGN TABLE" : "TABLE", table.quoted(), table.comment()));
        statement.append(columnComments(table.quoted(), columns));
        return statement.toString();
    }

    /** The header lines for the types of the columns. */
    static List<String> arrayTypeHeaders(List<Column> columns)
    {
        return columns.stream().flatMap(column -> Stream.ofNullable(column.arrayTypeHeader())).distinct().toList();
    }

    /** The items in parentheses, one per line. */
    static String lines(List<String> items)
    {
        return items.isEmpty() ? "()" : "(\n  " + String.join(",\n  ", items) + "\n)";
    }

    /** The comments of the columns of a table, or of the attributes of a composite type. */
    static String columnComments(String quoted, List<Column> columns)
    {
        StringBuilder comments = new StringBuilder();
        for (Column column : columns) {
            comments.append(comment("COLUMN", quoted + "." + column.quoted(), column.comment()));
        }
        return comments.toString();
    }

    /** A {@code COMMENT ON} after another statement, or the empty string when there is no comment. */
    static String comment(String kind, String quoted, @Nullable String comment)
    {
        return comment == null ? "" : ";\nCOMMENT ON " + kind + " " + quoted + " IS " + literal(comment);
    }

    /**
     * A string literal. One with a carriage return is escaped: the reader takes a carriage return and a line feed for the line end that a checkout made
     * of a line feed.
     */
    static String literal(String value)
    {
        String quoted = value.replace("'", "''");
        return value.indexOf('\r') < 0 ? "'" + quoted + "'" : "E'" + quoted.replace("\\", "\\\\").replace("\r", "\\r") + "'";
    }
}
