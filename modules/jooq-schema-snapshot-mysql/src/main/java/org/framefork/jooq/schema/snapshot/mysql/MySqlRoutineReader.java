package org.framefork.jooq.schema.snapshot.mysql;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Parameter;
import org.jooq.util.xml.jaxb.ParameterMode;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.RoutineType;
import org.jspecify.annotations.Nullable;

/**
 * Reads the {@code CREATE FUNCTION} and {@code CREATE PROCEDURE} statements of a snapshot into jOOQ's information_schema model, for
 * {@link MySqlDdlReader}. It reads the header {@link MySqlRoutineDumper} writes, and nothing behind it: jOOQ uses no routine's body.
 */
final class MySqlRoutineReader
{

    private MySqlRoutineReader()
    {
    }

    /** A routine's header. {@code returnType} is null for a procedure. */
    record ParsedRoutine(String location, String schema, String name, RoutineType type, List<ParsedParameter> parameters, @Nullable ParsedType returnType, String comment)
    {
    }

    private record ParsedParameter(ParameterMode mode, String name, ParsedType type)
    {
    }

    /** A type as {@code information_schema.PARAMETERS} reports it, with jOOQ's name for it. Nothing where MySQL reports nothing is 0. */
    private record ParsedType(String dataType, int length, int precision, int scale)
    {
    }

    /** Whether the statement creates a routine. */
    static boolean isRoutine(String sql)
    {
        return sql.startsWith("CREATE FUNCTION ") || sql.startsWith("CREATE PROCEDURE ");
    }

    /** @throws MySqlDdlException when the header is not in the form the dumper writes */
    static ParsedRoutine parse(String location, String schema, String name, String sql)
    {
        try {
            MySqlLexer lexer = new MySqlLexer(sql);
            lexer.expect("CREATE");
            RoutineType type = RoutineType.valueOf(lexer.word().toUpperCase(Locale.ROOT));
            lexer.identifier();
            if (lexer.peek().equals(".")) {
                lexer.next();
                lexer.identifier();
            }
            List<ParsedParameter> parameters = parameters(new MySqlLexer(lexer.parenthesised()));
            ParsedType returnType = null;
            if (type == RoutineType.FUNCTION) {
                lexer.expect("RETURNS");
                returnType = type(lexer);
            }
            String comment = "";
            if (lexer.peekIs("COMMENT")) {
                lexer.next();
                comment = MySqlLexer.unquoteString(lexer.string());
            }
            return new ParsedRoutine(location, schema, name, type, parameters, returnType, comment);
        } catch (IllegalArgumentException e) {
            throw new MySqlDdlException(location + ": " + e.getMessage(), e);
        }
    }

    private static List<ParsedParameter> parameters(MySqlLexer lexer)
    {
        List<ParsedParameter> result = new ArrayList<>();
        while (!lexer.done()) {
            if (!result.isEmpty()) {
                lexer.expect(",");
            }
            ParameterMode mode = ParameterMode.IN;
            if (!lexer.peek().startsWith("`")) {
                String word = lexer.word().toUpperCase(Locale.ROOT);
                mode = switch (word) {
                    case "IN" -> ParameterMode.IN;
                    case "OUT" -> ParameterMode.OUT;
                    case "INOUT" -> ParameterMode.INOUT;
                    default -> throw lexer.fail("expected IN, OUT, INOUT or a parameter's name, got " + word);
                };
            }
            // MySQLRoutineDefinition drops every @ from a parameter's name.
            String name = lexer.identifier().replace("@", "");
            result.add(new ParsedParameter(mode, name, type(lexer)));
        }
        return result;
    }

    private static ParsedType type(MySqlLexer lexer)
    {
        String name = lexer.word().toLowerCase(Locale.ROOT);
        List<String> args = lexer.peek().equals("(") ? lexer.parenthesisedList() : List.of();
        boolean unsigned = false;
        String characterSet = null;
        while (true) {
            if (lexer.peekIs("unsigned")) {
                lexer.next();
                unsigned = true;
            } else if (lexer.peekIs("zerofill")) {
                lexer.next();
            } else if (lexer.peekIs("CHARACTER")) {
                lexer.next();
                lexer.expect("SET");
                characterSet = lexer.word();
            } else if (lexer.peekIs("COLLATE")) {
                lexer.next();
                lexer.word();
            } else {
                return type(name, args, unsigned, characterSet);
            }
        }
    }

