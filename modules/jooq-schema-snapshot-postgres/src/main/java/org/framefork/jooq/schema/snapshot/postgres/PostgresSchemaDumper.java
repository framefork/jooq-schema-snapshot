package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SchemaDumper;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.jspecify.annotations.Nullable;

/**
 * Dumps a live PostgreSQL schema into the snapshot {@link PostgresDdlReader} reads: the schemas' comments, the sequences, and the tables with their
 * constraints, indexes and comments, as DDL laid out by {@link SnapshotFile}. The output is deterministic: the same schema gives the same bytes.
 *
 * <p>Names of objects and of types outside {@code pg_catalog} come with their schema. Expressions, such as defaults and checks, are the text PostgreSQL
 * prints for them. That text names the objects of the connection's {@code search_path} without their schema, and so does the code jOOQ generates from
 * the same database. The dumper therefore never changes the {@code search_path}.
 *
 * <p>What jOOQ does not read is left out: the options of identity columns and their sequences, storage parameters, triggers, rules, policies, and the
 * comments of indexes and constraints.
 *
 * <p>It dumps no views, functions, procedures or user-defined types.
 *
 * <p>It uses {@code java.sql} only; the caller brings the JDBC driver.
 */
public final class PostgresSchemaDumper implements SchemaDumper
{

    /** Above a table: a foreign key that PostgreSQL made of one into a partitioned table, one per partition, and that no DDL creates. */
    static final String CONSTRAINT_HEADER = "@constraint";

    /** Above a table: the index of the referenced table that a foreign key uses, where several cover its columns. */
    static final String REFERENCES_HEADER = "@references";

    private static final Set<String> DIALECT_OPTIONS = Set.of();

    private static final String SCHEMAS = """
        SELECT nspname, quote_ident(nspname) AS quoted, obj_description(oid, 'pg_namespace') AS comment
        FROM pg_namespace
        WHERE nspname = ANY (?)
        """;

    /** Without the sequences of identity columns, whose sequence depends on the column. */
    private static final String SEQUENCES = """
        SELECT n.nspname, c.relname, quote_ident(n.nspname) || '.' || quote_ident(c.relname) AS quoted, obj_description(c.oid, 'pg_class') AS comment,
            format_type(s.seqtypid, NULL) AS type, s.seqstart, s.seqincrement, s.seqmin, s.seqmax, s.seqcycle
        FROM pg_sequence s
        JOIN pg_class c ON c.oid = s.seqrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?)
            AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'i')
        """;

    /** Ordinary, partitioned and foreign tables. */
    private static final String TABLES = """
        SELECT c.oid, n.nspname, c.relname, quote_ident(n.nspname) || '.' || quote_ident(c.relname) AS quoted, obj_description(c.oid, 'pg_class') AS comment,
            c.relkind, c.relpersistence, c.relispartition, pg_get_expr(c.relpartbound, c.oid) AS partition_bound,
            CASE WHEN c.relkind = 'p' THEN pg_get_partkeydef(c.oid) END AS partition_key,
            (SELECT quote_ident(fs.srvname) FROM pg_foreign_table ft JOIN pg_foreign_server fs ON fs.oid = ft.ftserver WHERE ft.ftrelid = c.oid) AS server
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?) AND c.relkind IN ('r', 'p', 'f')
        """;

    /** The types with the schema of any type outside pg_catalog, and with the dimensions of an array, neither of which format_type prints. */
    private static final String COLUMNS = """
        SELECT a.attrelid, quote_ident(a.attname) AS quoted, col_description(a.attrelid, a.attnum) AS comment,
            format_type(a.atttypid, a.atttypmod) AS formatted_type,
            CASE WHEN en.nspname <> 'pg_catalog' THEN quote_ident(en.nspname) || '.' || quote_ident(e.typname) END AS qualified_type,
            CASE WHEN e.oid <> t.oid THEN greatest(1, a.attndims) ELSE 0 END AS dimensions,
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
        SELECT n.nspname, c.relname, a.attname, pg_get_expr(d.adbin, d.adrelid) AS expression
        FROM pg_attrdef d
        JOIN pg_attribute a ON a.attrelid = d.adrelid AND a.attnum = d.adnum
        JOIN pg_class c ON c.oid = d.adrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?)
        """;

