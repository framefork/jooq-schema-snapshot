package org.framefork.jooq.schema.snapshot.postgres;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.schema.dump.format.Annotations;
import org.jspecify.annotations.Nullable;

/**
 * The input stage of {@link PostgresDdlReader}: splits a file that {@link PostgresSchemaDumper} wrote into its statements, each with the header lines
 * above it, and names the object each one belongs to, without parsing it further.
 */
final class PostgresStatementSplitter
{

    /** What a header line starts with. Any other comment line is only a comment. */
    private static final String HEADER_PREFIX = Annotations.PREFIX;

    /** The start of a line that starts a statement or a comment, or that a merge leaves in a file. */
    private static final Pattern STATEMENT_LINE = Pattern.compile("CREATE |ALTER |COMMENT ON |--|<<<<<<<|=======|>>>>>>>|\\|\\|\\|\\|\\|\\|\\|");

    /** How the output of pg_dump and pg_dumpall starts. */
    private static final String PG_DUMP = "--\n-- PostgreSQL database";

    private PostgresStatementSplitter()
    {
    }

    /** The statements of a snapshot. */
    enum Kind
    {
        CREATE_SCHEMA, CREATE_TYPE, CREATE_DOMAIN, CREATE_SEQUENCE, CREATE_TABLE, CREATE_VIEW, CREATE_MATERIALIZED_VIEW, CREATE_INDEX, CREATE_UNIQUE_INDEX,
        CREATE_FUNCTION, CREATE_PROCEDURE, CREATE_AGGREGATE, ATTACH_PARTITION, SET_VIEW_DEFAULT,
        COMMENT_ON_SCHEMA, COMMENT_ON_TYPE, COMMENT_ON_DOMAIN, COMMENT_ON_SEQUENCE, COMMENT_ON_TABLE, COMMENT_ON_VIEW,
        COMMENT_ON_MATERIALIZED_VIEW, COMMENT_ON_COLUMN, COMMENT_ON_FUNCTION, COMMENT_ON_PROCEDURE, COMMENT_ON_AGGREGATE,
    }

    /**
     * One statement.
     *
     * @param statement the statement as {@link SnapshotStatement} has it
     * @param head what it starts with
     * @param headers the header lines above it
     * @param sql the statement without the lines above it and without its {@code ;}
     * @param line the line of the file it starts on, below the lines above it
     */
    record Statement(SnapshotStatement statement, Head head, List<Header> headers, String sql, int line)
    {
    }

    /**
     * The start of a statement, up to the name of the object it belongs to.
     *
     * @param schema the object's schema, or null when the object is a schema
     * @param object the object's name
     * @param part the name of the index or column of the object that the statement is about, or null when it is about the object itself; for a routine, the
     *     types of its arguments, see {@link PostgresParameter#signature}
     * @param rest the statement after this
     */
    record Head(Kind kind, @Nullable String schema, String object, @Nullable String part, PostgresTokens rest)
    {

        private static Head of(Kind kind, PostgresName object, PostgresTokens rest)
        {
            return new Head(kind, object.schema(), object.name(), null, rest);
        }

        /** The name by which {@link SnapshotStatement} knows the object, with the argument types of a routine. */
        String statementName()
        {
            return switch (kind) {
                case CREATE_FUNCTION, CREATE_PROCEDURE, CREATE_AGGREGATE, COMMENT_ON_FUNCTION, COMMENT_ON_PROCEDURE, COMMENT_ON_AGGREGATE -> object + part;
                default -> object;
            };
        }

        /** The routine's name, with its schema and the argument types. */
        PostgresName routine()
        {
            return new PostgresName(name().schema(), statementName());
        }

        /** The object's name with its schema. Not for a schema. */
        PostgresName name()
        {
            if (schema == null) {
                throw new IllegalStateException("The schema " + object + " has no schema");
            }
            return new PostgresName(schema, object);
        }
    }

    /**
     * A header line, {@code -- @name payload}.
     *
     * @param name the name with its {@code @}
     */
    record Header(String name, String payload, int line)
    {
    }

