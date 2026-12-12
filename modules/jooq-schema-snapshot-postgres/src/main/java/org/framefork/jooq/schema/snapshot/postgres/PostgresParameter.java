package org.framefork.jooq.schema.snapshot.postgres;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * A parameter of a routine as the snapshot writes it: {@code [OUT | INOUT | VARIADIC] [name] type [DEFAULT expression]}. The columns of a
 * {@code RETURNS TABLE} are parameters too, as they are in {@code pg_proc}.
 *
 * @param name the name, or null for a parameter without one
 * @param typeText the type as it is written
 * @param defaultValue the default as PostgreSQL prints it, or null
 */
record PostgresParameter(Mode mode, @Nullable String name, PostgresType type, String typeText, @Nullable String defaultValue)
{

    enum Mode
    {
        IN, OUT, INOUT, TABLE
    }

    boolean isInput()
    {
        return mode == Mode.IN || mode == Mode.INOUT;
    }

    boolean isOutput()
    {
        return mode != Mode.IN;
    }

    /** The parameters in the parentheses after a routine's name, none for the {@code *} of an aggregate without parameters. */
    static List<PostgresParameter> parseAll(PostgresTokens tokens)
    {
        if (tokens.accept("*")) {
            tokens.expectEnd();
            return List.of();
        }
        List<PostgresParameter> parameters = new ArrayList<>();
        for (PostgresTokens element : tokens.commaSeparated()) {
            int start = element.offset();
            Mode mode = element.accept("OUT") ? Mode.OUT : element.accept("INOUT") ? Mode.INOUT : Mode.IN;
            element.accept("VARIADIC");
            add(parameters, parse(mode, element), start);
        }
        return parameters;
    }

    /** The columns in the parentheses of a {@code RETURNS TABLE}, added to the parameters of its function. */
    static void parseTable(PostgresTokens tokens, List<PostgresParameter> parameters)
    {
        for (PostgresTokens element : tokens.commaSeparated()) {
            int start = element.offset();
            PostgresParameter column = parse(Mode.TABLE, element);
            if (column.name == null) {
                throw new PostgresTokens.SyntaxException("expected the name and the type of a column", start);
            }
            add(parameters, column, start);
        }
    }

    private static PostgresParameter parse(Mode mode, PostgresTokens tokens)
    {
        // PostgreSQL quotes a name that is the first word of a type of several words, all but "double".
        PostgresTokens type = tokens.until("DEFAULT");
        String name = type.atTwoIdentifiers() && !PostgresType.atSeveralWords(type) ? type.identifier() : null;
        String typeText = type.lookAhead().text();
        PostgresType parsed = PostgresType.parse(type);
        String defaultValue = tokens.accept("DEFAULT") ? tokens.defaultExpression() : null;
        tokens.expectEnd();
        return new PostgresParameter(mode, name, parsed, typeText, defaultValue);
    }

    /** Two parameters can share a name only when one takes a value and the other one returns one. */
    private static void add(List<PostgresParameter> parameters, PostgresParameter parameter, int start)
    {
        for (PostgresParameter other : parameters) {
            if (parameter.name != null && parameter.name.equals(other.name) && ((parameter.isInput() && other.isInput()) || (parameter.isOutput() && other.isOutput()))) {
                throw new PostgresTokens.SyntaxException("the parameter " + parameter.name + " is there twice", start);
            }
        }
        parameters.add(parameter);
    }

    /** What tells a routine from others of its name: the types of the values it takes, in parentheses, or {@code (*)}. */
    static String signature(PostgresTokens tokens)
    {
        if (tokens.at("*")) {
            return "(*)";
        }
        return parseAll(tokens).stream().filter(PostgresParameter::isInput).map(PostgresParameter::typeText).collect(Collectors.joining(", ", "(", ")"));
    }
}