    /**
     * The lengths, precisions and scales MySQL reports for a parameter. It reports no precision of a date or time type, which it does for a column.
     * MySQLRoutineDefinition reads neither the display width of {@code tinyint(1)} nor the literals of an enum.
     */
    private static ParsedType type(String name, List<String> args, boolean unsigned, @Nullable String characterSet)
    {
        return switch (name) {
            case "tinyint" -> integer(name, unsigned, 3);
            case "smallint" -> integer(name, unsigned, 5);
            case "mediumint" -> integer(name, unsigned, 7);
            case "int" -> integer(name, unsigned, 10);
            case "bigint" -> integer(name, unsigned, unsigned ? 20 : 19);
            case "decimal" -> new ParsedType(name, 0, number(name, args, 0, 10), number(name, args, 1, 0));
            case "float" -> new ParsedType(name, 0, number(name, args, 0, 12), number(name, args, 1, 0));
            case "double" -> new ParsedType(name, 0, number(name, args, 0, 22), number(name, args, 1, 0));
            case "bit" -> new ParsedType(name, 0, number(name, args, 0, 1), 0);
            case "char", "varchar", "binary", "varbinary" -> {
                if (args.isEmpty()) {
                    throw new IllegalArgumentException("the type " + name + " has no length");
                }
                yield new ParsedType(name, number(name, args, 0, 0), 0, 0);
            }
            // The length in bytes, 4 for each element.
            case "vector" -> new ParsedType(name, 4 * number(name, args, 0, 2048), 0, 0);
            case "tinytext", "text", "mediumtext", "longtext" -> new ParsedType(name, MySqlTextTypes.length(name, characterSet), 0, 0);
            case "tinyblob" -> new ParsedType(name, 255, 0, 0);
            case "blob" -> new ParsedType(name, 65535, 0, 0);
            case "mediumblob" -> new ParsedType(name, 16777215, 0, 0);
            // 4294967295 as jOOQ's int.
            case "longblob" -> new ParsedType(name, -1, 0, 0);
            case "enum" -> new ParsedType(name, args.stream().mapToInt(MySqlRoutineReader::characters).max().orElse(0), 0, 0);
            // All the literals with commas between them.
            case "set" -> new ParsedType(name, args.stream().mapToInt(MySqlRoutineReader::characters).sum() + args.size() - 1, 0, 0);
            case "date", "datetime", "timestamp", "time", "year", "json",
                "geometry", "point", "linestring", "polygon", "multipoint", "multilinestring", "multipolygon", "geomcollection" -> new ParsedType(name, 0, 0, 0);
            default -> throw new IllegalArgumentException("the reader does not support the type " + name + " in a routine");
        };
    }

    private static ParsedType integer(String name, boolean unsigned, int precision)
    {
        return new ParsedType(unsigned ? name + "unsigned" : name, 0, precision, 0);
    }

    private static int number(String type, List<String> args, int index, int otherwise)
    {
        if (index >= args.size()) {
            return otherwise;
        }
        try {
            return Integer.parseInt(args.get(index));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("the type " + type + " has the argument " + args.get(index) + ", which is no number", e);
        }
    }

    private static int characters(String literal)
    {
        String value = MySqlLexer.unquoteString(literal);
        return value.codePointCount(0, value.length());
    }

    /**
     * Adds the routines and their parameters to the model, as MySQLDatabase reads them and XMLGenerator exports them: in MySQL's order of names, and
     * with the routine type in the specific name when a function and a procedure share a name.
     */
    static void addTo(InformationSchema info, Collection<ParsedRoutine> routines)
    {
        Map<List<Object>, ParsedRoutine> unique = new HashMap<>();
        Map<List<String>, Integer> count = new HashMap<>();
        for (ParsedRoutine routine : routines) {
            ParsedRoutine earlier = unique.put(List.of(routine.type(), routine.schema(), routine.name()), routine);
            if (earlier != null) {
                throw new MySqlDdlException(routine.schema() + "." + routine.name() + " is defined twice: " + earlier.location() + " and " + routine.location());
            }
            count.merge(List.of(routine.schema(), routine.name()), 1, Integer::sum);
        }
        List<ParsedRoutine> sorted = routines.stream()
            .sorted(Comparator.comparing(ParsedRoutine::schema).thenComparing(routine -> collated(routine.name())).thenComparing(ParsedRoutine::type))
            .toList();
        for (ParsedRoutine routine : sorted) {
            boolean overloaded = Objects.requireNonNull(count.get(List.of(routine.schema(), routine.name()))) > 1;
            String specificName = overloaded ? routine.name() + "__" + routine.type().name() : routine.name();
            Routine row = new Routine().withRoutineCatalog("").withRoutineSchema(routine.schema()).withRoutineName(routine.name()).withRoutineType(routine.type())
                .withSpecificCatalog("").withSpecificSchema(routine.schema()).withSpecificName(specificName).withComment(routine.comment());
            if (routine.returnType() != null) {
                ParsedType type = routine.returnType();
                row.withDataType(type.dataType()).withCharacterMaximumLength(type.length()).withNumericPrecision(type.precision()).withNumericScale(type.scale());
            }
            info.getRoutines().add(row);
            for (int i = 0; i < routine.parameters().size(); i++) {
                ParsedParameter parameter = routine.parameters().get(i);
                ParsedType type = parameter.type();
                info.getParameters().add(new Parameter().withSpecificCatalog("").withSpecificSchema(routine.schema()).withSpecificName(specificName)
                    .withOrdinalPosition(i + 1).withParameterMode(parameter.mode()).withParameterName(parameter.name()).withComment("")
                    .withDataType(type.dataType()).withCharacterMaximumLength(type.length()).withNumericPrecision(type.precision()).withNumericScale(type.scale()));
            }
        }
    }

    /**
     * A name as MySQL's collation of routine names, utf8mb3_general_ci, sorts it: without case and accents, upper case, so that {@code _} comes after
     * the letters. jOOQ's generated Routines class has its methods in that order.
     */
    private static String collated(String name)
    {
        return Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toUpperCase(Locale.ROOT);
    }
}