    static List<Statement> split(String fileName, String content)
    {
        // A checkout with core.autocrlf can turn the file's line ends into CRLF.
        String text = content.replace("\r\n", "\n");
        if (text.startsWith(PG_DUMP)) {
            throw new PostgresDdlException(fileName + ":1: this is the output of pg_dump, which the reader does not read. Write the snapshot with the Gradle task exportJooqSnapshot,"
                + " or with PostgresSchemaDumper");
        }
        List<Statement> result = new ArrayList<>();
        List<Header> headers = new ArrayList<>();
        LineCounter lines = new LineCounter(text);
        int textStart = -1;
        int textLine = 0;
        int at = 0;
        while ((at = skipWhitespace(text, at)) < text.length()) {
            if (textStart < 0) {
                textStart = at;
                textLine = lines.at(at);
            }
            if (text.startsWith("--", at)) {
                int end = text.indexOf('\n', at);
                String line = text.substring(at, end < 0 ? text.length() : end).stripTrailing();
                if (line.startsWith(HEADER_PREFIX)) {
                    headers.add(header(line, lines.at(at)));
                }
                at += line.length();
                continue;
            }
            int line = lines.at(at);
            int end = endOfStatement(fileName, text, at);
            String sql = text.substring(at, end);
            Head head;
            try {
                head = head(new PostgresTokens(sql));
            } catch (PostgresTokens.SyntaxException e) {
                throw error(fileName, line, sql, e);
            }
            SnapshotStatement statement = new SnapshotStatement(head.schema(), head.statementName(), text.substring(textStart, end + 1), textLine);
            result.add(new Statement(statement, head, List.copyOf(headers), sql, line));
            headers.clear();
            textStart = -1;
            at = end + 1;
        }
        if (!headers.isEmpty()) {
            throw new PostgresDdlException(fileName + ":" + headers.getFirst().line() + ": the header " + headers.getFirst().name() + " has no statement below it");
        }
        return result;
    }

    /**
     * The exception of text that a statement should not have, with its file and line.
     *
     * @param line the line the statement starts on
     */
    static PostgresDdlException error(String fileName, int line, String sql, PostgresTokens.SyntaxException e)
    {
        return new PostgresDdlException(fileName + ":" + (line + lineOf(sql, e.offset()) - 1) + ": " + e.getMessage(), e);
    }

    /** Gives the lines of offsets that never get smaller, reading the text once. */
    private static final class LineCounter
    {

        private final String text;
        private int offset;
        private int line = 1;

        LineCounter(String text)
        {
            this.text = text;
        }

        int at(int target)
        {
            for (; offset < target; offset++) {
                if (text.charAt(offset) == '\n') {
                    line++;
                }
            }
            return line;
        }
    }

    private static int skipWhitespace(String text, int at)
    {
        int result = at;
        while (result < text.length() && Character.isWhitespace(text.charAt(result))) {
            result++;
        }
        return result;
    }

    /**
     * The {@code ;} that ends the statement, the first one outside quotes and outside the body of a routine.
     *
     * <p>It fails on a line inside the statement that starts as the dumper starts another one. PostgreSQL prints no such line outside quotes, so the
     * statement's {@code ;} is missing, or a merge left its markers.
     */
    private static int endOfStatement(String fileName, String text, int start)
    {
        int at = start;
        while (at < text.length()) {
            char ch = text.charAt(at);
            if (ch == ';') {
                return at;
            }
            if (ch == '\n' && STATEMENT_LINE.matcher(text).region(at + 1, text.length()).lookingAt()) {
                throw new PostgresDdlException(fileName + ":" + (lineOf(text, at) + 1) + ": this line starts inside the statement of line " + lineOf(text, start) + ", which has no ; at its end");
            }
            try {
                int endOfBody = PostgresTokens.endOfBody(text, at);
                at = endOfBody >= 0 ? endOfBody : ch == '\'' || ch == '"' ? PostgresTokens.endOfQuoted(text, at) : at + 1;
            } catch (PostgresTokens.SyntaxException e) {
                throw error(fileName, 1, text, e);
            }
        }
        throw new PostgresDdlException(fileName + ":" + lineOf(text, start) + ": the statement that starts here has no ; at its end");
    }

    private static Header header(String line, int lineNumber)
    {
        String text = line.substring(HEADER_PREFIX.length() - 1);
        int space = text.indexOf(' ');
        return new Header(space < 0 ? text : text.substring(0, space), space < 0 ? "" : text.substring(space + 1), lineNumber);
    }

    /** The line of the offset in the text, for an error. */
    static int lineOf(String text, int offset)
    {
        return 1 + (int) text.substring(0, offset).chars().filter(ch -> ch == '\n').count();
    }

