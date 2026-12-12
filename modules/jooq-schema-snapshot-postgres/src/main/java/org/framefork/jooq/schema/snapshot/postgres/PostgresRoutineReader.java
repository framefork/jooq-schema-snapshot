package org.framefork.jooq.schema.snapshot.postgres;

import java.util.List;
import org.framefork.jooq.schema.snapshot.postgres.ParsedSchema.RoutineKind;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Header;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Statement;
import org.jspecify.annotations.Nullable;

/** Reads functions, procedures and aggregates for {@link PostgresDdlReader}: their signatures, and the header lines above them. */
final class PostgresRoutineReader
{

    private static final PostgresType RECORD = PostgresType.parse(new PostgresTokens("record"));

    private PostgresRoutineReader()
    {
    }

    /** The routine of a statement that creates one. */
    static ParsedSchema.Routine parse(String fileName, String location, Statement statement)
    {
        PostgresTokens tokens = statement.head().rest();
        List<PostgresParameter> parameters = PostgresParameter.parseAll(tokens.parenthesized());
        ParsedSchema.Routine routine = switch (statement.head().kind()) {
            case CREATE_FUNCTION -> parseFunction(location, statement, parameters, tokens);
            case CREATE_PROCEDURE -> {
                parseCode(tokens);
                yield new ParsedSchema.Routine(location, RoutineKind.PROCEDURE, statement.head().name(), parameters, null, false);
            }
            default -> {
                PostgresTokens definition = tokens.parenthesized();
                definition.expect("SFUNC", "=");
                tokens.expectEnd();
                yield new ParsedSchema.Routine(location, RoutineKind.AGGREGATE, statement.head().name(), parameters, null, false);
            }
        };
        for (Header header : statement.headers()) {
            try {
                parseHeader(routine, header);
            } catch (PostgresTokens.SyntaxException e) {
                throw new PostgresDdlException(fileName + ":" + header.line() + ": " + e.getMessage(), e);
            }
        }
        if (routine.kind == RoutineKind.AGGREGATE && routine.returnType == null) {
            throw new PostgresDdlException(location + ": what the aggregate " + routine.name + " returns is unknown, it has no -- " + PostgresRoutineDumper.RETURNS_HEADER + " header");
        }
        return routine;
    }

    private static ParsedSchema.Routine parseFunction(String location, Statement statement, List<PostgresParameter> parameters, PostgresTokens tokens)
    {
        tokens.expect("RETURNS");
        PostgresType returnType;
        boolean returnsSet;
        if (tokens.accept("TABLE")) {
            PostgresParameter.parseTable(tokens.parenthesized(), parameters);
            List<PostgresParameter> columns = parameters.stream().filter(parameter -> parameter.mode() == PostgresParameter.Mode.TABLE).toList();
            // PostgreSQL's own rule: rows of one column are values of its type.
            returnType = columns.size() == 1 ? columns.getFirst().type() : RECORD;
            returnsSet = true;
        } else {
            returnsSet = tokens.accept("SETOF");
            returnType = PostgresType.parse(tokens.until("LANGUAGE", "TRANSFORM"));
        }
        parseCode(tokens);
        return new ParsedSchema.Routine(location, RoutineKind.FUNCTION, statement.head().name(), parameters, returnType, returnsSet);
    }

    /** The options and the body, of which jOOQ reads nothing. */
    private static void parseCode(PostgresTokens tokens)
    {
        if (!tokens.at("TRANSFORM")) {
            tokens.expect("LANGUAGE");
        }
        tokens.expectBodyAtEnd();
    }

    private static void parseHeader(ParsedSchema.Routine routine, Header header)
    {
        PostgresTokens tokens = new PostgresTokens(header.payload());
        switch (header.name()) {
            case PostgresRoutineDumper.OVERLOAD_HEADER -> routine.overload = number(tokens, routine.overload);
            case PostgresRoutineDumper.TABLE_HEADER -> {
                if (!routine.returnsSet) {
                    throw new PostgresTokens.SyntaxException("the header " + header.name() + " does not belong above a function that does not return rows", 0);
                }
                tokens.expectEnd();
                if (routine.table) {
                    throw new PostgresTokens.SyntaxException("the header is there twice", 0);
                }
                routine.table = true;
            }
            case PostgresRoutineDumper.RETURNS_HEADER -> {
                // The headers of the other routines are refused elsewhere.
                if (routine.kind == RoutineKind.AGGREGATE) {
                    failIfTwice(routine.returnType);
                    routine.returnType = PostgresType.parse(tokens);
                }
            }
            default -> {
                // Read with every other statement.
            }
        }
    }

    private static int number(PostgresTokens tokens, @Nullable Integer earlier)
    {
        failIfTwice(earlier);
        String number = tokens.token();
        tokens.expectEnd();
        if (!number.matches("[1-9]\\d{0,8}")) {
            throw new PostgresTokens.SyntaxException("expected a number, got " + number, 0);
        }
        return Integer.parseInt(number);
    }

    private static void failIfTwice(@Nullable Object earlier)
    {
        if (earlier != null) {
            throw new PostgresTokens.SyntaxException("the header is there twice", 0);
        }
    }
}
