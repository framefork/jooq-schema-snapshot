package org.framefork.jooq.schema.snapshot.mysql;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.jspecify.annotations.Nullable;

/**
 * The input stage of {@link MySqlDdlReader}: splits a file of MySQL's canonical {@code SHOW CREATE} output, and of the routines
 * {@link MySqlRoutineDumper} writes, into its statements, each with the {@link ViewColumnHeader} above it, and names the object each one creates,
 * without parsing it further. It splits the output of {@code mysqldump --no-data} as well: {@link MySqlDump} tells what to skip there.
 */
final class MySqlStatementSplitter
{

    private MySqlStatementSplitter()
    {
    }

    /** A statement with its view column header, before parsing. */
    record RawStatement(SnapshotStatement statement, String sql, List<String> header, List<Integer> headerLines, int sqlLine, @Nullable String currentSchema)
    {
    }

    private static final Pattern PER_OBJECT = Pattern.compile("^([^.]+)\\.(.+)\\.sql$");
    private static final Pattern DELIMITER = Pattern.compile("^DELIMITER (\\S+)$");
    /** The {@code USE} of MySQL's client, which ends with the line. */
    private static final Pattern USE =
        Pattern.compile("\\s*USE\\s+(`(?:[^`]++|``)++`|\"[^\"]+\"|[^\\s;`\"']+)\\s*;?\\s*(?:(?:--\\s|#).*|/\\*.*\\*/\\s*;?\\s*)?", Pattern.CASE_INSENSITIVE);

    /** A routine in the form of the dumper, which always names the schema, and no definer. */
    private static final Pattern OWN_ROUTINE = Pattern.compile("^CREATE (?:FUNCTION|PROCEDURE) `(?:[^`]|``)+`\\.`");

    /**
     * @param defaultSchema the schema of an object for which neither its name, nor a {@code USE} or mysqldump's header comment above it gives one, or null to
     *     take it from the file name
     * @param dump collects what is mysqldump's in the file
     */
    static List<RawStatement> split(String fileName, String content, @Nullable String defaultSchema, MySqlDump dump)
    {
        // A checkout with core.autocrlf can turn the file's line ends into CRLF.
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
        CurrentSchema current = new CurrentSchema(fileName, defaultSchema);
        List<RawStatement> result = new ArrayList<>();
        List<String> header = new ArrayList<>();
        List<Integer> headerLines = new ArrayList<>();
        int lastNonBlank = lines.length - 1;
        while (lastNonBlank >= 0 && lines[lastNonBlank].isBlank()) {
            lastNonBlank--;
        }
        int textStart = -1;
        int sqlStart = -1;
        for (int i = 0; i <= lastNonBlank; i++) {
            String line = lines[i];
            if (sqlStart < 0) {
                if (line.isBlank()) {
                    continue;
                }
                if (textStart < 0) {
                    textStart = i;
                }
                if (ViewColumnHeader.isHeaderLine(line)) {
                    header.add(ViewColumnHeader.payload(line));
                    headerLines.add(i + 1);
                    continue;
                }
                if (line.startsWith("--")) {
                    String database = dump.headerDatabase(lines, i);
                    if (database != null) {
                        current.set(database);
                    }
                    continue;
                }
                Matcher use = USE.matcher(line);
                if (use.matches()) {
                    requireNoHeader(fileName, header, headerLines);
                    String name = use.group(1);
                    current.set(name.startsWith("`") || name.startsWith("\"") ? MySqlLexer.unquoteIdentifier(name) : name);
                    String text = String.join("\n", List.of(lines).subList(textStart, i + 1)).strip();
                    result.add(new RawStatement(new SnapshotStatement(null, String.valueOf(current.schema()), text, textStart + 1), line.strip(), List.of(), List.of(), i + 1, current.schema()));
                    textStart = -1;
                    continue;
                }
                String currentSchema = current.schema();
                Matcher block = DELIMITER.matcher(line.stripTrailing());
                if (block.matches()) {
                    if (i == lastNonBlank || !OWN_ROUTINE.matcher(lines[i + 1]).find()) {
                        requireNoHeader(fileName, header, headerLines);
                        i = dump.skipBlock(fileName, lines, i, block.group(1), currentSchema);
                        textStart = -1;
                        continue;
                    }
                    int end = blockEnd(fileName, lines, i, block.group(1));
                    String sql = String.join("\n", List.of(lines).subList(i + 1, end)).strip();
                    String text = String.join("\n", List.of(lines).subList(textStart, end + 2)).strip();
                    result.add(new RawStatement(statement(fileName, i + 2, sql, currentSchema, dump, text, textStart + 1), sql, List.copyOf(header), List.copyOf(headerLines), i + 2, currentSchema));
                    header.clear();
                    headerLines.clear();
                    textStart = -1;
                    i = end + 1;
                    continue;
                }
                sqlStart = i;
            }
            // A statement ends with ; at the end of a line, the last one also with the end of the file.
            if (line.stripTrailing().endsWith(";") || i == lastNonBlank) {
                String sql = String.join("\n", List.of(lines).subList(sqlStart, i + 1)).strip();
                if (sql.endsWith(";")) {
                    sql = sql.substring(0, sql.length() - 1);
                }
                String text = String.join("\n", List.of(lines).subList(textStart, i + 1)).strip();
                int textLine = textStart + 1;
                int sqlLine = sqlStart + 1;
                textStart = -1;
                sqlStart = -1;
                String currentSchema = current.schema();
                if (dump.skips(sql, currentSchema, sqlLine)) {
                    requireNoHeader(fileName, header, headerLines);
                    String dropped = MySqlDump.dropped(sql, currentSchema);
                    if (dropped != null && result.stream().anyMatch(raw -> raw.statement().schema() != null && raw.statement().qualifiedName().equals(dropped))) {
                        throw new MySqlDdlException(fileName + ":" + sqlLine + ": the file drops " + dropped + ", which it creates above");
                    }
                    continue;
                }
                String view = dump.view(sql);
                if (view != null) {
                    sql = view;
                }
                SnapshotStatement statement = statement(fileName, sqlLine, sql, currentSchema, dump, text, textLine);
                // Only mysqldump dumps these, with all databases.
                if (!dump.found() || !MySqlDump.isSystemSchema(statement.schema())) {
                    result.add(new RawStatement(statement, sql, List.copyOf(header), List.copyOf(headerLines), sqlLine, currentSchema));
                }
                header.clear();
                headerLines.clear();
            }
        }
        if (!header.isEmpty()) {
            throw new MySqlDdlException(fileName + ":" + headerLines.getFirst() + ": a " + ViewColumnHeader.MARKER.strip() + " header without a CREATE VIEW below it");
        }
        dump.requireViews(fileName, result.stream().map(RawStatement::statement).toList());
        return result;
    }

