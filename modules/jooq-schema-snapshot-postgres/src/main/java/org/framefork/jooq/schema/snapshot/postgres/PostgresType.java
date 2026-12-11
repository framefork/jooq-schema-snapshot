package org.framefork.jooq.schema.snapshot.postgres;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A column's type as the snapshot writes it: a built-in type as PostgreSQL's {@code format_type} prints it, any other with its schema, and {@code []}
 * once per dimension. Its methods give what {@code information_schema.columns} reports of such a column, as jOOQ's {@code PostgresTableDefinition}
 * reads it.
 *
 * @param schema the type's schema; {@value #BUILT_IN} for a built-in type
 * @param name the type's name in {@code pg_type}, such as {@code int4}; for an array, the name of its element type
 * @param sqlName the type's name in SQL, such as {@code integer}, without arguments; for an array, the one of its element type
 * @param arguments the numbers in parentheses after the name, the length or the precision and scale
 * @param intervalFields the fields of an interval, such as {@code DAY TO SECOND}, or null
 * @param dimensions the number of dimensions of an array, 0 for any other type
 */
record PostgresType(String schema, String name, String sqlName, List<Integer> arguments, @Nullable String intervalFields, int dimensions)
{

    /** The schema of the built-in types. */
    static final String BUILT_IN = "pg_catalog";

    private static final Map<String, String> NAMES_BY_SQL_NAME = Map.ofEntries(
        Map.entry("smallint", "int2"),
        Map.entry("integer", "int4"),
        Map.entry("bigint", "int8"),
        Map.entry("real", "float4"),
        Map.entry("double precision", "float8"),
        Map.entry("boolean", "bool"),
        Map.entry("character", "bpchar"),
        Map.entry("character varying", "varchar"),
        Map.entry("bit varying", "varbit"),
        Map.entry("time without time zone", "time"),
        Map.entry("time with time zone", "timetz"),
        Map.entry("timestamp without time zone", "timestamp"),
        Map.entry("timestamp with time zone", "timestamptz"));

    private static final List<String[]> NAMES_OF_SEVERAL_WORDS = NAMES_BY_SQL_NAME.keySet().stream().filter(name -> name.contains(" ")).map(name -> name.split(" ", -1)).toList();

    private static final Set<String> INTERVAL_FIELDS = Set.of("year", "month", "day", "hour", "minute", "second", "to");
    private static final Set<String> TIMES = Set.of("time", "timetz", "timestamp", "timestamptz");
    private static final Set<String> CHARACTERS = Set.of("bpchar", "varchar");
    private static final Set<String> VECTORS = Set.of("int2vector", "oidvector");
    private static final Set<String> BITS = Set.of("bit", "varbit");

    PostgresType
    {
        arguments = List.copyOf(arguments);
    }

    /** Whether the tokens start with the name of a built-in type that is several words. */
    static boolean atSeveralWords(PostgresTokens tokens)
    {
        return NAMES_OF_SEVERAL_WORDS.stream().anyMatch(tokens::at);
    }

    /** The type that the tokens spell, all of them. */
    static PostgresType parse(PostgresTokens tokens)
    {
        if (!tokens.atIdentifier()) {
            throw tokens.fail("expected a type");
        }
        int start = tokens.offset();
        String schema = BUILT_IN;
        List<String> words = new ArrayList<>();
        List<Integer> arguments = new ArrayList<>();
        int dimensions = 0;
        // The name of a type with a schema is an identifier; a built-in name is one or more words, around the arguments: timestamp(3) with time zone.
        boolean quoted = tokens.atQuotedIdentifier();
        String first = tokens.identifier();
        if (tokens.accept(".")) {
            schema = first;
            words.add(tokens.identifier());
        } else {
            words.add(quoted ? '"' + first + '"' : first);
        }
        while (!tokens.done()) {
            if (tokens.at("(")) {
                arguments.addAll(numbers(tokens.parenthesized()));
            } else if (tokens.accept("[", "]")) {
                dimensions++;
            } else if (schema.equals(BUILT_IN) && dimensions == 0) {
                words.add(tokens.identifier());
            } else {
                throw tokens.fail("expected the end of the type " + String.join(" ", words));
            }
        }
        if (!schema.equals(BUILT_IN)) {
            return new PostgresType(schema, words.getFirst(), words.getFirst(), arguments, null, dimensions);
        }
        if (words.size() > 1 && !NAMES_BY_SQL_NAME.containsKey(String.join(" ", words)) && !(first.equals("interval") && INTERVAL_FIELDS.containsAll(words.subList(1, words.size())))) {
            throw new PostgresTokens.SyntaxException("the reader does not know the type " + String.join(" ", words), start);
        }
        return builtIn(words, arguments, dimensions);
    }