    private static Head head(PostgresTokens tokens)
    {
        if (tokens.accept("CREATE")) {
            return create(tokens);
        }
        if (tokens.accept("ALTER", "TABLE", "ONLY")) {
            tokens.qualifiedName();
            tokens.expect("ATTACH", "PARTITION");
            return Head.of(Kind.ATTACH_PARTITION, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("ALTER", "VIEW")) {
            PostgresName view = tokens.qualifiedName();
            tokens.expect("ALTER", "COLUMN");
            String column = tokens.identifier();
            tokens.expect("SET", "DEFAULT");
            return new Head(Kind.SET_VIEW_DEFAULT, view.schema(), view.name(), column, tokens);
        }
        if (tokens.accept("COMMENT", "ON")) {
            return comment(tokens);
        }
        throw tokens.fail("expected a statement of a snapshot, which starts with CREATE, ALTER TABLE ONLY, ALTER VIEW or COMMENT ON");
    }

    private static Head create(PostgresTokens tokens)
    {
        if (tokens.accept("SCHEMA")) {
            tokens.accept("IF", "NOT", "EXISTS");
            return new Head(Kind.CREATE_SCHEMA, null, tokens.identifier(), null, tokens);
        }
        if (tokens.accept("TYPE")) {
            return Head.of(Kind.CREATE_TYPE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("DOMAIN")) {
            return Head.of(Kind.CREATE_DOMAIN, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("SEQUENCE")) {
            return Head.of(Kind.CREATE_SEQUENCE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("TABLE") || tokens.accept("UNLOGGED", "TABLE") || tokens.accept("FOREIGN", "TABLE")) {
            return Head.of(Kind.CREATE_TABLE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("VIEW")) {
            return Head.of(Kind.CREATE_VIEW, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("MATERIALIZED", "VIEW")) {
            return Head.of(Kind.CREATE_MATERIALIZED_VIEW, tokens.qualifiedName(), tokens);
        }
        if (tokens.at("INDEX") || tokens.at("UNIQUE", "INDEX")) {
            Kind kind = tokens.accept("UNIQUE") ? Kind.CREATE_UNIQUE_INDEX : Kind.CREATE_INDEX;
            tokens.expect("INDEX");
            String index = tokens.identifier();
            tokens.expect("ON");
            tokens.accept("ONLY");
            PostgresName table = tokens.qualifiedName();
            return new Head(kind, table.schema(), table.name(), index, tokens);
        }
        if (tokens.accept("FUNCTION")) {
            return routine(Kind.CREATE_FUNCTION, tokens);
        }
        if (tokens.accept("PROCEDURE")) {
            return routine(Kind.CREATE_PROCEDURE, tokens);
        }
        if (tokens.accept("AGGREGATE")) {
            return routine(Kind.CREATE_AGGREGATE, tokens);
        }
        throw tokens.fail("expected what a snapshot creates, such as a TABLE");
    }

    /** The rest starts with the parameters. */
    private static Head routine(Kind kind, PostgresTokens tokens)
    {
        PostgresName name = tokens.qualifiedName();
        return new Head(kind, name.schema(), name.name(), PostgresParameter.signature(tokens.lookAhead().parenthesized()), tokens);
    }

    private static Head comment(PostgresTokens tokens)
    {
        if (tokens.accept("SCHEMA")) {
            return new Head(Kind.COMMENT_ON_SCHEMA, null, tokens.identifier(), null, tokens);
        }
        if (tokens.accept("TYPE")) {
            return Head.of(Kind.COMMENT_ON_TYPE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("DOMAIN")) {
            return Head.of(Kind.COMMENT_ON_DOMAIN, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("SEQUENCE")) {
            return Head.of(Kind.COMMENT_ON_SEQUENCE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("TABLE") || tokens.accept("FOREIGN", "TABLE")) {
            return Head.of(Kind.COMMENT_ON_TABLE, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("VIEW")) {
            return Head.of(Kind.COMMENT_ON_VIEW, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("MATERIALIZED", "VIEW")) {
            return Head.of(Kind.COMMENT_ON_MATERIALIZED_VIEW, tokens.qualifiedName(), tokens);
        }
        if (tokens.accept("COLUMN")) {
            PostgresName table = tokens.qualifiedName();
            tokens.expect(".");
            return new Head(Kind.COMMENT_ON_COLUMN, table.schema(), table.name(), tokens.identifier(), tokens);
        }
        if (tokens.accept("FUNCTION")) {
            return routine(Kind.COMMENT_ON_FUNCTION, tokens);
        }
        if (tokens.accept("PROCEDURE")) {
            return routine(Kind.COMMENT_ON_PROCEDURE, tokens);
        }
        if (tokens.accept("AGGREGATE")) {
            return routine(Kind.COMMENT_ON_AGGREGATE, tokens);
        }
        throw tokens.fail("expected what a snapshot comments, such as a TABLE");
    }
}
