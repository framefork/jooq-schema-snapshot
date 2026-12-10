package org.framefork.jooq.schema.snapshot.mysql;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.jspecify.annotations.Nullable;

/**
 * The input stage of {@link MySqlDdlReader}: splits a file of MySQL's canonical {@code SHOW CREATE} output into its statements, each with the
 * {@link ViewColumnHeader} above it, and names the object each one creates, without parsing it further. The parser stage takes the statements it
 * yields, so another input format, such as {@code mysqldump} output, can come in as a second splitter.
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

    /** The view column header marker of the library's first, unpublished versions. */
    private static final String OLD_MARKER = "-- @column ";

    private static final Pattern USE = Pattern.compile("^USE (`(?:[^`]|``)+`)$");

    static List<RawStatement> split(String fileName, String content)
    {
        Matcher perObject = Pattern.compile("^([^.]+)\\.(.+)\\.sql$").matcher(fileName);
        String currentSchema = perObject.matches() ? perObject.group(1) : null;
        // A checkout with core.autocrlf can turn the file's line ends into CRLF.
        String[] lines = content.replace("\r\n", "\n").split("\n", -1);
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
                if (line.startsWith(OLD_MARKER)) {
                    throw new MySqlDdlException(fileName + ":" + (i + 1) + ": a view column header line with the old marker '" + OLD_MARKER.strip()
                        + "'; the marker is now '" + ViewColumnHeader.MARKER.strip() + "', so export the snapshot again");
                }
                if (line.startsWith("--")) {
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
                Matcher use = USE.matcher(sql);
                SnapshotStatement statement;
                if (use.matches()) {
                    if (!header.isEmpty()) {
                        throw new MySqlDdlException(fileName + ":" + headerLines.getFirst() + ": a " + ViewColumnHeader.MARKER.strip() + " header belongs only above a CREATE VIEW");
                    }
                    currentSchema = MySqlLexer.unquoteIdentifier(use.group(1));
                    statement = new SnapshotStatement(null, currentSchema, text, textStart + 1);
                } else {
                    String[] name = objectName(fileName, sqlStart + 1, sql);
                    String schema = name[0] != null ? name[0] : currentSchema;
                    if (schema == null) {
                        throw new MySqlDdlException(fileName + ":" + (sqlStart + 1) + ": no schema for " + name[1]
                            + "; qualify the name (`schema`.`" + name[1] + "`), add a USE statement above it, or name the file <schema>.<object>.sql");
                    }
                    statement = new SnapshotStatement(schema, name[1], text, textStart + 1);
                }
                result.add(new RawStatement(statement, sql, List.copyOf(header), List.copyOf(headerLines), sqlStart + 1, currentSchema));
                header.clear();
                headerLines.clear();
                textStart = -1;
                sqlStart = -1;
            }
        }
        if (!header.isEmpty()) {
            throw new MySqlDdlException(fileName + ":" + headerLines.getFirst() + ": a " + ViewColumnHeader.MARKER.strip() + " header without a CREATE VIEW below it");
        }
        return result;
    }

    /** The schema (or null when unqualified) and the name of the object a CREATE TABLE or CREATE VIEW creates. */
    private static String[] objectName(String fileName, int line, String sql)
    {
        MySqlLexer lexer = new MySqlLexer(sql);
        try {
            lexer.expect("CREATE");
            if (lexer.peekIs("TABLE")) {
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
            throw new MySqlDdlException(fileName + ":" + line + ": expected CREATE TABLE or CREATE VIEW as SHOW CREATE prints it (" + e.getMessage() + ")", e);
        }
    }
}
