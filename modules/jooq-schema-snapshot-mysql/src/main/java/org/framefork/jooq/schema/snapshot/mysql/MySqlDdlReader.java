package org.framefork.jooq.schema.snapshot.mysql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.UntypedView;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlRoutineReader.ParsedRoutine;
import org.framefork.schema.dump.format.MySqlViewPlaceholder;
import org.jooq.util.xml.jaxb.CheckConstraint;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jooq.util.xml.jaxb.IdentityGeneration;
import org.jooq.util.xml.jaxb.Index;
import org.jooq.util.xml.jaxb.IndexColumnUsage;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.KeyColumnUsage;
import org.jooq.util.xml.jaxb.ReferentialConstraint;
import org.jooq.util.xml.jaxb.Schema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.View;
import org.jspecify.annotations.Nullable;

/**
 * Reads MySQL 8 schema files, {@code SHOW CREATE TABLE} and {@code SHOW CREATE VIEW} statements and the functions and procedures of a dump, into
 * jOOQ's information_schema model, the one jOOQ's XMLDatabase generates code from. The model equals what jOOQ's XMLGenerator exports
 * from the live database through MySQLDatabase (with the ENUM columns written as {@link MySqlSnapshotDatabase} reads them), so code
 * generated from it equals code generated from the database, without one.
 *
 * <p>It reads only MySQL's own canonical output, as {@link MySqlSchemaDumper} or {@code mysqldump --no-data} writes it: one table element per line, backticked
 * identifiers, lower-case types, quoted defaults. Anything else fails with a {@link MySqlDdlException} naming the file and line, so a
 * construct the reader does not know fails the build instead of generating something wrong. Of a function or procedure, it reads the
 * parameters, the return type and the comment, and skips everything behind them.
 *
 * <p>A file holds any number of statements, each ending with {@code ;} at the end of a line or standing in a {@code DELIMITER} block.
 * Each object's schema comes from its qualified name ({@code CREATE TABLE `s`.`t`}), else from the last {@code USE `s`;} or header comment of
 * mysqldump above it in the file, else it is the {@code defaultSchema} of {@link #read(Collection, String)}, else it comes from a file name
 * {@code <schema>.<object>.sql}. Supported types of a column: the integer types,
 * {@code decimal}, {@code double}, {@code float}, {@code bit}, {@code date}, {@code datetime}, {@code timestamp}, {@code time}, {@code year},
 * {@code char}, {@code varchar}, {@code binary}, {@code varbinary}, the text and blob types, {@code json}, {@code enum}, {@code set}, the spatial
 * types and {@code vector}.
 *
 * <p>What it encodes is MySQL's, not jOOQ's: what {@code information_schema} reports for what {@code SHOW CREATE} prints, and which of
 * it MySQLDatabase reads. Both can change with a MySQL or jOOQ release, so a build that can start the database should compare this
 * reader's model with a live XMLGenerator export, table by table ({@link org.framefork.jooq.schema.snapshot.check.ModelDiff}).
 *
 * <p>A view's definition is taken as written. {@code information_schema.VIEWS}, which jOOQ reads, qualifies every table with its
 * schema, while {@code SHOW CREATE VIEW} and mysqldump leave out the view's own schema; {@link MySqlSchemaDumper} writes the qualified
 * form. From another source the view's DDL string in the generated code can differ in that qualification, nothing else.
 *
 * <p>From mysqldump's output, the reader takes the tables and views. It skips the functions and procedures with a warning, and everything that says
 * nothing about the schema's tables. mysqldump's output has no column types of views.
 *
 * <p>A view whose select is the dumper's placeholder ({@link MySqlViewPlaceholder}) has no definition in the model.
 *
 * <p>A view's column types are not in its DDL. The reader takes them from a {@link ViewColumnHeader} above the view when there is one,
 * infers them for a plain projection of one table ({@code select `s`.`t`.`c` AS `c`, … from `s`.`t`}, or without the view's own
 * schema), and fails otherwise. {@link #readPartially} reports such views instead.
 */
public final class MySqlDdlReader
{

    private static final String SQL_SUFFIX = ".sql";
    /** A version comment, or quoted text, which can hold what looks like one. */
    private static final Pattern VERSION_COMMENT = Pattern.compile("/\\*!\\d{5} (.*?) ?\\*/|'(?:[^'\\\\]++|\\\\.|'')*+'|`(?:[^`]++|``)*+`", Pattern.DOTALL);

    private MySqlDdlReader()
    {
    }

    /** Reads a file, or every {@code *.sql} file directly in a directory. */
    public static SnapshotReadResult read(Path fileOrDirectory) throws IOException
    {
        return read(List.of(fileOrDirectory));
    }

    /** {@link #read(Path)} with a default schema, as {@link #read(Collection, String)} takes it. */
    public static SnapshotReadResult read(Path fileOrDirectory, @Nullable String defaultSchema) throws IOException
    {
        return read(List.of(fileOrDirectory), defaultSchema);
    }

    /**
     * Reads the given files, and every {@code *.sql} file directly in the given directories, as one schema: a foreign key resolves only
     * into a table among them, and an object defined twice fails.
     */
    public static SnapshotReadResult read(Collection<Path> filesOrDirectories) throws IOException
    {
        return read(filesOrDirectories, null);
    }

    /**
     * {@link #read(Collection)} with a default schema, such as for mysqldump's output of one database, which does not name it.
     *
     * @param defaultSchema the schema of an object for which neither its name, nor a {@code USE} or mysqldump's header comment above it gives one, or
     *     null to take it from the file name
     */
    public static SnapshotReadResult read(Collection<Path> filesOrDirectories, @Nullable String defaultSchema) throws IOException
    {
        ModelBuilder builder = parse(filesOrDirectories, defaultSchema);
        SnapshotReadResult result = builder.build();
        if (!builder.untypedViews.isEmpty()) {
            throw new MySqlDdlException(missingHeader(builder.untypedViews.getFirst()));
        }
        return result;
    }

    /**
     * Reads the files as {@link #read(Collection, String)} does, and reports the views whose column types it cannot tell in place of failing on them. They are
     * in the model without columns.
     */
    public static PartialSnapshotReadResult readPartially(Collection<Path> filesOrDirectories, @Nullable String defaultSchema) throws IOException
    {
        ModelBuilder builder = parse(filesOrDirectories, defaultSchema);
        return new PartialSnapshotReadResult(builder.build(), builder.untypedViews, builder.foreign);
    }

