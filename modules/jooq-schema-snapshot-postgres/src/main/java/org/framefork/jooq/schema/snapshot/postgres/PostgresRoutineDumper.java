package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.jspecify.annotations.Nullable;

/**
 * Dumps functions, procedures and aggregates for {@link PostgresSchemaDumper}.
 *
 * <p>The signature is put together from {@code pg_proc}, not taken from {@code pg_get_functiondef}, which leaves out the schema of a type that is on the
 * {@code search_path}.
 */
final class PostgresRoutineDumper
{

    /** Above a routine that shares its name with others: jOOQ's number of it, which follows the OIDs. */
    static final String OVERLOAD_HEADER = "@overload";

    /** Above one of several functions of a name that return rows: jOOQ generates this one as a table. It is the first one by the text of the parameters. */
    static final String TABLE_HEADER = "@table";

    /** Above an aggregate: the type it returns, which its DDL does not state. */
    static final String RETURNS_HEADER = "@returns";

    /** The body that stands for one left out of the dump. */
    private static final String PLACEHOLDER = " LANGUAGE plpgsql AS $$BEGIN RAISE EXCEPTION 'body not dumped'; END$$";

    /**
     * The placeholder for the signatures PL/pgSQL refuses. PostgreSQL does not check the parameters of an internal function, and this one, the input function
     * of the type {@code "any"}, fails whatever it is called with. Loading it takes a superuser, as it did to create a function of most such signatures.
     */
    private static final String INTERNAL_PLACEHOLDER = " LANGUAGE internal AS $$any_in$$";

    /** The pseudo-types that PL/pgSQL takes as parameters, besides the polymorphic ones, and the ones it only returns. */
    private static final String PLPGSQL_PARAMETER = "record";
    private static final Set<String> PLPGSQL_RESULTS = Set.of("void", "trigger", "event_trigger");

    /**
     * The routines, without the constructor functions that PostgreSQL creates with a range type. The numbers count these too, and trigger functions, since
     * {@link PostgresSnapshotDatabase} knows which ones jOOQ leaves out. {@code row_relation} is the table, view or composite type whose columns jOOQ reads
     * as the ones of a function that returns rows.
     */
    private static final String ROUTINES = """
        SELECT r.*
        FROM (
            SELECT p.oid, n.nspname, p.proname, quote_ident(n.nspname) || '.' || quote_ident(p.proname) AS quoted, obj_description(p.oid, 'pg_proc') AS comment,
                p.prokind, p.proretset, p.prorettype,
                count(*) OVER same_name AS overloads, row_number() OVER (same_name ORDER BY nameconcatoid(p.proname, p.oid)) AS overload,
                count(*) OVER same_table AS table_overloads, row_number() OVER (same_table ORDER BY pg_get_function_arguments(p.oid)) AS table_overload,
                CASE WHEN p.proretset AND NOT coalesce(p.proargmodes && '{o,t}', false) AND c.relkind IN ('r', 'p', 'f', 'v', 'c') THEN c.oid ELSE 0 END AS row_relation,
                quote_ident(sn.nspname) || '.' || quote_ident(s.proname) AS sfunc, a.aggtranstype,
                quote_ident(fn.nspname) || '.' || quote_ident(f.proname) AS finalfunc, a.agginitval
            FROM pg_proc p
            JOIN pg_namespace n ON n.oid = p.pronamespace
            JOIN pg_type t ON t.oid = p.prorettype
            LEFT JOIN pg_class c ON c.oid = t.typrelid
            LEFT JOIN pg_aggregate a ON a.aggfnoid = p.oid
            LEFT JOIN pg_proc s ON s.oid = a.aggtransfn
            LEFT JOIN pg_namespace sn ON sn.oid = s.pronamespace
            LEFT JOIN pg_proc f ON f.oid = a.aggfinalfn
            LEFT JOIN pg_namespace fn ON fn.oid = f.pronamespace
            WHERE n.nspname = ANY (?)
            WINDOW same_name AS (PARTITION BY p.pronamespace, p.proname), same_table AS (PARTITION BY p.pronamespace, p.proname, p.proretset)
        ) r
        WHERE NOT EXISTS (
            SELECT FROM pg_depend d
            WHERE d.classid = 'pg_proc'::regclass AND d.objid = r.oid AND d.refclassid = 'pg_type'::regclass AND d.deptype = 'i'
        )
        """;

