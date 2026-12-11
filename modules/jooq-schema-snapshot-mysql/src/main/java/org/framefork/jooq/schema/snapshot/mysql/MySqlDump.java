package org.framefork.jooq.schema.snapshot.mysql;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jspecify.annotations.Nullable;

/**
 * What is mysqldump's own in one file of {@code mysqldump --no-data} output, for {@link MySqlStatementSplitter}. mysqldump prints a table as
 * {@code SHOW CREATE TABLE} does. Around that, it prints statements that say nothing jOOQ reads, which the splitter skips, and it wraps a view into
 * version comments.
 *
 * <p>The statements to skip are a fixed list in the exact form mysqldump prints. Any other statement fails in the splitter, so that a table, or a
 * change to one, is never skipped.
 */
final class MySqlDump
{

    private static final String NAME = "(?:`(?:[^`]++|``)++`|\"[^\"]+\"|[\\w$]+)";
    private static final String QUALIFIED_NAME = NAME + "(?:\\." + NAME + ")?";
    private static final Pattern VERSION_COMMENT_START = Pattern.compile("\\s*/\\*!\\d{5,6} ");
    /** The GTID set is the only value over several lines, one quoted text. */
    private static final Pattern SET = Pattern.compile("SET (?:@@GLOBAL\\.GTID_PURGED ?=(?:/\\*!\\d{5} '\\+'\\*/ )?'[^']*'|(?:GLOBAL )?(?:@{0,2}[\\w.]+ *=|NAMES )[^\\n]*)");
    private static final List<Pattern> SKIPPED = List.of(
        Pattern.compile("DROP (?:DATABASE|TABLE|VIEW|FUNCTION|PROCEDURE|LIBRARY|TRIGGER|EVENT) (?:IF EXISTS )?" + QUALIFIED_NAME),
        Pattern.compile("CREATE DATABASE (?:/\\*!\\d{5} IF NOT EXISTS\\*/ )?" + NAME + "(?: /\\*!\\d{5} [^*;]*\\*/)*"),
        Pattern.compile("ALTER DATABASE " + NAME + " CHARACTER SET \\w+ COLLATE \\w+"),
        // Around the rows of a table.
        Pattern.compile("LOCK TABLES " + NAME + " WRITE"),
        Pattern.compile("UNLOCK TABLES"),
        Pattern.compile("ALTER TABLE " + NAME + " (?:DISABLE|ENABLE) KEYS"),
        Pattern.compile("set autocommit=0|commit"),
        Pattern.compile("/\\*! FLUSH PRIVILEGES \\*/"));
    private static final Pattern DROP = Pattern.compile("DROP (?:TABLE|VIEW) (?:IF EXISTS )?(" + NAME + ")(?:\\.(" + NAME + "))?");
    private static final Pattern INSERT = Pattern.compile("(?:INSERT +(?:IGNORE )?|REPLACE +)INTO " + QUALIFIED_NAME + " *(?:\\([^()]*\\) *)?VALUES\\s*(?=\\()");
    private static final Pattern PLACEHOLDER = Pattern.compile("CREATE VIEW (`(?:[^`]++|``)++`) AS SELECT\\s+1 AS `(?:[^`]++|``)++`(?:,\\s*1 AS `(?:[^`]++|``)++`)*");
    private static final Pattern VIEW = Pattern.compile("CREATE (?:ALGORITHM=\\w+ )?(?:DEFINER=.*? )?(?:SQL SECURITY \\w+ )?VIEW `.*", Pattern.DOTALL);
    private static final Pattern CHECK_OPTION = Pattern.compile(" WITH (?:CASCADED|LOCAL) CHECK OPTION$");
    private static final Pattern ROUTINE = Pattern.compile("CREATE +(?:DEFINER=.*? )?(FUNCTION|PROCEDURE|LIBRARY) (`(?:[^`]++|``)++`|\"[^\"]+\")(?!\\.).*", Pattern.DOTALL);
    private static final Pattern TRIGGER_OR_EVENT =
        Pattern.compile("/\\*!\\d{5} CREATE\\*/ (?:/\\*!\\d{5}(?: DEFINER=.*?)?\\*/ )?/\\*!\\d{5} (?:TRIGGER|EVENT) .*\\*/", Pattern.DOTALL);

