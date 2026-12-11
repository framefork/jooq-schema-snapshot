package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.jspecify.annotations.Nullable;

/** The user-defined types' part of {@link PostgresSchemaDumper}: enums, composite types and domains. */
final class PostgresTypeDumper
{

    /** Above a domain that is in the file only because a column or another domain is of it, and that jOOQ generates nothing for. */
    static final String NOT_GENERATED_HEADER = "@not-generated";

    /**
     * Above what has a column or base type of arrays: the type of their elements, and the name of the array type, when that is not {@code _<type>}. jOOQ
     * shows the name in the code.
     */
    static final String ARRAY_TYPE_HEADER = "@array-type";

    private static final String SELECT_TYPES = """
        SELECT t.oid, n.nspname, t.typname, quote_ident(n.nspname) || '.' || quote_ident(t.typname) AS quoted, obj_description(t.oid, 'pg_type') AS comment,
            t.typtype, t.typrelid
        FROM pg_type t
        JOIN pg_namespace n ON n.oid = t.typnamespace
        LEFT JOIN pg_class c ON c.oid = t.typrelid
        """;

    /** Enums and composite types, without the row types of tables. */
    private static final String TYPES = SELECT_TYPES + "WHERE n.nspname = ANY (?) AND (t.typtype = 'e' OR (t.typtype = 'c' AND c.relkind = 'c'))";

    /** Composite types by the OIDs of their relations. */
    private static final String COMPOSITES = SELECT_TYPES.replace("SELECT t.oid,", "SELECT c.oid,") + "WHERE c.oid = ANY (?) AND c.relkind = 'c'";

    /** The range types, whose multirange types can be in another schema. */
    private static final String RANGES = """
        SELECT t.oid, n.nspname, t.typname, quote_ident(n.nspname) || '.' || quote_ident(t.typname) AS quoted, obj_description(t.oid, 'pg_type') AS comment, r.rngsubtype,
            m.typname AS multirange_name, quote_ident(mn.nspname) || '.' || quote_ident(m.typname) AS quoted_multirange,
            CASE WHEN a.typname <> '_' || t.typname THEN quote_ident(a.typname) END AS array_type
        FROM pg_range r
        JOIN pg_type t ON t.oid = r.rngtypid
        JOIN pg_namespace n ON n.oid = t.typnamespace
        JOIN pg_type m ON m.oid = r.rngmultitypid
        JOIN pg_namespace mn ON mn.oid = m.typnamespace
        JOIN pg_type a ON a.oid = t.typarray
        WHERE n.nspname = ANY (?)
        """;

    /** A type without arguments, with the schema of any type outside pg_catalog. */
    private static final String TYPE_NAMES = """
        SELECT t.oid, t.typname, t.typtype = 'p' AS pseudo, format_type(t.oid, NULL) AS formatted_type,
            CASE WHEN en.nspname <> 'pg_catalog' THEN quote_ident(en.nspname) || '.' || quote_ident(e.typname) END AS qualified_type,
            CASE WHEN e.oid <> t.oid THEN 1 ELSE 0 END AS dimensions,
            CASE WHEN e.oid <> t.oid AND t.typname <> '_' || e.typname THEN quote_ident(t.typname) END AS array_type
        FROM pg_type t
        JOIN pg_type e ON e.oid = CASE WHEN EXISTS (SELECT FROM pg_type x WHERE x.oid = t.typelem AND x.typarray = t.oid) THEN t.typelem ELSE t.oid END
        JOIN pg_namespace en ON en.oid = e.typnamespace
        WHERE t.oid = ANY (?)
        """;

    private static final String LABELS = """
        SELECT enumtypid, enumlabel
        FROM pg_enum
        WHERE enumtypid = ANY (?)
        ORDER BY enumtypid, enumsortorder
        """;