    private static final String PARAMETERS = """
        SELECT p.oid, quote_ident(nullif(p.proargnames[u.position::int], '')) AS quoted, coalesce(p.proargmodes[u.position::int], 'i') AS mode, u.type,
            pg_get_function_arg_default(p.oid, u.position::int) AS default_value
        FROM pg_proc p
        CROSS JOIN LATERAL unnest(coalesce(p.proallargtypes, p.proargtypes::oid[])) WITH ORDINALITY AS u (type, position)
        WHERE p.oid = ANY (?)
        ORDER BY p.oid, u.position
        """;

    private static final String DEFINITIONS = """
        SELECT oid, pg_get_functiondef(oid) AS definition, pg_get_function_arguments(oid) AS arguments, pg_get_function_result(oid) AS result,
            pg_get_function_sqlbody(oid) AS sql_body
        FROM pg_proc
        WHERE oid = ANY (?)
        """;

    private PostgresRoutineDumper()
    {
    }

    /** @param rowRelation the OID of the table, view or composite type that the function returns rows of, or 0 */
    record Routine(long oid, String schema, String name, String quoted, @Nullable String comment, String kind, boolean returnsSet, long returnType, List<String> headers,
        long rowRelation, @Nullable Aggregate aggregate)
    {

        String type()
        {
            return switch (kind) {
                case "a" -> "AGGREGATE";
                case "p" -> "PROCEDURE";
                default -> "FUNCTION";
            };
        }
    }

    private record Aggregate(String stateFunction, long stateType, @Nullable String finalFunction, @Nullable String initialValue)
    {
    }

    /** @param mode the letter of {@code pg_proc.proargmodes} */
    private record Parameter(@Nullable String quoted, String mode, long type, @Nullable String defaultValue)
    {

        boolean isInput()
        {
            return mode.equals("i") || mode.equals("b") || mode.equals("v");
        }
    }

    /** The routines the options select. */
    static List<Routine> routines(PostgresCatalog catalog, List<String> schemas, DumpOptions options) throws SQLException
    {
        if (options.routines() == DumpMode.NONE) {
            return List.of();
        }
        return catalog.inSchemas(ROUTINES, schemas, PostgresRoutineDumper::routine).stream().filter(routine -> options.selects(routine.schema(), routine.name())).toList();
    }

    private static Routine routine(ResultSet row) throws SQLException
    {
        String stateFunction = row.getString("sfunc");
        boolean returnsSet = row.getBoolean("proretset");
        List<String> headers = new ArrayList<>();
        if (row.getInt("overloads") > 1) {
            headers.add("-- " + OVERLOAD_HEADER + " " + row.getInt("overload"));
        }
        if (returnsSet && row.getInt("table_overloads") > 1 && row.getInt("table_overload") == 1) {
            headers.add("-- " + TABLE_HEADER);
        }
        return new Routine(row.getLong("oid"), row.getString("nspname"), row.getString("proname"), row.getString("quoted"), row.getString("comment"), row.getString("prokind"),
            returnsSet, row.getLong("prorettype"), headers, row.getLong("row_relation"),
            stateFunction == null ? null : new Aggregate(stateFunction, row.getLong("aggtranstype"), row.getString("finalfunc"), row.getString("agginitval")));
    }