    /** The line that names the database of a dump of one, and the first one of several. */
    private static final Pattern DATABASE = Pattern.compile("-- Host: .*? {4}Database: ?(.*)");
    /** The last line of a dump. */
    static final String COMPLETED = "-- Dump completed";
    private static final Set<String> SYSTEM_SCHEMAS = Set.of("mysql", "sys", "information_schema", "performance_schema");

    private record View(@Nullable String schema, String name)
    {
    }

    private boolean found;
    private boolean cutOff;
    /** Whether the header comment has come, and the closing one of the same dump has not. */
    private boolean open;
    private final List<String> routines = new ArrayList<>();
    /** The line of the placeholder of each view. */
    private final Map<View, Integer> placeholders = new LinkedHashMap<>();

    /** Whether the file has held a statement so far that mysqldump prints and the dumper does not. */
    boolean found()
    {
        return found;
    }

    /** Whether the file has the header comment of a dump, but not the closing one. */
    boolean cutOff()
    {
        return cutOff || open;
    }

    /** The functions and procedures skipped so far, for a warning. */
    List<String> routines()
    {
        return routines;
    }

    /**
     * Whether to skip the statement.
     *
     * @param schema the schema of an unqualified name, or null
     * @param line the statement's line
     */
    boolean skips(String sql, @Nullable String schema, int line)
    {
        String comment = versionComments(sql, 1);
        String statement = (comment != null ? comment : sql).strip();
        Matcher placeholder = PLACEHOLDER.matcher(statement);
        boolean skipped;
        if (comment != null && placeholder.matches()) {
            if (!isSystemSchema(schema)) {
                placeholders.put(new View(schema, MySqlLexer.unquoteIdentifier(placeholder.group(1))), line);
            }
            skipped = true;
        } else {
            skipped = isInsert(statement)
                || ((SET.matcher(statement).matches() || SKIPPED.stream().anyMatch(pattern -> pattern.matcher(statement).matches())) && isOneStatement(statement));
        }
        found |= skipped;
        return skipped;
    }

    /** The name of the table or view that a skipped statement drops, with its schema, or null when it drops none. */
    static @Nullable String dropped(String sql, @Nullable String schema)
    {
        String comment = versionComments(sql, 1);
        Matcher drop = DROP.matcher((comment != null ? comment : sql).strip());
        if (!drop.matches()) {
            return null;
        }
        return drop.group(2) != null ? unquote(drop.group(1)) + "." + unquote(drop.group(2)) : schema + "." + unquote(drop.group(1));
    }

    private static String unquote(String name)
    {
        return name.startsWith("`") || name.startsWith("\"") ? MySqlLexer.unquoteIdentifier(name) : name;
    }

    /**
     * Reads a comment line between two statements: the database that mysqldump's header comment names, the empty string when it names none, or null when
     * the line is no such comment.
     *
     * @param index the line's index
     */
    @Nullable String headerDatabase(String[] lines, int index)
    {
        String line = lines[index].stripTrailing();
        if (line.startsWith(COMPLETED)) {
            open = false;
        }
        Matcher database = DATABASE.matcher(line);
        if (!database.matches() || index < 2 || !lines[index - 2].startsWith("-- MySQL dump ")) {
            return null;
        }
        cutOff |= open;
        open = true;
        return database.group(1).strip();
    }