    /** Of every schema. The base type comes with the schema of any type outside pg_catalog, and with the dimensions of an array. */
    private static final String DOMAINS = """
        SELECT t.oid, n.nspname, t.typname, quote_ident(n.nspname) || '.' || quote_ident(t.typname) AS quoted, obj_description(t.oid, 'pg_type') AS comment,
            t.typbasetype, format_type(t.typbasetype, t.typtypmod) AS formatted_type,
            CASE WHEN en.nspname <> 'pg_catalog' THEN quote_ident(en.nspname) || '.' || quote_ident(e.typname) END AS qualified_type,
            CASE WHEN e.oid <> b.oid THEN greatest(1, t.typndims) ELSE 0 END AS dimensions,
            CASE WHEN t.typcollation <> b.typcollation THEN quote_ident(cn.nspname) || '.' || quote_ident(co.collname) END AS collation,
            CASE WHEN e.oid <> b.oid AND b.typname <> '_' || e.typname THEN quote_ident(b.typname) END AS array_type,
            t.typnotnull, t.typdefault
        FROM pg_type t
        JOIN pg_namespace n ON n.oid = t.typnamespace
        JOIN pg_type b ON b.oid = t.typbasetype
        JOIN pg_type e ON e.oid = CASE WHEN EXISTS (SELECT FROM pg_type x WHERE x.oid = b.typelem AND x.typarray = b.oid) THEN b.typelem ELSE b.oid END
        JOIN pg_namespace en ON en.oid = e.typnamespace
        LEFT JOIN pg_collation co ON co.oid = t.typcollation
        LEFT JOIN pg_namespace cn ON cn.oid = co.collnamespace
        WHERE t.typtype = 'd'
        """;

    private static final String CHECKS = """
        SELECT contypid, 'CONSTRAINT ' || quote_ident(conname) || ' ' || pg_get_constraintdef(oid) AS definition
        FROM pg_constraint
        WHERE contypid = ANY (?) AND contype = 'c'
        ORDER BY contypid, conname
        """;

    private PostgresTypeDumper()
    {
    }

    /**
     * An enum or a composite type.
     *
     * @param generated whether jOOQ generates it, or only reads its attributes for a function that returns rows of it
     */
    record Type(long oid, String schema, String name, String quoted, @Nullable String comment, boolean composite, long relation, boolean generated)
    {
    }

    /**
     * The type of a parameter or the result of a routine.
     *
     * @param name its name in {@code pg_type}
     * @param sql its name in SQL
     * @param pseudo whether it is a pseudo-type, such as {@code void}
     */
    record TypeName(String name, String sql, boolean pseudo, @Nullable String arrayTypeHeader)
    {
    }

    /** The types by their OIDs. */
    static Map<Long, TypeName> typeNames(PostgresCatalog catalog, Collection<Long> oids) throws SQLException
    {
        Map<Long, TypeName> result = new HashMap<>();
        catalog.byOid(TYPE_NAMES, oids, row -> new TypeName(row.getString("typname"), type(row.getString("formatted_type"), row.getString("qualified_type"), row.getInt("dimensions")),
            row.getBoolean("pseudo"), arrayTypeHeader(row.getString("qualified_type"), row.getString("array_type")))).forEach((oid, names) -> result.put(oid, names.getFirst()));
        return result;
    }

    /** The enums and composite types the options select. */
    static List<Type> types(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut) throws SQLException
    {
        return catalog.inSchemas(TYPES, schemas, row -> type(row, row.getString("comment"), true)).stream()
            .filter(type -> options.selects(type.schema(), type.name()) && !leftOut.types().contains(type.oid())).toList();
    }

    /** The composite types among these relations, of which the reader needs only the attributes. */
    static List<Type> typesNotGenerated(PostgresCatalog catalog, Collection<Long> relations) throws SQLException
    {
        return catalog.byOid(COMPOSITES, relations, row -> type(row, null, false)).values().stream().flatMap(List::stream).toList();
    }

    private static Type type(ResultSet row, @Nullable String comment, boolean generated) throws SQLException
    {
        return new Type(row.getLong(1), row.getString("nspname"), row.getString("typname"), row.getString("quoted"), comment, row.getString("typtype").equals("c"),
            row.getLong("typrelid"), generated);
    }