    private static PostgresType builtIn(List<String> words, List<Integer> arguments, int dimensions)
    {
        String first = words.getFirst();
        if (first.equals("interval")) {
            String fields = words.size() == 1 ? null : String.join(" ", words.subList(1, words.size())).toUpperCase(Locale.ROOT);
            return new PostgresType(BUILT_IN, first, first, arguments, fields, dimensions);
        }
        if (VECTORS.contains(first)) {
            // information_schema calls them arrays, and jOOQ takes the element's name from the array's by removing the first character, _ in other names.
            return new PostgresType(BUILT_IN, first.substring(1), first, arguments, null, 1);
        }
        // format_type prints a bpchar without a length as bpchar, and information_schema as character.
        String sqlName = first.equals("bpchar") ? "character" : String.join(" ", words);
        String name = NAMES_BY_SQL_NAME.getOrDefault(sqlName, first.startsWith("\"") ? first.substring(1, first.length() - 1) : sqlName);
        return new PostgresType(BUILT_IN, name, sqlName, arguments, null, dimensions);
    }

    /** The numbers among the arguments. An extension's type has other ones too: {@code geometry(Point,4326)}. */
    private static List<Integer> numbers(PostgresTokens arguments)
    {
        List<Integer> numbers = new ArrayList<>();
        for (PostgresTokens argument : arguments.commaSeparated()) {
            String text = argument.text();
            if (text.matches("-?\\d{1,9}")) {
                numbers.add(Integer.valueOf(text));
            }
        }
        return numbers;
    }

    boolean isBuiltIn()
    {
        return schema.equals(BUILT_IN);
    }

    boolean isArray()
    {
        return dimensions > 0;
    }

    /** Whether it is one of the two built-in types that {@code information_schema} takes for arrays. */
    boolean isVector()
    {
        return isBuiltIn() && VECTORS.contains(sqlName);
    }

    /** The type's name as jOOQ reads it. */
    String dataType()
    {
        if (isArray()) {
            return name + " ARRAY".repeat(dimensions);
        }
        if (intervalFields != null) {
            return intervalFields.contains("YEAR") || intervalFields.contains("MONTH") ? "INTERVAL YEAR TO MONTH" : "INTERVAL DAY TO SECOND";
        }
        return isGeometry() ? name : plainDataType();
    }

    /** Whether it is the type of an extension that jOOQ knows by its name, in any schema. */
    boolean isGeometry()
    {
        return !isBuiltIn() && name.equals("geometry");
    }

    /** The type's name in {@code information_schema.domains}, as the base type of a domain. An interval is without its fields. */
    String plainDataType()
    {
        if (!isBuiltIn()) {
            return "USER-DEFINED";
        }
        return isArray() && !VECTORS.contains(sqlName) ? sqlName + "[]" : sqlName;
    }

    /**
     * The type's name as jOOQ reads it of a parameter or the result of a routine, from {@code information_schema.parameters} and {@code routines}. These know
     * no dimensions of an array.
     */
    String routineDataType()
    {
        return isArray() || !isGeometry() ? resultDataType(1) : name;
    }

    /** The type's name as jOOQ's {@code PostgresTableValuedFunction} reads it of a column of the rows a function returns. */
    String resultDataType(int arrayDimensions)
    {
        return isArray() ? name + " ARRAY".repeat(arrayDimensions) : plainDataType();
    }

    /** The precision as jOOQ reads it of a parameter or the result of a routine: the default one of a time, 0 for any other type. */
    int routinePrecision()
    {
        return isBuiltIn() && !isArray() && TIMES.contains(name) ? 6 : 0;
    }

    /** The same type with another name for its elements. */
    PostgresType withName(String otherName)
    {
        return new PostgresType(schema, otherName, sqlName, arguments, intervalFields, dimensions);
    }

    /** The length of a character or bit string, 0 for any other type. An array has one only when its elements are character strings. */
    int length()
    {
        boolean hasLength = isBuiltIn() && (CHARACTERS.contains(name) || (BITS.contains(name) && !isArray()));
        return hasLength ? argument(0, 0) : 0;
    }

    /** The precision of a number, in bits unless it is a {@code numeric}, or of a time in digits after the second. 0 for any other type. */
    int precision()
    {
        if (!isBuiltIn()) {
            return 0;
        }
        if (isArray()) {
            return TIMES.contains(name) || name.equals("numeric") ? argument(0, 0) : 0;
        }
        if (TIMES.contains(name) || name.equals("interval")) {
            return argument(0, 6);
        }
        return numericPrecision();
    }

    /** The precision of a number, 0 for any other type. */
    int numericPrecision()
    {
        if (!isBuiltIn() || isArray()) {
            return 0;
        }
        return switch (name) {
            case "int2" -> 16;
            case "int4" -> 32;
            case "int8" -> 64;
            case "float4" -> 24;
            case "float8" -> 53;
            case "numeric" -> argument(0, 0);
            default -> 0;
        };
    }

    /** The scale of a {@code numeric}, 0 for any other type. A negative one shows as PostgreSQL stores it, in 11 bits without a sign. */
    int scale()
    {
        return isBuiltIn() && name.equals("numeric") ? argument(1, 0) & 0x7ff : 0;
    }

    private int argument(int index, int otherwise)
    {
        return index < arguments.size() ? Objects.requireNonNull(arguments.get(index)) : otherwise;
    }
}
