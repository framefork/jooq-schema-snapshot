package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.jspecify.annotations.Nullable;

/**
 * Dumps the functions and procedures of a live MySQL, for {@link MySqlSchemaDumper}.
 *
 * <p>The header of a routine is built from {@code information_schema.ROUTINES} and {@code PARAMETERS}: its name, one parameter per line, its return
 * type and its comment. {@code SHOW CREATE} repeats the parameter list as its author typed it, with any spelling of a type and any spacing. The header
 * names no definer.
 *
 * <p>A body, for {@link DumpMode#FULL}, comes from {@code SHOW CREATE}, because {@code information_schema.ROUTINES.ROUTINE_DEFINITION} loses the
 * escapes in its string literals and the character set in front of them. The statement then stands in a {@code DELIMITER} block:
 *
 * <pre>
 * DELIMITER ;;
 * CREATE PROCEDURE `app`.`cancel_order`(
 *   IN `order_id` bigint unsigned
 * )
 * BEGIN … END
 * ;;
 * DELIMITER ;
 * </pre>
 */
final class MySqlRoutineDumper
{

    /** What calling a procedure that the snapshot holds without its body does: it fails. */
    private static final String PROCEDURE_STUB = "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The jOOQ schema snapshot holds only the signature of this procedure'";

    /** A function cannot signal, but its scalar subquery returns two rows, so calling it fails. {@code NO SQL} lets it load with binary logging on. */
    private static final String FUNCTION_STUB = "    NO SQL\nRETURN (SELECT 1 UNION ALL SELECT 2)";

    /** The characteristics in front of the comment, as {@code SHOW CREATE} prints them. */
    private static final Pattern CHARACTERISTICS = Pattern.compile("(?: {4}(?:NO SQL|READS SQL DATA|MODIFIES SQL DATA|DETERMINISTIC|SQL SECURITY INVOKER)\n)*");
    private static final String COMMENT = "    COMMENT ";

    private static final List<String> DELIMITERS = List.of(";;", "$$", "//");

    private MySqlRoutineDumper()
    {
    }

    /** A routine as {@code information_schema.ROUTINES} describes it; {@code returns} is null for a procedure. */
    private record Routine(String schema, String name, boolean function, @Nullable String returns, String comment, String language)
    {

        String type()
        {
            return function ? "FUNCTION" : "PROCEDURE";
        }

        String quotedName()
        {
            return MySqlViewColumnHeader.quoteIdentifier(schema) + "." + MySqlViewColumnHeader.quoteIdentifier(name);
        }
    }

    /** The routines of the schemas that the options take, as their mode says. */
    static List<SnapshotObject> dump(Connection connection, List<String> schemas, DumpOptions options) throws SQLException
    {
        if (options.routines() == DumpMode.NONE) {
            return List.of();
        }
        String collation = commonCollation(connection, schemas);
        List<SnapshotObject> result = new ArrayList<>();
        for (String schema : schemas) {
            result.addAll(dump(connection, schema, options, collation));
        }
        return result;
    }

    private static List<SnapshotObject> dump(Connection connection, String schema, DumpOptions options, @Nullable String defaultCollation) throws SQLException
    {
        List<Routine> routines = routines(connection, schema, defaultCollation).stream().filter(routine -> options.selects(schema, routine.name())).toList();
        if (routines.isEmpty()) {
            return List.of();
        }
        Map<List<String>, List<String>> parameters = parameters(connection, schema, defaultCollation);
        List<SnapshotObject> result = new ArrayList<>();
        for (Routine routine : routines) {
            String header = header(routine, parameters.getOrDefault(List.of(routine.type(), routine.name()), List.of()));
            String statement = options.routines() == DumpMode.FULL
                ? block(header + body(connection, routine))
                : header + (routine.function() ? FUNCTION_STUB : PROCEDURE_STUB);
            result.add(SnapshotObject.of(routine.function() ? SnapshotObject.Kind.FUNCTION : SnapshotObject.Kind.PROCEDURE, schema, routine.name(), statement));
        }
        return result;
    }

    /** The names of the schema's routines. A function and a procedure can share one. */
    static List<String> names(Connection connection, String schema) throws SQLException
    {
        return routines(connection, schema, null).stream().map(Routine::name).toList();
    }