    /** Whether the schema is one of MySQL's own, which {@code --all-databases} dumps in part. */
    static boolean isSystemSchema(@Nullable String schema)
    {
        return schema != null && SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT));
    }

    /** The {@code CREATE VIEW} statement in mysqldump's version comments, without the check option, or null when the statement is none. */
    @Nullable String view(String sql)
    {
        String statement = versionComments(sql, Integer.MAX_VALUE);
        if (statement == null || !VIEW.matcher(statement).matches()) {
            return null;
        }
        found = true;
        return CHECK_OPTION.matcher(statement).replaceFirst("");
    }

    /**
     * Skips a {@code DELIMITER} block of mysqldump, which holds one trigger, event, function or procedure, whose body can hold anything. Statements about
     * the session stand around an event.
     *
     * @param start the index of the {@code DELIMITER} line
     * @return the index of the {@code DELIMITER ;} line that ends the block
     * @throws MySqlDdlException when the block holds something else
     */
    int skipBlock(String fileName, String[] lines, int start, String delimiter, @Nullable String schema)
    {
        int statementStart = start + 1;
        for (int i = start + 1; i < lines.length; i++) {
            String line = lines[i].stripTrailing();
            // A body can hold a line DELIMITER ; as well.
            if (statementStart == i && line.equals("DELIMITER ;")) {
                found = true;
                return i;
            }
            if (line.endsWith(delimiter)) {
                String sql = String.join("\n", List.of(lines).subList(statementStart, i)) + "\n" + line.substring(0, line.length() - delimiter.length());
                skipCode(fileName + ":" + (statementStart + 1), sql.strip(), schema);
                statementStart = i + 1;
            }
        }
        throw new MySqlDdlException(fileName + ":" + (start + 1) + ": no DELIMITER ; ends this DELIMITER block");
    }

    private void skipCode(String location, String sql, @Nullable String schema)
    {
        Matcher routine = ROUTINE.matcher(sql);
        if (routine.matches()) {
            if (!routine.group(1).equals("LIBRARY") && !isSystemSchema(schema)) {
                String name = MySqlLexer.unquoteIdentifier(routine.group(2));
                routines.add(schema == null ? name : schema + "." + name);
            }
        } else if (!TRIGGER_OR_EVENT.matcher(sql).matches() && !skips(sql, schema, 0)) {
            throw new MySqlDdlException(location + ": expected a trigger, event, function or procedure as mysqldump prints it, or as a snapshot holds it with its schema");
        }
    }

    /** Fails when mysqldump has left out a view that it wrote a placeholder of. */
    void requireViews(String fileName, List<SnapshotStatement> statements)
    {
        placeholders.forEach((view, line) -> {
            if (statements.stream().noneMatch(statement -> view.name().equals(statement.name()) && (view.schema() == null || view.schema().equals(statement.schema())))) {
                throw new MySqlDdlException(fileName + ":" + line + ": the file has mysqldump's placeholder of the view "
                    + (view.schema() == null ? "" : view.schema() + ".") + view.name() + ", but not the view");
            }
        });
    }

    /** The contents of the version comments that make up the whole statement, with a space between them, or null when it is not up to {@code max} of them. */
    private static @Nullable String versionComments(String sql, int max)
    {
        List<String> contents = new ArrayList<>();
        Matcher start = VERSION_COMMENT_START.matcher(sql);
        int end = sql.stripTrailing().length();
        int position = 0;
        while (position < end) {
            if (contents.size() == max || !start.region(position, end).lookingAt()) {
                return null;
            }
            int close = commentEnd(sql, start.end());
            if (close < 0) {
                return null;
            }
            contents.add(sql.substring(start.end(), close).strip());
            position = close + 2;
        }
        return contents.isEmpty() ? null : String.join(" ", contents);
    }

    /** Where the first {@code *}{@code /} outside of quoted text starts, or -1. */
    private static int commentEnd(String sql, int from)
    {
        char quote = 0;
        for (int i = from; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (quote != 0) {
                // A doubled quote ends the quoted text and starts it again.
                if (ch == '\\' && quote != '`') {
                    i++;
                } else if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '\'' || ch == '`' || ch == '"') {
                quote = ch;
            } else if (sql.startsWith("*/", i)) {
                return i;
            }
        }
        return -1;
    }

    /** Whether the statement is {@code INSERT INTO … VALUES (…), (…)}, or {@code REPLACE}, and nothing else. */
    private static boolean isInsert(String statement)
    {
        Matcher insert = INSERT.matcher(statement);
        if (!insert.lookingAt()) {
            return false;
        }
        MySqlLexer lexer = new MySqlLexer(statement.substring(insert.end()));
        try {
            while (true) {
                lexer.parenthesised();
                if (lexer.done()) {
                    return true;
                }
                lexer.expect(",");
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Whether no {@code ;} stands outside of quoted text. */
    private static boolean isOneStatement(String statement)
    {
        MySqlLexer lexer = new MySqlLexer(statement);
        try {
            while (!lexer.done()) {
                if (lexer.next().equals(";")) {
                    return false;
                }
            }
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