    static List<SnapshotObject> objects(PostgresCatalog catalog, List<Routine> routines, DumpOptions options) throws SQLException
    {
        List<Long> oids = routines.stream().map(Routine::oid).toList();
        Map<Long, List<Parameter>> parameters = catalog.byOid(PARAMETERS, oids,
            row -> new Parameter(row.getString("quoted"), row.getString("mode"), row.getLong("type"), row.getString("default_value")));
        Set<Long> typeOids = new HashSet<>();
        parameters.values().forEach(list -> list.forEach(parameter -> typeOids.add(parameter.type())));
        for (Routine routine : routines) {
            typeOids.add(routine.returnType());
            if (routine.aggregate() != null) {
                typeOids.add(routine.aggregate().stateType());
            }
        }
        Map<Long, PostgresTypeDumper.TypeName> types = PostgresTypeDumper.typeNames(catalog, typeOids);
        Map<Long, List<String>> code = options.routines() == DumpMode.FULL
            ? catalog.byOid(DEFINITIONS, routines.stream().filter(routine -> routine.aggregate() == null).map(Routine::oid).toList(), PostgresRoutineDumper::code)
            : Map.of();

        List<SnapshotObject> result = new ArrayList<>();
        for (Routine routine : routines) {
            List<Parameter> ofRoutine = parameters.getOrDefault(routine.oid(), List.of());
            List<String> inputTypes = ofRoutine.stream().filter(Parameter::isInput).map(parameter -> type(types, parameter.type()).sql()).toList();
            String signature = routine.aggregate() != null && inputTypes.isEmpty() ? "(*)" : "(" + String.join(", ", inputTypes) + ")";
            List<String> headers = new ArrayList<>(arrayTypeHeaders(routine, ofRoutine, types));
            headers.addAll(routine.headers());
            String statement;
            if (routine.aggregate() != null) {
                headers.add("-- " + RETURNS_HEADER + " " + type(types, routine.returnType()).sql());
                statement = aggregateStatement(routine, routine.aggregate(), ofRoutine, types);
            } else {
                List<String> definition = code.get(routine.oid());
                statement = declaration(routine, ofRoutine, types) + (definition == null ? placeholder(routine, ofRoutine, types) : "\n" + definition.getFirst());
            }
            result.add(new SnapshotObject(routine.schema(), routine.name() + signature, routine.kind().equals("p") ? SnapshotObject.Kind.PROCEDURE : SnapshotObject.Kind.FUNCTION,
                headers, statement + PostgresSchemaDumper.comment(routine.type(), routine.quoted() + signature, routine.comment())));
        }
        return result;
    }

    private static PostgresTypeDumper.TypeName type(Map<Long, PostgresTypeDumper.TypeName> types, long oid)
    {
        return Objects.requireNonNull(types.get(oid), "a type of a routine");
    }

    private static Set<String> arrayTypeHeaders(Routine routine, List<Parameter> parameters, Map<Long, PostgresTypeDumper.TypeName> types)
    {
        Set<String> headers = new LinkedHashSet<>();
        List<Long> oids = new ArrayList<>(parameters.stream().map(Parameter::type).toList());
        oids.add(routine.returnType());
        for (long oid : oids) {
            String header = type(types, oid).arrayTypeHeader();
            if (header != null) {
                headers.add(header);
            }
        }
        return headers;
    }

    /** A function or procedure up to what it returns. */
    private static String declaration(Routine routine, List<Parameter> parameters, Map<Long, PostgresTypeDumper.TypeName> types)
    {
        StringBuilder result = new StringBuilder("CREATE ").append(routine.type()).append(' ').append(routine.quoted())
            .append(parameters.stream().filter(parameter -> !parameter.mode().equals("t")).map(parameter -> item(parameter, types)).collect(Collectors.joining(", ", "(", ")")));
        if (!routine.kind().equals("p")) {
            List<String> columns = parameters.stream().filter(parameter -> parameter.mode().equals("t")).map(parameter -> item(parameter, types)).toList();
            result.append(" RETURNS ").append(!columns.isEmpty() ? "TABLE(" + String.join(", ", columns) + ")" : (routine.returnsSet() ? "SETOF " : "") + type(types, routine.returnType()).sql());
        }
        return result.toString();
    }