    private record Range(long oid, String schema, String name, String quoted, @Nullable String comment, long subtype, String multirangeName, String quotedMultirange,
        @Nullable String arrayType)
    {
    }

    /**
     * The range types, of which jOOQ reads only the functions that PostgreSQL creates with them, so none in a dump without routines. A range type of which
     * jOOQ reads only the functions of the multirange type is not generated, and one the other way round does not say its multirange type.
     */
    static List<SnapshotObject> ranges(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut) throws SQLException
    {
        if (options.routines() == DumpMode.NONE) {
            return List.of();
        }
        List<Range> ranges = catalog.inSchemas(RANGES, schemas, row -> new Range(row.getLong("oid"), row.getString("nspname"), row.getString("typname"), row.getString("quoted"), row.getString("comment"),
            row.getLong("rngsubtype"), row.getString("multirange_name"), row.getString("quoted_multirange"), row.getString("array_type")));
        Map<Long, TypeName> subtypes = typeNames(catalog, ranges.stream().map(Range::subtype).toList());
        List<SnapshotObject> result = new ArrayList<>();
        for (Range range : ranges) {
            boolean generated = options.selects(range.schema(), range.name());
            // PostgreSQL creates the functions of the multirange type in the schema of the range type.
            boolean multirangeGenerated = options.selects(range.schema(), range.multirangeName());
            if (leftOut.types().contains(range.oid()) || (!generated && !multirangeGenerated)) {
                continue;
            }
            TypeName subtype = Objects.requireNonNull(subtypes.get(range.subtype()), "the subtype of a range type");
            List<String> headers = new ArrayList<>();
            for (String header : new @Nullable String[] {subtype.arrayTypeHeader(), arrayTypeHeader(range.quoted(), range.arrayType()), generated ? null : "-- " + NOT_GENERATED_HEADER}) {
                if (header != null) {
                    headers.add(header);
                }
            }
            String statement = "CREATE TYPE " + range.quoted() + " AS RANGE (SUBTYPE = " + subtype.sql()
                + (multirangeGenerated ? ", MULTIRANGE_TYPE_NAME = " + range.quotedMultirange() : "") + ")"
                + (generated ? PostgresSchemaDumper.comment("TYPE", range.quoted(), range.comment()) : "");
            result.add(new SnapshotObject(range.schema(), range.name(), SnapshotObject.Kind.TYPE, headers, statement));
        }
        return result;
    }

    /** @param columns the columns of the composite types, by the OIDs of their relations */
    static List<SnapshotObject> objects(PostgresCatalog catalog, List<Type> types, Map<Long, List<PostgresSchemaDumper.Column>> columns) throws SQLException
    {
        Map<Long, List<String>> labels = catalog.byOid(LABELS, types.stream().map(Type::oid).toList(), row -> PostgresSchemaDumper.literal(row.getString("enumlabel")));
        List<SnapshotObject> result = new ArrayList<>();
        for (Type type : types) {
            List<PostgresSchemaDumper.Column> attributes = columns.getOrDefault(type.relation(), List.of());
            String definition = type.composite()
                ? PostgresSchemaDumper.lines(attributes.stream().map(PostgresSchemaDumper.Column::item).toList())
                : "ENUM (" + String.join(", ", labels.getOrDefault(type.oid(), List.of())) + ")";
            StringBuilder statement = new StringBuilder("CREATE TYPE ").append(type.quoted()).append(" AS ").append(definition)
                .append(PostgresSchemaDumper.comment("TYPE", type.quoted(), type.comment()));
            if (type.composite() && type.generated()) {
                statement.append(PostgresSchemaDumper.columnComments(type.quoted(), attributes));
            }
            List<String> headers = new ArrayList<>(PostgresSchemaDumper.arrayTypeHeaders(attributes));
            if (!type.generated()) {
                headers.add("-- " + NOT_GENERATED_HEADER);
            }
            result.add(new SnapshotObject(type.schema(), type.name(), SnapshotObject.Kind.TYPE, headers, statement.toString()));
        }
        return result;
    }