    private static String header(Routine routine, List<String> parameters)
    {
        StringBuilder header = new StringBuilder("CREATE ").append(routine.type()).append(' ').append(routine.quotedName()).append('(');
        if (!parameters.isEmpty()) {
            header.append("\n  ").append(String.join(",\n  ", parameters)).append('\n');
        }
        header.append(')');
        if (routine.returns() != null) {
            header.append(" RETURNS ").append(routine.returns());
        }
        header.append('\n');
        if (!routine.comment().isEmpty()) {
            header.append(COMMENT).append(MySqlViewColumnHeader.quoteString(routine.comment())).append('\n');
        }
        return header.toString();
    }

    /** The statement in a {@code DELIMITER} block, without the {@code ;} at its end that {@link SnapshotFile} adds. */
    static String block(String statement)
    {
        String delimiter = DELIMITERS.getFirst();
        for (int i = 1; statement.contains(delimiter); i++) {
            delimiter = i < DELIMITERS.size() ? DELIMITERS.get(i) : "$" + i + "$";
        }
        // The delimiter has a line of its own, because the body can end with a -- comment.
        return "DELIMITER " + delimiter + "\n" + statement + "\n" + delimiter + "\nDELIMITER ";
    }

    /** The characteristics and the body of the routine. */
    private static String body(Connection connection, Routine routine) throws SQLException
    {
        String name = routine.schema() + "." + routine.name();
        if (!routine.language().equalsIgnoreCase("SQL")) {
            throw new SQLException("The " + routine.type().toLowerCase(Locale.ROOT) + " " + name + " is written in " + routine.language()
                + ". The routine mode full dumps only routines written in SQL: exclude it from the dump, or use the mode signatures");
        }
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW CREATE " + routine.type() + " " + routine.quotedName())) {
            if (!rs.next()) {
                throw new SQLException("SHOW CREATE " + routine.type() + " returned nothing for " + name);
            }
            String sqlMode = Objects.requireNonNullElse(rs.getString(2), "");
            String create = rs.getString(3);
            if (create == null) {
                throw new SQLException("MySQL does not show this user the body of " + name + ", which the routine mode full dumps. Grant the user the SHOW_ROUTINE privilege, or use the mode signatures");
            }
            return body(create, sqlMode);
        }
    }

    /**
     * The characteristics without the comment, then the body, from a {@code SHOW CREATE FUNCTION} or {@code SHOW CREATE PROCEDURE} statement.
     *
     * @param sqlMode the routine's own SQL mode, in which the statement is written
     */
    static String body(String showCreate, String sqlMode)
    {
        // A checkout can turn the line ends of the snapshot into either kind.
        String create = showCreate.replace("\r\n", "\n");
        int rest = create.indexOf('\n', parameterListEnd(create, sqlMode)) + 1;
        if (rest == 0) {
            throw new IllegalArgumentException("Not a SHOW CREATE statement of a routine: " + showCreate);
        }
        Matcher matcher = CHARACTERISTICS.matcher(create).region(rest, create.length());
        String characteristics = matcher.lookingAt() ? matcher.group() : "";
        int body = rest + characteristics.length();
        if (create.startsWith(COMMENT, body)) {
            MySqlLexer lexer = new MySqlLexer(create.substring(body + COMMENT.length()));
            lexer.string();
            body += COMMENT.length() + lexer.offset() + 1;
        }
        return characteristics + create.substring(body);
    }

    /**
     * Where the parameter list ends, behind its closing parenthesis. {@code SHOW CREATE} prints the list as its author typed it, comments included,
     * and in the SQL mode of the routine.
     */
    private static int parameterListEnd(String create, String sqlMode)
    {
        List<String> modes = List.of(sqlMode.split(","));
        boolean backslashEscapes = !modes.contains("NO_BACKSLASH_ESCAPES");
        boolean doubleQuotedIdentifiers = modes.contains("ANSI_QUOTES");
        int depth = 0;
        int at = 0;
        while (at < create.length()) {
            char ch = create.charAt(at);
            switch (ch) {
                case '`' -> at = quotedEnd(create, at, false);
                case '\'' -> at = quotedEnd(create, at, backslashEscapes);
                case '"' -> at = quotedEnd(create, at, backslashEscapes && !doubleQuotedIdentifiers);
                case '(' -> {
                    depth++;
                    at++;
                }
                case ')' -> {
                    depth--;
                    at++;
                    if (depth == 0) {
                        return at;
                    }
                }
                default -> {
                    if (create.startsWith("/*", at)) {
                        at = after(create, "*/", at + 2);
                    } else if (ch == '#' || (create.startsWith("--", at) && at + 2 < create.length() && Character.isWhitespace(create.charAt(at + 2)))) {
                        at = after(create, "\n", at);
                    } else {
                        at++;
                    }
                }
            }
        }
        throw new IllegalArgumentException("No parameter list in the SHOW CREATE statement of a routine: " + create);
    }

    private static int quotedEnd(String sql, int start, boolean backslashEscapes)
    {
        char quote = sql.charAt(start);
        for (int at = start + 1; at < sql.length(); at++) {
            char ch = sql.charAt(at);
            if (ch == '\\' && backslashEscapes) {
                at++;
            } else if (ch == quote) {
                // A doubled quote ends one quoted part and starts the next, which changes nothing here.
                return at + 1;
            }
        }
        return sql.length();
    }

    private static int after(String sql, String end, int from)
    {
        int at = sql.indexOf(end, from);
        return at < 0 ? sql.length() : at + end.length();
    }

    /** The default collation of all these schemas, or null when they differ in it. */
    private static @Nullable String commonCollation(Connection connection, List<String> schemas) throws SQLException
    {
        Set<String> collations = new HashSet<>();
        for (String schema : schemas) {
            try (PreparedStatement statement = connection.prepareStatement("SELECT DEFAULT_COLLATION_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
                statement.setString(1, schema);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        collations.add(rs.getString(1));
                    }
                }
            }
        }
        return collations.size() == 1 ? collations.iterator().next() : null;
    }

    private static List<Routine> routines(Connection connection, String schema, @Nullable String defaultCollation) throws SQLException
    {
        List<Routine> result = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT ROUTINE_NAME, ROUTINE_TYPE, DTD_IDENTIFIER, CHARACTER_SET_NAME, COLLATION_NAME, ROUTINE_COMMENT, EXTERNAL_LANGUAGE"
                + " FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ? AND ROUTINE_TYPE IN ('FUNCTION', 'PROCEDURE')")) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    boolean function = "FUNCTION".equals(rs.getString(2));
                    result.add(new Routine(schema, rs.getString(1), function, function ? type(rs.getString(3), rs.getString(4), rs.getString(5), defaultCollation) : null,
                        Objects.requireNonNullElse(rs.getString(6), ""), Objects.requireNonNullElse(rs.getString(7), "SQL")));
                }
            }
        }
        return result;
    }

    /** The parameter definitions of the schema's routines in order, by routine type and name. */
    private static Map<List<String>, List<String>> parameters(Connection connection, String schema, @Nullable String defaultCollation) throws SQLException
    {
        Map<List<String>, List<String>> result = new HashMap<>();
        // Position 0 is a function's return value.
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT SPECIFIC_NAME, ROUTINE_TYPE, PARAMETER_MODE, PARAMETER_NAME, DTD_IDENTIFIER, CHARACTER_SET_NAME, COLLATION_NAME"
                + " FROM information_schema.PARAMETERS WHERE SPECIFIC_SCHEMA = ? AND ORDINAL_POSITION > 0 ORDER BY SPECIFIC_NAME, ROUTINE_TYPE, ORDINAL_POSITION")) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String mode = "PROCEDURE".equals(rs.getString(2)) ? rs.getString(3) + " " : "";
                    result.computeIfAbsent(List.of(rs.getString(2), rs.getString(1)), key -> new ArrayList<>())
                        .add(mode + MySqlViewColumnHeader.quoteIdentifier(rs.getString(4)) + " " + type(rs.getString(5), rs.getString(6), rs.getString(7), defaultCollation));
                }
            }
        }
        return result;
    }

    /**
     * A type in MySQL's own spelling, with the character set and collation unless they are the default of every schema in the dump. A type without them
     * takes the default of the database that is current when the routine is created, whatever schema the routine goes into. A character set that affects
     * the length of a text type is always there, for {@link MySqlRoutineReader}.
     */
    private static String type(String dtdIdentifier, @Nullable String characterSet, @Nullable String collation, @Nullable String defaultCollation)
    {
        boolean isDefault = Objects.equals(collation, defaultCollation) && !MySqlTextTypes.affectsLength(characterSet);
        return characterSet == null || collation == null || isDefault ? dtdIdentifier : dtdIdentifier + " CHARACTER SET " + characterSet + " COLLATE " + collation;
    }
}