    private static final String OBJECT_NAMES = """
        SELECT n.nspname, c.relname
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ANY (?)
            AND (
                c.relkind IN ('r', 'p', 'f')
                OR (c.relkind = 'S' AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'i'))
            )
        """;

    @Override
    public String dump(Connection connection, DumpOptions options) throws SQLException
    {
        options.requireKnownDialectOptions(PostgresSnapshotDialect.ID, DIALECT_OPTIONS);
        List<String> schemas = options.schemas().isEmpty() ? defaultSchemas(connection) : options.schemas();
        List<SnapshotObject> objects = new ArrayList<>();
        objects.addAll(schemas(connection, schemas));
        objects.addAll(sequences(connection, schemas, options));
        objects.addAll(tables(connection, schemas, options));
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
     * The qualified names ({@code schema.name}) of the tables and sequences of the schemas, the objects {@link #dump} dumps when no include or exclude
     * pattern applies, without reading their definitions.
     */
    public static SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return new TreeSet<>(inSchemas(connection, OBJECT_NAMES, schemas, row -> row.getString("nspname") + "." + row.getString("relname")));
    }

    private static List<SnapshotObject> schemas(Connection connection, List<String> schemas) throws SQLException
    {
        return inSchemas(connection, SCHEMAS, schemas, row -> {
            String name = row.getString("nspname");
            String statement = "CREATE SCHEMA IF NOT EXISTS " + row.getString("quoted") + comment("SCHEMA", row.getString("quoted"), row.getString("comment"));
            return SnapshotObject.of(SnapshotObject.Kind.SCHEMA, name, name, statement);
        });
    }

    private static List<SnapshotObject> sequences(Connection connection, List<String> schemas, DumpOptions options) throws SQLException
    {
        Set<PostgresName> hidden = sequencesHiddenByTablesLeftOut(connection, schemas, options);
        List<SnapshotObject> sequences = inSchemas(connection, SEQUENCES, schemas, row -> {
            String statement = "CREATE SEQUENCE " + row.getString("quoted") + " AS " + row.getString("type")
                + " START " + row.getLong("seqstart") + " INCREMENT " + row.getLong("seqincrement")
                + " MINVALUE " + row.getLong("seqmin") + " MAXVALUE " + row.getLong("seqmax") + (row.getBoolean("seqcycle") ? " CYCLE" : "")
                + comment("SEQUENCE", row.getString("quoted"), row.getString("comment"));
            return SnapshotObject.of(SnapshotObject.Kind.SEQUENCE, row.getString("nspname"), row.getString("relname"), statement);
        });
        return sequences.stream()
            .filter(sequence -> options.selects(sequence.schema(), sequence.name()) && !hidden.contains(new PostgresName(sequence.schema(), sequence.name())))
            .toList();
    }

    /**
     * jOOQ hides the sequence of a serial column because of the column's default (see {@link SerialSequence}), also when its configuration excludes the
     * column's table. The reader cannot see that in a file without the table, so the sequence goes with the table.
     */
    private static Set<PostgresName> sequencesHiddenByTablesLeftOut(Connection connection, List<String> schemas, DumpOptions options) throws SQLException
    {
        Set<PostgresName> hidden = new HashSet<>();
        inSchemas(connection, DEFAULTS, schemas, row -> {
            PostgresName table = new PostgresName(row.getString("nspname"), row.getString("relname"));
            return options.selects(table.schema(), table.name())
                || SerialSequence.hiddenBy(table, row.getString("attname"), row.getString("expression")).map(hidden::add).orElse(false);
        });
        return hidden;
    }

    /** A table of {@link #TABLES}. */
    private record Table(long oid, String schema, String name, String quoted, @Nullable String comment, String kind, boolean unlogged, boolean partition,
        @Nullable String partitionBound, @Nullable String partitionKey, @Nullable String server)
    {

        boolean foreign()
        {
            return kind.equals("f");
        }
    }

    /**
     * A column of a table.
     *
     * @param item the line of the CREATE TABLE
     */
    private record Column(String quoted, String item, @Nullable String comment)
    {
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

    private static List<SnapshotObject> tables(Connection connection, List<String> schemas, DumpOptions options) throws SQLException
    {
        List<Table> tables = inSchemas(connection, TABLES, schemas, row -> new Table(row.getLong("oid"), row.getString("nspname"), row.getString("relname"), row.getString("quoted"),
                row.getString("comment"), row.getString("relkind"), row.getString("relpersistence").equals("u"), row.getBoolean("relispartition"),
                row.getString("partition_bound"), row.getString("partition_key"), row.getString("server")))
            .stream().filter(table -> options.selects(table.schema(), table.name())).toList();

        Map<Long, List<Column>> columns = byTable(connection, COLUMNS, tables, PostgresSchemaDumper::column);
        Map<Long, List<Constraint>> constraints = byTable(connection, CONSTRAINTS, tables, PostgresSchemaDumper::constraint);
        Map<Long, List<String>> indexes = byTable(connection, INDEXES, tables, row -> row.getString("definition"));
        Map<Long, List<String>> parents = byTable(connection, PARENTS, tables, row -> row.getString("quoted"));

        List<SnapshotObject> result = new ArrayList<>();
        for (Table table : tables) {
            List<Constraint> ofTable = constraints.getOrDefault(table.oid(), List.of());
            List<String> headers = ofTable.stream().flatMap(constraint -> constraint.headers().stream()).toList();
            String statement = tableStatement(table, columns.getOrDefault(table.oid(), List.of()), ofTable, indexes.getOrDefault(table.oid(), List.of()),
                parents.getOrDefault(table.oid(), List.of()));
            result.add(new SnapshotObject(table.schema(), table.name(), SnapshotObject.Kind.TABLE, headers, statement));
        }
        return result;
    }

    private static Column column(ResultSet row) throws SQLException
    {
        String quoted = row.getString("quoted");
        String expression = row.getString("expression");
        String generated = row.getString("attgenerated");
        StringBuilder item = new StringBuilder(quoted).append(' ')
            .append(type(row.getString("formatted_type"), row.getString("qualified_type"), row.getInt("dimensions")));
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
        return new Column(quoted, item.toString(), row.getString("comment"));
    }

    /**
     * A column's type.
     *
     * @param formatted the type as {@code format_type} prints it, with its arguments, and without a schema that is on the {@code search_path}
     * @param qualified the name of the type, or of the elements of an array, with its schema; null for a built-in type
     * @param dimensions the number of dimensions of an array, 0 for any other type
     */
    static String type(String formatted, @Nullable String qualified, int dimensions)
    {
        String element = dimensions > 0 && formatted.endsWith("[]") ? formatted.substring(0, formatted.length() - 2) : formatted;
        if (qualified != null) {
            element = qualified + (element.endsWith(")") ? element.substring(element.lastIndexOf('(')) : "");
        }
        return element + "[]".repeat(dimensions);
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
            .append(table.quoted()).append(items.isEmpty() ? " ()" : " (\n  " + String.join(",\n  ", items) + "\n)");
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
        for (Column column : columns) {
            statement.append(comment("COLUMN", table.quoted() + "." + column.quoted(), column.comment()));
        }
        return statement.toString();
    }

    /** A {@code COMMENT ON} after another statement, or the empty string when there is no comment. */
    private static String comment(String kind, String quoted, @Nullable String comment)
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

    private interface RowMapper<T>
    {

        T map(ResultSet row) throws SQLException;
    }

    /** The rows of a query with one parameter, the schemas. */
    private static <T> List<T> inSchemas(Connection connection, String sql, List<String> schemas, RowMapper<T> mapper) throws SQLException
    {
        List<T> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("text", schemas.toArray()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(mapper.map(rows));
                }
            }
        }
        return result;
    }

    /** The rows of a query with one parameter, the OIDs of the tables, by the OID in their first column. */
    private static <T> Map<Long, List<T>> byTable(Connection connection, String sql, List<Table> tables, RowMapper<T> mapper) throws SQLException
    {
        Map<Long, List<T>> result = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("oid", tables.stream().map(Table::oid).toArray()));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.computeIfAbsent(rows.getLong(1), oid -> new ArrayList<>()).add(mapper.map(rows));
                }
            }
        }
        return result;
    }
}