    private record Domain(long oid, String schema, String name, String quoted, @Nullable String comment, long baseType, String type, @Nullable String collation, boolean notNull,
        @Nullable String defaultValue, @Nullable String arrayTypeHeader)
    {
    }

    /**
     * The domains the options select, and the other domains that those or the dumped columns are of. The reader needs these, since jOOQ generates a column
     * of a domain that it does not generate with the domain's base type.
     *
     * @param usedTypes the OIDs of the types of the dumped columns
     */
    static List<SnapshotObject> domains(PostgresCatalog catalog, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut, Collection<Long> usedTypes)
        throws SQLException
    {
        Map<Long, Domain> all = new TreeMap<>();
        catalog.all(DOMAINS, PostgresTypeDumper::domain).forEach(domain -> all.put(domain.oid(), domain));

        Map<Long, Domain> dumped = new HashMap<>();
        Deque<Long> found = new ArrayDeque<>(usedTypes);
        all.values().stream().filter(domain -> generated(domain, schemas, options, leftOut)).map(Domain::oid).forEach(found::add);
        while (!found.isEmpty()) {
            Domain domain = all.get(found.remove());
            if (domain != null && dumped.putIfAbsent(domain.oid(), domain) == null) {
                found.add(domain.baseType());
            }
        }

        Map<Long, List<String>> checks = catalog.byOid(CHECKS, dumped.keySet(), row -> row.getString("definition"));
        List<SnapshotObject> result = new ArrayList<>();
        for (Domain domain : dumped.values()) {
            result.add(object(domain, generated(domain, schemas, options, leftOut), checks.getOrDefault(domain.oid(), List.of())));
        }
        return result;
    }

    private static Domain domain(ResultSet row) throws SQLException
    {
        return new Domain(row.getLong("oid"), row.getString("nspname"), row.getString("typname"), row.getString("quoted"), row.getString("comment"), row.getLong("typbasetype"),
            type(row.getString("formatted_type"), row.getString("qualified_type"), row.getInt("dimensions")), row.getString("collation"), row.getBoolean("typnotnull"),
            row.getString("typdefault"), arrayTypeHeader(row.getString("qualified_type"), row.getString("array_type")));
    }

    private static boolean generated(Domain domain, List<String> schemas, DumpOptions options, PostgresExtensionObjects leftOut)
    {
        return schemas.contains(domain.schema()) && options.selects(domain.schema(), domain.name()) && !leftOut.types().contains(domain.oid());
    }

    private static SnapshotObject object(Domain domain, boolean generated, List<String> checks)
    {
        List<String> headers = new ArrayList<>();
        if (domain.arrayTypeHeader() != null) {
            headers.add(domain.arrayTypeHeader());
        }
        if (!generated) {
            headers.add("-- " + NOT_GENERATED_HEADER);
        }
        StringBuilder statement = new StringBuilder("CREATE DOMAIN ").append(domain.quoted()).append(" AS ").append(domain.type());
        if (domain.collation() != null) {
            statement.append(" COLLATE ").append(domain.collation());
        }
        if (domain.notNull()) {
            statement.append(" NOT NULL");
        }
        for (String check : checks) {
            statement.append("\n  ").append(check);
        }
        if (domain.defaultValue() != null) {
            // Last, so the reader does not have to parse the expression to find its end.
            statement.append("\n  DEFAULT ").append(domain.defaultValue());
        }
        if (generated) {
            statement.append(PostgresSchemaDumper.comment("DOMAIN", domain.quoted(), domain.comment()));
        }
        return new SnapshotObject(domain.schema(), domain.name(), SnapshotObject.Kind.DOMAIN, headers, statement.toString());
    }

    /**
     * @param qualified the name of the type of the elements, with its schema
     * @param arrayType the quoted name of the array type, or null when it is the usual one or there is none
     */
    static @Nullable String arrayTypeHeader(@Nullable String qualified, @Nullable String arrayType)
    {
        return qualified == null || arrayType == null ? null : "-- " + ARRAY_TYPE_HEADER + " " + qualified + " " + arrayType;
    }

    /**
     * The type of a column or the base type of a domain.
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
}