    private static ModelBuilder parse(Collection<Path> filesOrDirectories, @Nullable String defaultSchema) throws IOException
    {
        List<Path> files = new ArrayList<>();
        for (Path path : filesOrDirectories) {
            if (Files.isDirectory(path)) {
                try (Stream<Path> list = Files.list(path)) {
                    List<Path> inDirectory = list.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().endsWith(SQL_SUFFIX)).toList();
                    if (inDirectory.isEmpty()) {
                        throw new MySqlDdlException("No " + SQL_SUFFIX + " files in " + path);
                    }
                    files.addAll(inDirectory);
                }
            } else {
                files.add(path);
            }
        }
        List<ParsedTable> tables = new ArrayList<>();
        List<ParsedRoutine> routines = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean foreign = false;
        for (Path file : files.stream().sorted(Comparator.comparing(file -> file.getFileName().toString())).toList()) {
            String content;
            try {
                content = SnapshotFile.read(file);
            } catch (SnapshotException e) {
                throw new MySqlDdlException(String.valueOf(e.getMessage()), e);
            }
            foreign |= parseFile(file.getFileName().toString(), content, defaultSchema, tables, routines, warnings);
        }
        return new ModelBuilder(tables, routines, warnings, foreign);
    }

    /**
     * Splits a schema file into its statements, without parsing them beyond the object name, for comparing two files object by object. A
     * {@code USE `s`} statement has no schema and the name {@code s}.
     *
     * @param fileName names the file in errors, and gives the default schema when it is {@code <schema>.<object>.sql}
     */
    public static List<SnapshotStatement> statements(String fileName, String content)
    {
        return MySqlStatementSplitter.split(fileName, content, null, new MySqlDump()).stream().map(MySqlStatementSplitter.RawStatement::statement).toList();
    }

    // ----------------------------------------------------------------------------------------------------------------------------
    // Parsing

    private static final class ParsedColumn
    {
        final String name;
        final String type;
        final List<String> args;
        final boolean unsigned;
        boolean nullable = true;
        @Nullable String defaultValue;
        /** Null when the definition names none. */
        @Nullable String characterSet;
        boolean autoIncrement;
        /** Whether MySQL adds INVISIBLE or NOT SECONDARY to the column's EXTRA. */
        boolean otherExtra;
        @Nullable String generated;
        @Nullable String generationOption;
        String comment = "";

        ParsedColumn(String name, String type, List<String> args, boolean unsigned)
        {
            this.name = name;
            this.type = type;
            this.args = args;
            this.unsigned = unsigned;
        }
    }

    private enum KeyType
    {
        PRIMARY, UNIQUE, INDEX
    }

    private record ParsedKey(String name, KeyType type, List<String> columns, boolean functional, Set<String> descending)
    {
    }

    private record ParsedForeignKey(String name, List<String> columns, String refSchema, String refTable, List<String> refColumns, String onDelete, String onUpdate)
    {
    }

    private record ParsedCheck(String name, String clause)
    {
    }

    /** A table or view by schema and name. */
    record SchemaObject(String schema, String name)
    {
    }

    private static final class ParsedTable
    {
        final String file;
        final int line;
        final String schema;
        final String name;
        final List<ParsedColumn> columns = new ArrayList<>();
        final List<ParsedKey> keys = new ArrayList<>();
        final List<ParsedForeignKey> foreignKeys = new ArrayList<>();
        final List<ParsedCheck> checks = new ArrayList<>();
        String comment = "";
        boolean view;
        /** Null for a table, and for a view whose select is a {@link MySqlViewPlaceholder}. */
        @Nullable String viewDefinition;
        /** A plain projection's source table and its (source column, alias) pairs, when the view has no header. */
        @Nullable SchemaObject viewSource;
        List<String[]> viewSourceColumns = List.of();
        /** Why the reader cannot tell a view's column types, when the view itself shows that it cannot. */
        @Nullable String untyped;

        ParsedTable(String file, int line, String schema, String name)
        {
            this.file = file;
            this.line = line;
            this.schema = schema;
            this.name = name;
        }

        boolean isView()
        {
            return view;
        }

        String qualifiedName()
        {
            return schema + "." + name;
        }

        String location()
        {
            return file + ":" + line;
        }
    }

    /** Whether the content is output of mysqldump: it holds a statement that mysqldump prints and {@link MySqlSchemaDumper} does not. */
    static boolean isMysqldump(String fileName, String content)
    {
        MySqlDump dump = new MySqlDump();
        try {
            // The default schema only keeps a file without one from failing.
            MySqlStatementSplitter.split(fileName, content, "", dump);
        } catch (MySqlDdlException e) {
            // What came before the statement that fails can still tell.
            return dump.found();
        }
        return dump.found();
    }

    /** Parses the file's objects into {@code tables}, which takes the views as well, and {@code routines}. Returns whether it is mysqldump output. */
    private static boolean parseFile(String fileName, String content, @Nullable String defaultSchema, List<ParsedTable> tables, List<ParsedRoutine> routines, List<String> warnings)
    {
        MySqlDump dump = new MySqlDump();
        List<MySqlStatementSplitter.RawStatement> statements = MySqlStatementSplitter.split(fileName, content, defaultSchema, dump);
        if (dump.found() && statements.stream().noneMatch(raw -> raw.sql().startsWith("CREATE TABLE "))) {
            throw new MySqlDdlException(fileName + " is mysqldump output without a CREATE TABLE. Dump the tables as well, without --no-create-info");
        }
        if (!dump.routines().isEmpty()) {
            warnings.add(fileName + " is mysqldump output, whose functions and procedures the reader leaves out: " + String.join(", ", dump.routines())
                + ". exportJooqSnapshot writes a snapshot that holds them");
        }
        if (dump.cutOff()) {
            warnings.add(fileName + " may be cut off: it has the header comment of mysqldump, but not the line " + MySqlDump.COMPLETED + ", which mysqldump writes last");
        }
        for (MySqlStatementSplitter.RawStatement raw : statements) {
            if (raw.statement().schema() == null) {
                continue;
            }
            boolean isTable = raw.sql().startsWith("CREATE TABLE ");
            boolean isRoutine = MySqlRoutineReader.isRoutine(raw.sql());
            if ((isTable || isRoutine) && !raw.header().isEmpty()) {
                throw new MySqlDdlException(fileName + ":" + raw.headerLines().getFirst() + ": a " + ViewColumnHeader.MARKER.strip() + " header belongs only above a CREATE VIEW");
            }
            if (isRoutine) {
                routines.add(MySqlRoutineReader.parse(fileName + ":" + raw.sqlLine(), raw.statement().schema(), raw.statement().name(), raw.sql()));
                continue;
            }
            ParsedTable table = new ParsedTable(fileName, raw.sqlLine(), raw.statement().schema(), raw.statement().name());
            if (isTable) {
                parseTable(table, raw.sql(), raw.sqlLine() - 1);
            } else {
                parseView(table, raw.sql(), raw.header(), raw.headerLines());
            }
            tables.add(table);
        }
        return dump.found();
    }

    private static void parseTable(ParsedTable table, String statement, int firstLineIndex)
    {
        String[] lines = statement.split("\n", -1);
        if (!lines[0].endsWith(" (")) {
            throw new MySqlDdlException(table.file + ":" + (firstLineIndex + 1) + ": expected the CREATE TABLE line to end with ( and one table element per line");
        }
        boolean closed = false;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.startsWith(")")) {
                // The table options and partitioning: nothing jOOQ reads but the table comment, and the character set where it decides the length of text columns.
                table.comment = tableComment(line);
                String characterSet = tableCharacterSet(line);
                table.columns.stream().filter(column -> column.characterSet == null).forEach(column -> column.characterSet = characterSet);
                closed = true;
                break;
            }
            if (line.endsWith(",")) {
                line = line.substring(0, line.length() - 1);
            }
            try {
                parseElement(table, unwrapVersionComments(line));
            } catch (IllegalArgumentException | IllegalStateException e) {
                throw new MySqlDdlException(table.file + ":" + (firstLineIndex + i + 1) + ": " + e.getMessage(), e);
            }
        }
        if (!closed) {
            throw new MySqlDdlException(table.location() + ": the CREATE TABLE has no closing line starting with )");
        }
    }

    private static String unwrapVersionComments(String line)
    {
        return VERSION_COMMENT.matcher(line).replaceAll(match -> Matcher.quoteReplacement(match.group(1) != null ? match.group(1) : match.group()));
    }

    private static void parseElement(ParsedTable table, String line)
    {
        MySqlLexer lexer = new MySqlLexer(line);
        if (line.startsWith("`")) {
            table.columns.add(parseColumn(lexer, false));
        } else if (line.startsWith("PRIMARY KEY")) {
            lexer.expect("PRIMARY");
            lexer.expect("KEY");
            KeyParts parts = keyParts(lexer);
            table.keys.add(new ParsedKey("PRIMARY", KeyType.PRIMARY, parts.columns, false, Set.of()));
        } else if (line.startsWith("UNIQUE KEY")) {
            lexer.expect("UNIQUE");
            lexer.expect("KEY");
            String name = lexer.identifier();
            KeyParts parts = keyParts(lexer);
            table.keys.add(new ParsedKey(name, KeyType.UNIQUE, parts.columns, parts.functional, parts.descending));
        } else if (line.startsWith("KEY")) {
            lexer.expect("KEY");
            String name = lexer.identifier();
            KeyParts parts = keyParts(lexer);
            table.keys.add(new ParsedKey(name, KeyType.INDEX, parts.columns, parts.functional, parts.descending));
        } else if (line.startsWith("FULLTEXT KEY") || line.startsWith("SPATIAL KEY")) {
            // MySQLDatabase reads FULLTEXT and SPATIAL keys from information_schema.STATISTICS like any other index.
            lexer.word();
            lexer.expect("KEY");
            String name = lexer.identifier();
            KeyParts parts = keyParts(lexer);
            table.keys.add(new ParsedKey(name, KeyType.INDEX, parts.columns, parts.functional, parts.descending));
        } else if (line.startsWith("CONSTRAINT") && line.contains(" FOREIGN KEY ")) {
            table.foreignKeys.add(parseForeignKey(table, lexer));
        } else if (line.startsWith("CONSTRAINT") && line.contains(" CHECK ")) {
            lexer.expect("CONSTRAINT");
            String name = lexer.identifier();
            lexer.expect("CHECK");
            table.checks.add(new ParsedCheck(name, informationSchemaExpression(lexer.parenthesised())));
        } else {
            throw new IllegalArgumentException("not a table element SHOW CREATE TABLE prints: " + line);
        }
    }

    /**
     * The {@code COMMENT='…'} among the table options of a {@code CREATE TABLE}'s closing line, or the empty string, as information_schema.TABLES
     * reports it. The options are tokenized, so a quoted value of another option that contains {@code COMMENT=} is not mistaken for it.
     */
    static String tableComment(String closingLine)
    {
        MySqlLexer lexer = new MySqlLexer(closingLine);
        while (!lexer.done()) {
            if (lexer.next().equalsIgnoreCase("COMMENT=")) {
                return MySqlLexer.unquoteString(lexer.string());
            }
        }
        return "";
    }

    /** The default character set among the table options of a {@code CREATE TABLE}'s closing line, or null when there is none. */
    private static @Nullable String tableCharacterSet(String closingLine)
    {
        MySqlLexer lexer = new MySqlLexer(closingLine);
        while (!lexer.done()) {
            String token = lexer.next();
            if (token.regionMatches(true, 0, "CHARSET=", 0, "CHARSET=".length())) {
                return token.substring("CHARSET=".length());
            }
        }
        return null;
    }

    private static ParsedForeignKey parseForeignKey(ParsedTable table, MySqlLexer lexer)
    {
        lexer.expect("CONSTRAINT");
        String name = lexer.identifier();
        lexer.expect("FOREIGN");
        lexer.expect("KEY");
        List<String> columns = identifierList(lexer);
        lexer.expect("REFERENCES");
        String refSchema = table.schema;
        String refTable = lexer.identifier();
        if (lexer.peek().equals(".")) {
            lexer.next();
            refSchema = refTable;
            refTable = lexer.identifier();
        }
        List<String> refColumns = identifierList(lexer);
        String onDelete = "NO ACTION";
        String onUpdate = "NO ACTION";
        while (!lexer.done()) {
            lexer.expect("ON");
            String which = lexer.word().toUpperCase(Locale.ROOT);
            String action = lexer.peekIs("SET") || lexer.peekIs("NO") ? lexer.word() + " " + lexer.word() : lexer.word();
            action = action.toUpperCase(Locale.ROOT);
            rule(action);
            switch (which) {
                case "DELETE" -> onDelete = action;
                case "UPDATE" -> onUpdate = action;
                default -> throw lexer.fail("expected ON DELETE or ON UPDATE");
            }
        }
        return new ParsedForeignKey(name, columns, refSchema, refTable, refColumns, onDelete, onUpdate);
    }

    /** @param header whether the definition is a line of a {@link ViewColumnHeader}, which holds a default as information_schema reports it */
    private static ParsedColumn parseColumn(MySqlLexer lexer, boolean header)
    {
        String name = lexer.identifier();
        String type = lexer.word().toLowerCase(Locale.ROOT);
        List<String> args = lexer.peek().equals("(") ? lexer.parenthesisedList() : List.of();
        boolean unsigned = false;
        if (lexer.peekIs("unsigned")) {
            lexer.next();
            unsigned = true;
        }
        ParsedColumn column = new ParsedColumn(name, type, args, unsigned);
        while (!lexer.done()) {
            String attribute = lexer.word().toUpperCase(Locale.ROOT);
            switch (attribute) {
                case "ZEROFILL", "VISIBLE" -> {
                }
                case "INVISIBLE" -> column.otherExtra = true;
                case "CHARACTER" -> {
                    lexer.expect("SET");
                    column.characterSet = lexer.word();
                }
                case "COLLATE", "SRID", "COLUMN_FORMAT", "STORAGE" -> lexer.word();
                case "ENGINE_ATTRIBUTE", "SECONDARY_ENGINE_ATTRIBUTE" -> lexer.string();
                case "NOT" -> {
                    if (lexer.peekIs("SECONDARY")) {
                        lexer.next();
                        column.otherExtra = true;
                    } else {
                        lexer.expect("NULL");
                        column.nullable = false;
                    }
                }
                case "NULL" -> column.nullable = true;
                case "AUTO_INCREMENT" -> column.autoIncrement = true;
                case "COMMENT" -> column.comment = MySqlLexer.unquoteString(lexer.string());
                case "ON" -> {
                    lexer.expect("UPDATE");
                    lexer.word();
                    if (!lexer.done() && lexer.peek().equals("(")) {
                        lexer.parenthesised();
                    }
                }
                case "GENERATED" -> {
                    lexer.expect("ALWAYS");
                    lexer.expect("AS");
                    column.generated = informationSchemaExpression(lexer.parenthesised());
                    column.generationOption = lexer.word().toUpperCase(Locale.ROOT);
                }
                case "DEFAULT" -> column.defaultValue = type.endsWith("binary") && !header ? parseBinaryDefault(lexer) : parseDefault(lexer);
                default -> throw lexer.fail("unexpected column attribute " + attribute);
            }
        }
        return column;
    }

    /** The default as information_schema.COLUMNS.COLUMN_DEFAULT stores it. */
    private static @Nullable String parseDefault(MySqlLexer lexer)
    {
        String next = lexer.peek();
        if (next.equals("(")) {
            return informationSchemaExpression(lexer.parenthesised());
        }
        if (next.startsWith("'")) {
            return MySqlLexer.unquoteString(lexer.string());
        }
        if (next.equalsIgnoreCase("NULL")) {
            lexer.next();
            return null;
        }
        if (next.equalsIgnoreCase("CURRENT_TIMESTAMP")) {
            String value = lexer.word();
            return !lexer.done() && lexer.peek().equals("(") ? value + "(" + lexer.parenthesised() + ")" : value;
        }
        if (next.equals("b")) {
            lexer.next();
            return "b" + lexer.string();
        }
        return lexer.word();
    }

    /**
     * The default of a {@code binary} or {@code varbinary} column. SHOW CREATE TABLE prints it as a string, or as {@code 0x00FF} when it is no UTF-8, and
     * information_schema reports its bytes in hexadecimal, up to the first zero byte.
     */
    private static @Nullable String parseBinaryDefault(MySqlLexer lexer)
    {
        String next = lexer.peek();
        byte[] bytes;
        if (next.startsWith("'")) {
            bytes = MySqlLexer.unquoteString(lexer.string()).getBytes(StandardCharsets.UTF_8);
        } else if (next.startsWith("0x")) {
            bytes = HexFormat.of().parseHex(lexer.word().substring(2));
        } else {
            return parseDefault(lexer);
        }
        if (bytes.length == 0) {
            return "";
        }
        int length = 0;
        while (length < bytes.length && bytes[length] != 0) {
            length++;
        }
        return "0x" + HexFormat.of().withUpperCase().formatHex(bytes, 0, length);
    }

    private record KeyParts(List<String> columns, boolean functional, Set<String> descending)
    {
    }

    /** Index key parts: {@code `col`}, a {@code `col`(24)} prefix, {@code `col` DESC}, or a functional {@code ((expr))} part. */
    private static KeyParts keyParts(MySqlLexer lexer)
    {
        MySqlLexer inner = new MySqlLexer(lexer.parenthesised());
        List<String> columns = new ArrayList<>();
        Set<String> descending = new HashSet<>();
        boolean functional = false;
        while (!inner.done()) {
            if (inner.peek().equals("(")) {
                inner.parenthesised();
                functional = true;
            } else {
                columns.add(inner.identifier());
            }
            while (!inner.done() && !inner.peek().equals(",")) {
                if (inner.peek().equals("(")) {
                    inner.parenthesised();
                } else if (inner.next().equalsIgnoreCase("DESC") && !functional) {
                    descending.add(columns.getLast());
                }
            }
            if (!inner.done()) {
                inner.next();
            }
        }
        return new KeyParts(columns, functional, descending);
    }

    private static List<String> identifierList(MySqlLexer lexer)
    {
        MySqlLexer inner = new MySqlLexer(lexer.parenthesised());
        List<String> result = new ArrayList<>();
        while (!inner.done()) {
            result.add(inner.identifier());
            if (!inner.done()) {
                inner.expect(",");
            }
        }
        return result;
    }

    private static void parseView(ParsedTable table, String statement, List<String> header, List<Integer> headerLines)
    {
        ViewHead head;
        try {
            head = viewHead(statement);
        } catch (IllegalArgumentException e) {
            throw new MySqlDdlException(table.location() + ": " + e.getMessage(), e);
        }
        String select = statement.substring(head.selectStart());
        List<String> names = head.columns() != null ? head.columns() : selectAliases(select);
        table.view = true;
        if (names == null || !MySqlViewPlaceholder.isPlaceholder(select, names)) {
            // information_schema.VIEWS.VIEW_DEFINITION is the select; MySQLDatabase prefixes it with `create view <name> as`, in upper case when the
            // select starts with no lower-case letter, such as with a parenthesis.
            table.viewDefinition = Character.isLowerCase(select.charAt(0)) ? "create view `" + table.name + "` as " + select : "CREATE VIEW `" + table.name + "` AS " + select;
        }

        if (!header.isEmpty()) {
            for (int i = 0; i < header.size(); i++) {
                try {
                    table.columns.add(parseColumn(new MySqlLexer(header.get(i)), true));
                } catch (IllegalArgumentException e) {
                    throw new MySqlDdlException(table.file + ":" + headerLines.get(i) + ": " + e.getMessage(), e);
                }
            }
            List<String> declared = table.columns.stream().map(column -> column.name).toList();
            if (names == null) {
                throw new MySqlDdlException(table.location() + ": cannot read the column aliases of the view's select to check the " + ViewColumnHeader.MARKER.strip() + " header against");
            }
            if (!declared.equals(names)) {
                throw new MySqlDdlException(table.location() + ": the " + ViewColumnHeader.MARKER.strip() + " header declares " + declared + ", but the view's columns are " + names);
            }
            return;
        }

        PlainProjection projection = plainProjection(select, table.schema);
        if (projection != null) {
            table.viewSource = projection.source();
            table.viewSourceColumns = head.columns() == null ? projection.columns() : renamed(table, projection.columns(), head.columns());
            return;
        }
        table.untyped = "it is not a plain projection of one table";
    }

    /** The (source column, name) pairs of a plain projection in a view with a column list. */
    private static List<String[]> renamed(ParsedTable table, List<String[]> columns, List<String> names)
    {
        if (columns.size() != names.size()) {
            throw new MySqlDdlException(table.location() + ": the view names " + names.size() + " columns, but selects " + columns.size());
        }
        List<String[]> result = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            result.add(new String[] {columns.get(i)[0], names.get(i)});
        }
        return result;
    }

    /**
     * What stands in front of a view's select, in {@code CREATE … VIEW `v` (`x`,`y`) AS select …}.
     *
     * @param columns the view's column list, which names its columns instead of the select's aliases, or null when it has none
     * @param selectStart where the select starts in the statement
     */
    record ViewHead(@Nullable List<String> columns, int selectStart)
    {
    }

    /** The {@link ViewHead} of a {@code CREATE VIEW} statement as {@code SHOW CREATE VIEW} prints it. */
    static ViewHead viewHead(String createView)
    {
        MySqlLexer lexer = new MySqlLexer(createView);
        while (!lexer.done() && !lexer.peekIs("VIEW")) {
            lexer.next();
        }
        lexer.expect("VIEW");
        lexer.identifier();
        if (lexer.peek().equals(".")) {
            lexer.next();
            lexer.identifier();
        }
        List<String> columns = lexer.peek().equals("(") ? identifierList(lexer) : null;
        lexer.expect("AS");
        return new ViewHead(columns, lexer.position());
    }

    /**
     * A view's select that names only columns of one table, each fully qualified and with an alias: {@code select `s`.`t`.`c` AS `c`, … from `s`.`t`}.
     * Such a view's column types are its table's, so the reader types it without a {@link ViewColumnHeader}, and the dumper's
     * {@link ViewColumnHeader.Mode#WHEN_NEEDED} mode writes no header above it.
     *
     * @param source the table the view selects from
     * @param columns the (source column, alias) pairs, in select order
     */
    record PlainProjection(SchemaObject source, List<String[]> columns)
    {
    }

    /** The select as a {@link PlainProjection}, or null when it is none. */
    static @Nullable PlainProjection plainProjection(String select)
    {
        return plainProjection(select, null);
    }

    /**
     * The select as a {@link PlainProjection}, or null when it is none.
     *
     * @param schema the schema of a table without one, as mysqldump prints the tables of the view's own schema, or null to take no such table
     */
    static @Nullable PlainProjection plainProjection(String select, @Nullable String schema)
    {
        MySqlLexer lexer = new MySqlLexer(select);
        try {
            lexer.expect("select");
            if (lexer.peekIs("distinct")) {
                lexer.next();
            }
            SchemaObject source = null;
            List<String[]> columns = new ArrayList<>();
            while (true) {
                List<String> path = path(lexer);
                SchemaObject table = table(path.subList(0, path.size() - 1), schema);
                String column = path.getLast();
                lexer.expect("AS");
                columns.add(new String[] {column, lexer.identifier()});
                if (source != null && !source.equals(table)) {
                    return null;
                }
                source = table;
                if (lexer.peek().equals(",")) {
                    lexer.next();
                    continue;
                }
                lexer.expect("from");
                return source.equals(table(path(lexer), schema)) && lexer.done() ? new PlainProjection(source, columns) : null;
            }
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The parts of a name with dots. */
    private static List<String> path(MySqlLexer lexer)
    {
        List<String> result = new ArrayList<>(List.of(lexer.identifier()));
        while (lexer.peek().equals(".")) {
            lexer.next();
            result.add(lexer.identifier());
        }
        return result;
    }

    /** @throws IllegalArgumentException when the path names no table */
    private static SchemaObject table(List<String> path, @Nullable String defaultSchema)
    {
        if (path.size() == 2) {
            return new SchemaObject(path.getFirst(), path.getLast());
        }
        if (path.size() == 1 && defaultSchema != null) {
            return new SchemaObject(defaultSchema, path.getFirst());
        }
        throw new IllegalArgumentException("no table: " + path);
    }

    private static String missingHeader(UntypedView view)
    {
        return view.location() + ": the column types of view " + view.qualifiedName() + " cannot be inferred, " + view.reason() + ". Add one line per column above the CREATE VIEW, "
            + "such as " + ViewColumnHeader.MARKER + "`id` bigint unsigned NOT NULL, as SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS "
            + "WHERE TABLE_SCHEMA = '" + view.schema() + "' AND TABLE_NAME = '" + view.name() + "' ORDER BY ORDINAL_POSITION reports them";
    }

    /**
     * The aliases of a view's select, the {@code AS `alias`} at the end of every item of its select list, or null when an item has none. A view that
     * combines several selects takes the names of the first one, which MySQL can print in parentheses, and a {@code with} clause comes before it. The
     * columns of {@code values} have the names MySQL gives them.
     */
    static @Nullable List<String> selectAliases(String select)
    {
        MySqlLexer lexer = new MySqlLexer(select);
        try {
            skipWithClause(lexer);
        } catch (IllegalArgumentException e) {
            return null;
        }
        while (lexer.peek().equals("(")) {
            lexer.next();
        }
        if (lexer.peekIs("values")) {
            return rowColumns(lexer);
        }
        if (!lexer.peekIs("select")) {
            return null;
        }
        lexer.next();
        List<String> aliases = new ArrayList<>();
        int depth = 0;
        String previous = "";
        String last = "";
        while (true) {
            String token = lexer.next();
            // Nothing but an item's end has an alias outside of parentheses.
            boolean alias = depth == 0 && previous.equalsIgnoreCase("AS") && last.startsWith("`");
            if (alias) {
                aliases.add(MySqlLexer.unquoteIdentifier(last));
                if (!token.equals(",")) {
                    return aliases;
                }
            } else if (token.isEmpty() || (depth == 0 && (token.equals(",") || token.equals(")") || token.equalsIgnoreCase("from")))) {
                return null;
            }
            if (token.equals("(")) {
                depth++;
            } else if (token.equals(")")) {
                depth--;
            }
            previous = last;
            last = token;
        }
    }

    /** The names MySQL gives the columns of {@code values row(1,2),row(3,4)}: column_0, column_1 and so on. Null when the first row does not read. */
    private static @Nullable List<String> rowColumns(MySqlLexer lexer)
    {
        try {
            lexer.expect("values");
            lexer.expect("row");
            MySqlLexer row = new MySqlLexer(lexer.parenthesised());
            List<String> columns = new ArrayList<>(List.of("column_0"));
            while (!row.done()) {
                if (row.peek().equals("(")) {
                    row.parenthesised();
                } else if (row.next().equals(",")) {
                    columns.add("column_" + columns.size());
                }
            }
            return columns;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Reads past {@code with recursive `a` (`x`) as (…), `b` as (…)}, when the select starts with it. */
    private static void skipWithClause(MySqlLexer lexer)
    {
        if (!lexer.peekIs("with")) {
            return;
        }
        lexer.next();
        if (lexer.peekIs("recursive")) {
            lexer.next();
        }
        while (true) {
            lexer.identifier();
            if (lexer.peek().equals("(")) {
                lexer.parenthesised();
            }
            lexer.expect("as");
            lexer.parenthesised();
            if (!lexer.peek().equals(",")) {
                return;
            }
            lexer.next();
        }
    }

    /** information_schema reports an expression with a backslash in front of every {@code '} and {@code \} that SHOW CREATE prints. */
    private static String informationSchemaExpression(String expression)
    {
        return expression.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static ForeignKeyRule rule(String action)
    {
        try {
            return ForeignKeyRule.valueOf(action.replace(' ', '_'));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown foreign key action " + action, e);
        }
    }

    // ----------------------------------------------------------------------------------------------------------------------------
    // The model, as MySQLDatabase and XMLGenerator export it

    private static final class ModelBuilder
    {

        private final List<ParsedTable> tables;
        private final List<ParsedRoutine> routines;
        private final Map<SchemaObject, ParsedTable> byName;
        private final List<String> warnings;
        /** Whether a file is mysqldump output. */
        private final boolean foreign;
        private final List<UntypedView> untypedViews = new ArrayList<>();
        private final InformationSchema info = new InformationSchema();

        ModelBuilder(List<ParsedTable> tables, List<ParsedRoutine> routines, List<String> warnings, boolean foreign)
        {
            this.warnings = warnings;
            this.foreign = foreign;
            this.tables = tables;
            this.routines = routines;
            this.byName = tables.stream().collect(Collectors.toMap(t -> new SchemaObject(t.schema, t.name), Function.identity(), (a, b) -> {
                throw new MySqlDdlException(a.qualifiedName() + " is defined twice: " + a.location() + " and " + b.location());
            }));
        }

        SnapshotReadResult build()
        {
            for (String schema : Stream.concat(tables.stream().map(t -> t.schema), routines.stream().map(ParsedRoutine::schema)).collect(Collectors.toCollection(TreeSet::new))) {
                info.getSchemata().add(new Schema().withCatalogName("").withSchemaName(schema).withComment(""));
            }
            for (ParsedTable table : tables) {
                info.getTables().add(new Table().withTableCatalog("").withTableSchema(table.schema).withTableName(table.name)
                    .withTableType(table.isView() ? TableType.VIEW : TableType.BASE_TABLE).withComment(table.comment));
                if (table.isView()) {
                    addView(table);
                } else {
                    addTable(table);
                }
            }
            MySqlRoutineReader.addTo(info, routines);
            return new SnapshotReadResult(info, warnings);
        }

        private void addView(ParsedTable view)
        {
            if (view.viewDefinition != null) {
                info.getViews().add(new View().withTableCatalog("").withTableSchema(view.schema).withTableName(view.name).withViewDefinition(view.viewDefinition));
            }
            if (view.untyped != null) {
                addUntyped(view, view.untyped);
                return;
            }
            if (view.viewSource == null) {
                for (int i = 0; i < view.columns.size(); i++) {
                    info.getColumns().add(column(view, view.columns.get(i), i + 1));
                }
                return;
            }
            ParsedTable source = byName.get(view.viewSource);
            if (source == null) {
                addUntyped(view, "its source table " + view.viewSource.schema() + "." + view.viewSource.name() + " is not among the files");
                return;
            }
            if (source.isView()) {
                addUntyped(view, "its source " + source.qualifiedName() + " is a view");
                return;
            }
            for (int i = 0; i < view.viewSourceColumns.size(); i++) {
                String[] pair = view.viewSourceColumns.get(i);
                ParsedColumn sourceColumn = source.columns.stream().filter(c -> c.name.equals(pair[0])).findFirst()
                    .orElseThrow(() -> new MySqlDdlException(view.location() + ": the view selects " + pair[0] + ", which " + source.qualifiedName() + " does not define"));
                ParsedColumn column = new ParsedColumn(pair[1], sourceColumn.type, sourceColumn.args, sourceColumn.unsigned);
                column.nullable = sourceColumn.nullable;
                column.characterSet = sourceColumn.characterSet;
                // A view column over an AUTO_INCREMENT column reports DEFAULT 0.
                column.defaultValue = sourceColumn.autoIncrement ? "0" : sourceColumn.defaultValue;
                if (column.type.endsWith("blob") || column.type.endsWith("text")) {
                    // A view column over one of these reports no default.
                    column.defaultValue = null;
                }
                // A view column over a generated column is no generated column: MySQL reports no generation expression for it.
                // A view column reports the comment of the table column it selects.
                column.comment = sourceColumn.comment;
                info.getColumns().add(column(view, column, i + 1));
            }
        }

        private void addUntyped(ParsedTable view, String reason)
        {
            untypedViews.add(new UntypedView(view.schema, view.name, view.location(), reason));
        }

        private void addTable(ParsedTable table)
        {
            for (int i = 0; i < table.columns.size(); i++) {
                info.getColumns().add(column(table, table.columns.get(i), i + 1));
            }

            // Primary and unique keys, named KEY_<table>_<name> and sorted case-insensitively. A unique key with a functional key part
            // is skipped like an index: MySQLDatabase does not see its columns.
            List<ParsedKey> keys = table.keys.stream()
                .filter(k -> k.type() != KeyType.INDEX && !k.functional())
                .sorted(Comparator.comparing(k -> lower(constraintName(table, k))))
                .toList();
            for (ParsedKey key : keys) {
                String name = constraintName(table, key);
                info.getTableConstraints().add(tableConstraint(table, name, key.type() == KeyType.PRIMARY ? TableConstraintType.PRIMARY_KEY : TableConstraintType.UNIQUE));
                addKeyColumnUsages(table, name, key.columns());
            }

            for (ParsedForeignKey foreignKey : table.foreignKeys.stream().sorted(Comparator.comparing(fk -> lower(fk.name()))).toList()) {
                ParsedTable target = byName.get(new SchemaObject(foreignKey.refSchema(), foreignKey.refTable()));
                ParsedKey targetKey = target == null ? null : target.keys.stream()
                    .filter(k -> k.type() != KeyType.INDEX && k.columns().equals(foreignKey.refColumns()))
                    .findFirst().orElse(null);
                if (target == null || targetKey == null) {
                    // MySQLDatabase drops a foreign key whose referenced key it does not read.
                    warnings.add(table.qualifiedName() + ": foreign key " + foreignKey.name() + " references " + foreignKey.refSchema() + "." + foreignKey.refTable()
                        + foreignKey.refColumns() + ", which is no primary or unique key in the files; left out");
                    continue;
                }
                info.getTableConstraints().add(tableConstraint(table, foreignKey.name(), TableConstraintType.FOREIGN_KEY));
                addKeyColumnUsages(table, foreignKey.name(), foreignKey.columns());
                info.getReferentialConstraints().add(new ReferentialConstraint()
                    .withConstraintCatalog("").withConstraintSchema(table.schema).withConstraintName(foreignKey.name())
                    .withUniqueConstraintCatalog("").withUniqueConstraintSchema(target.schema).withUniqueConstraintName(constraintName(target, targetKey))
                    .withDeleteRule(rule(foreignKey.onDelete())).withUpdateRule(rule(foreignKey.onUpdate())));
            }

            for (ParsedCheck check : table.checks) {
                info.getTableConstraints().add(tableConstraint(table, check.name(), TableConstraintType.CHECK));
                info.getCheckConstraints().add(new CheckConstraint()
                    .withConstraintCatalog("").withConstraintSchema(table.schema).withConstraintName(check.name()).withCheckClause(check.clause()));
            }

            // MySQLDatabase.getIndexes0(), which reads no index comment: an index named like one of the table's constraints (the index MySQL creates for a foreign key)
            // is no index for jOOQ, a functional key part makes it skip the whole index, and the indexes are sorted by name in MySQL's
            // collation.
            Set<String> constraintNames = new LinkedHashSet<>();
            table.foreignKeys.forEach(fk -> constraintNames.add(fk.name()));
            table.checks.forEach(check -> constraintNames.add(check.name()));
            List<ParsedKey> indexes = table.keys.stream()
                .filter(k -> k.type() == KeyType.INDEX && !k.functional() && !constraintNames.contains(k.name()))
                .sorted(Comparator.comparing(k -> lower(k.name())))
                .toList();
            for (ParsedKey index : indexes) {
                info.getIndexes().add(new Index().withIndexCatalog("").withIndexSchema(table.schema).withIndexName(index.name())
                    .withTableCatalog("").withTableSchema(table.schema).withTableName(table.name).withIsUnique(false).withComment(""));
                for (int i = 0; i < index.columns().size(); i++) {
                    String column = index.columns().get(i);
                    info.getIndexColumnUsages().add(new IndexColumnUsage().withIndexCatalog("").withIndexSchema(table.schema).withIndexName(index.name())
                        .withTableCatalog("").withTableSchema(table.schema).withTableName(table.name)
                        .withColumnName(column).withOrdinalPosition(i + 1).withIsDescending(index.descending().contains(column)));
                }
            }
        }

        private TableConstraint tableConstraint(ParsedTable table, String name, TableConstraintType type)
        {
            return new TableConstraint().withConstraintCatalog("").withConstraintSchema(table.schema).withConstraintName(name)
                .withConstraintType(type).withTableCatalog("").withTableSchema(table.schema).withTableName(table.name).withEnforced(true).withComment("");
        }

        private void addKeyColumnUsages(ParsedTable table, String constraintName, List<String> columns)
        {
            for (int i = 0; i < columns.size(); i++) {
                info.getKeyColumnUsages().add(new KeyColumnUsage().withColumnName(columns.get(i))
                    .withConstraintCatalog("").withConstraintSchema(table.schema).withConstraintName(constraintName).withOrdinalPosition(i + 1)
                    .withTableCatalog("").withTableSchema(table.schema).withTableName(table.name));
            }
        }

        private static String constraintName(ParsedTable table, ParsedKey key)
        {
            return "KEY_" + table.name + "_" + key.name();
        }

        private static String lower(String name)
        {
            return name.toLowerCase(Locale.ROOT);
        }

        /** A column as MySQL 8 reports it in information_schema.COLUMNS, and as MySQLDatabase and XMLGenerator export it. */
        private static Column column(ParsedTable table, ParsedColumn c, int position)
        {
            Integer n = c.args.isEmpty() ? null : integerOrNull(c.args.getFirst());
            String dataType;
            int length = 0;
            int precision = 0;
            int scale = 0;
            switch (c.type) {
                // MySQLTableDefinition: the type, "unsigned" and the display width MySQL 8 still prints (tinyint(1) only).
                case "tinyint" -> {
                    dataType = integerType(c);
                    precision = 3;
                }
                case "smallint" -> {
                    dataType = integerType(c);
                    precision = 5;
                }
                case "mediumint" -> {
                    dataType = integerType(c);
                    precision = 7;
                }
                case "int" -> {
                    dataType = integerType(c);
                    precision = 10;
                }
                case "bigint" -> {
                    dataType = integerType(c);
                    precision = c.unsigned ? 20 : 19;
                }
                case "decimal" -> {
                    dataType = "decimal";
                    precision = n == null ? 10 : n;
                    scale = decimals(c);
                }
                case "double" -> {
                    dataType = "double";
                    precision = n == null ? MySqlFloats.DOUBLE_PRECISION : n;
                    scale = decimals(c);
                }
                case "float" -> {
                    dataType = "float";
                    precision = n == null ? MySqlFloats.FLOAT_PRECISION : n;
                    scale = decimals(c);
                }
                case "bit" -> {
                    dataType = "bit";
                    precision = n == null ? 1 : n;
                }
                case "datetime", "timestamp", "time" -> {
                    dataType = c.type;
                    precision = n == null ? 0 : n;
                }
                case "varchar", "char", "binary", "varbinary" -> {
                    if (n == null) {
                        throw new MySqlDdlException(table.location() + ": column " + c.name + " " + c.type + " has no length");
                    }
                    dataType = c.type;
                    length = n;
                }
                case "tinytext", "text", "mediumtext", "longtext" -> {
                    dataType = c.type;
                    length = MySqlTextTypes.length(c.type, c.characterSet);
                }
                case "tinyblob" -> {
                    dataType = c.type;
                    length = 255;
                }
                case "blob" -> {
                    dataType = c.type;
                    length = 65535;
                }
                case "mediumblob" -> {
                    dataType = c.type;
                    length = 16777215;
                }
                case "longblob" -> {
                    dataType = c.type;
                    length = -1;
                }
                case "enum" -> {
                    dataType = "enum(" + String.join(",", c.args) + ")";
                    length = c.args.stream().mapToInt(literal -> MySqlLexer.unquoteString(literal).length()).max().orElse(0);
                }
                case "set" -> {
                    // All the literals with commas between them.
                    dataType = "set";
                    length = c.args.stream().mapToInt(literal -> MySqlLexer.unquoteString(literal).length()).sum() + c.args.size() - 1;
                }
                case "vector" -> {
                    // The length in bytes, 4 for each element.
                    dataType = "vector";
                    length = 4 * (n == null ? 2048 : n);
                }
                case "date", "year", "json", "geometry", "point", "linestring", "polygon", "multipoint", "multilinestring", "multipolygon", "geomcollection" -> dataType = c.type;
                default -> throw new MySqlDdlException(table.location() + ": column " + c.name + " has the type " + c.type + ", which the reader does not support");
            }
            Column column = new Column().withTableCatalog("").withTableSchema(table.schema).withTableName(table.name).withColumnName(c.name)
                .withDataType(dataType).withCharacterMaximumLength(length).withNumericPrecision(precision).withNumericScale(scale)
                .withOrdinalPosition(position).withIsNullable(c.nullable).withColumnDefault(c.defaultValue).withComment(c.comment).withHidden(false).withReadonly(false);
            if (c.type.equals("enum")) {
                // The user type MySQLDatabase gives an ENUM column; MySqlSnapshotDatabase declares the enum under it.
                column.withUdtSchema(table.schema).withUdtName(table.name + "_" + c.name);
            }
            MySqlUserTypes.addTo(column);
            // MySQLTableDefinition compares EXTRA with exactly auto_increment, STORED GENERATED and VIRTUAL GENERATED, and MySQL adds INVISIBLE or NOT SECONDARY to it.
            if (c.autoIncrement && !c.otherExtra) {
                column.withIsIdentity(true).withIdentityGeneration(IdentityGeneration.BY_DEFAULT);
            }
            if (c.generated != null && !c.otherExtra) {
                column.withIsGenerated(true).withGenerationExpression(c.generated).withGenerationOption(c.generationOption);
            }
            return column;
        }

        private static String integerType(ParsedColumn c)
        {
            return c.type + (c.unsigned ? "unsigned" : "") + (c.args.isEmpty() ? "" : "(" + c.args.getFirst() + ")");
        }

        /** The second argument of the type, 0 without one. */
        private static int decimals(ParsedColumn c)
        {
            return c.args.size() > 1 ? Objects.requireNonNull(integerOrNull(c.args.get(1)), "the decimals of " + c.name) : 0;
        }

        private static @Nullable Integer integerOrNull(String value)
        {
            try {
                return Integer.valueOf(value);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