    /** The schema of an unqualified name at the place in the file. What the file says goes before the default. */
    private static final class CurrentSchema
    {

        private final @Nullable String otherwise;
        private @Nullable String named;

        CurrentSchema(String fileName, @Nullable String defaultSchema)
        {
            Matcher perObject = PER_OBJECT.matcher(fileName);
            this.otherwise = defaultSchema != null || !perObject.matches() ? defaultSchema : perObject.group(1);
        }

        /** @param schema what a {@code USE} or the header comment of mysqldump names, empty when the header is of several databases */
        void set(String schema)
        {
            named = schema.isEmpty() ? null : schema;
        }

        @Nullable String schema()
        {
            return named != null ? named : otherwise;
        }
    }

    private static void requireNoHeader(String fileName, List<String> header, List<Integer> headerLines)
    {
        if (!header.isEmpty()) {
            throw new MySqlDdlException(fileName + ":" + headerLines.getFirst() + ": a " + ViewColumnHeader.MARKER.strip() + " header belongs only above a CREATE VIEW");
        }
    }

    /**
     * The line that ends the statement of a {@code DELIMITER} block, the first one that holds only the delimiter. The block holds one statement, and
     * {@code DELIMITER ;} follows it.
     */
    private static int blockEnd(String fileName, String[] lines, int start, String delimiter)
    {
        for (int i = start + 1; i < lines.length; i++) {
            if (lines[i].stripTrailing().equals(delimiter)) {
                if (i + 1 < lines.length && lines[i + 1].stripTrailing().equals("DELIMITER ;")) {
                    return i;
                }
                throw new MySqlDdlException(fileName + ":" + (i + 2) + ": expected DELIMITER ; after the statement of the DELIMITER block");
            }
        }
        throw new MySqlDdlException(fileName + ":" + (start + 1) + ": no line " + delimiter + " ends the statement of this DELIMITER block");
    }

    private static SnapshotStatement statement(String fileName, int sqlLine, String sql, @Nullable String currentSchema, MySqlDump dump, String text, int textLine)
    {
        String[] name = objectName(fileName, sqlLine, sql);
        String schema = name[0] != null ? name[0] : currentSchema;
        if (schema == null) {
            if (dump.found()) {
                throw new MySqlDdlException(fileName + ":" + sqlLine + ": no schema for " + name[1] + ". The file is mysqldump output that does not name its database."
                    + " Set schemas = listOf(\"…\") in jooqSchemaSnapshot { } (without the Gradle plugin, the property defaultSchema of MySqlSnapshotDatabase or the parameter"
                    + " defaultSchema of MySqlDdlReader), or dump again with mysqldump --databases. You can also add a USE statement to the file");
            }
            throw new MySqlDdlException(fileName + ":" + sqlLine + ": no schema for " + name[1]
                + "; qualify the name (`schema`.`" + name[1] + "`), add a USE statement above it, name the file <schema>.<object>.sql, or name the default schema: one entry in jooqSchemaSnapshot { schemas },"
                + " the property defaultSchema of MySqlSnapshotDatabase, or the parameter defaultSchema of MySqlDdlReader");
        }
        return new SnapshotStatement(schema, name[1], text, textLine);
    }

    /** The schema (or null when unqualified) and the name of the object a statement creates. */
    private static String[] objectName(String fileName, int line, String sql)
    {
        MySqlLexer lexer = new MySqlLexer(sql);
        try {
            lexer.expect("CREATE");
            if (lexer.peekIs("TABLE")) {
                lexer.next();
                if (lexer.peekIs("IF")) {
                    lexer.next();
                    lexer.expect("NOT");
                    lexer.expect("EXISTS");
                }
            } else if (lexer.peekIs("FUNCTION") || lexer.peekIs("PROCEDURE")) {
                lexer.next();
            } else {
                // CREATE ALGORITHM=… SQL SECURITY … VIEW
                while (!lexer.done() && !lexer.peekIs("VIEW")) {
                    if (lexer.peekIs("TABLE") || lexer.peek().equals("(")) {
                        break;
                    }
                    lexer.next();
                }
                lexer.expect("VIEW");
            }
            String first = lexer.identifier();
            if (lexer.peek().equals(".")) {
                lexer.next();
                return new String[] {first, lexer.identifier()};
            }
            return new String[] {null, first};
        } catch (IllegalArgumentException e) {
            throw new MySqlDdlException(fileName + ":" + line + ": expected CREATE TABLE or CREATE VIEW as SHOW CREATE prints it, or a CREATE FUNCTION or CREATE PROCEDURE of a snapshot ("
                + e.getMessage() + ")", e);
        }
    }
}