    private static String item(Parameter parameter, Map<Long, PostgresTypeDumper.TypeName> types)
    {
        String mode = switch (parameter.mode()) {
            case "o" -> "OUT ";
            case "b" -> "INOUT ";
            case "v" -> "VARIADIC ";
            default -> "";
        };
        return mode + (parameter.quoted() == null ? "" : parameter.quoted() + " ") + type(types, parameter.type()).sql()
            + (parameter.defaultValue() == null ? "" : " DEFAULT " + parameter.defaultValue());
    }

    /** An aggregate with what it takes to create one. Its other options are left out, the ORDER BY of an ordered-set aggregate among them. */
    private static String aggregateStatement(Routine routine, Aggregate aggregate, List<Parameter> parameters, Map<Long, PostgresTypeDumper.TypeName> types)
    {
        return "CREATE AGGREGATE " + routine.quoted()
            + (parameters.isEmpty() ? "(*)" : parameters.stream().map(parameter -> item(parameter, types)).collect(Collectors.joining(", ", "(", ")")))
            + " (SFUNC = " + aggregate.stateFunction() + ", STYPE = " + type(types, aggregate.stateType()).sql()
            + (aggregate.finalFunction() == null ? "" : ", FINALFUNC = " + aggregate.finalFunction())
            + (aggregate.initialValue() == null ? "" : ", INITCOND = " + PostgresSchemaDumper.literal(aggregate.initialValue())) + ")";
    }

    private static String placeholder(Routine routine, List<Parameter> parameters, Map<Long, PostgresTypeDumper.TypeName> types)
    {
        // A function in SQL can have a parameter and a result column of one name, one in PL/pgSQL cannot.
        Set<String> names = new HashSet<>();
        boolean refused = parameters.stream().map(Parameter::quoted).anyMatch(name -> name != null && !names.add(name))
            || parameters.stream().anyMatch(parameter -> !isPlpgsqlParameter(type(types, parameter.type())))
            || !(isPlpgsqlParameter(type(types, routine.returnType())) || PLPGSQL_RESULTS.contains(type(types, routine.returnType()).name()));
        return refused ? INTERNAL_PLACEHOLDER : PLACEHOLDER;
    }

    private static boolean isPlpgsqlParameter(PostgresTypeDumper.TypeName type)
    {
        return !type.pseudo() || type.name().equals(PLPGSQL_PARAMETER) || (type.name().startsWith("any") && !type.name().equals("any"));
    }

    private static String code(ResultSet row) throws SQLException
    {
        return code(row.getString("definition"), row.getString("arguments"), row.getString("result"), row.getString("sql_body"));
    }

    /**
     * What follows the signature in the definition that PostgreSQL prints. It ends with the body, which the reader must not read: it is in dollar quotes, with a
     * tag that PostgreSQL picked because the body does not have it. A body that PostgreSQL prints without quotes, because it keeps it parsed, gets comments
     * around it that do the same, see {@link PostgresTokens#endOfBody}.
     *
     * @param arguments the parameters as the definition has them
     * @param result what the function returns, or null for a procedure
     * @param sqlBody the body that PostgreSQL keeps parsed, or null
     */
    static String code(String definition, String arguments, @Nullable String result, @Nullable String sqlBody)
    {
        // The arguments hold defaults, so the definition's own text does not say where they end.
        String signatureEnd = "(" + arguments + ")\n" + (result == null ? "" : " RETURNS " + result + "\n");
        int start = definition.indexOf(signatureEnd);
        String end = (sqlBody == null ? "" : sqlBody) + "\n";
        if (start < 0 || !definition.endsWith(end)) {
            throw new IllegalArgumentException("Not a definition of a routine with the arguments " + arguments + ": " + definition);
        }
        String code = definition.substring(start + signatureEnd.length(), definition.length() - 1);
        if (sqlBody == null) {
            return code;
        }
        String quote = "/*$body$*/";
        for (int i = 1; sqlBody.contains(quote); i++) {
            quote = "/*$body" + i + "$*/";
        }
        return code.substring(0, code.length() - sqlBody.length()) + quote + "\n" + sqlBody + "\n" + quote;
    }
}
