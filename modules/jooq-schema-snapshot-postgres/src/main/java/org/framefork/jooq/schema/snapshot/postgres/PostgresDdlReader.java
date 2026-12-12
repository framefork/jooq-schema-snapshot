package org.framefork.jooq.schema.snapshot.postgres;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.postgres.ParsedSchema.RelationKind;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Head;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Header;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Kind;
import org.framefork.jooq.schema.snapshot.postgres.PostgresStatementSplitter.Statement;
import org.jooq.SQLDialect;
import org.jooq.conf.ParseUnknownFunctions;
import org.jooq.impl.DSL;
import org.jooq.impl.ParserException;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jspecify.annotations.Nullable;

/**
 * Reads the snapshot of a PostgreSQL schema into jOOQ's information_schema model, the one jOOQ's {@code XMLDatabase} generates code from. Code generated
 * from it equals the code jOOQ's {@code PostgresDatabase} generates from the live database, without one.
 *
 * <p>It reads only what {@link PostgresSchemaDumper} writes, not PostgreSQL's DDL in general, so a {@code pg_dump} file is no input. Anything else fails
 * with a {@link PostgresDdlException} naming the file and line, so a construct the reader does not know fails the build instead of generating something
 * wrong.
 *
 * <p>The file is plain DDL. What jOOQ makes of it, such as which sequences it hides or which indexes it leaves out, is in
 * {@link PostgresModelBuilder}.
 */
public final class PostgresDdlReader
{

    private static final String SQL_SUFFIX = ".sql";

    private final ParsedSchema schema = new ParsedSchema();

    private PostgresDdlReader()
    {
    }

    /** Reads a file, or every {@code *.sql} file directly in a directory. */
    public static SnapshotReadResult read(Path fileOrDirectory) throws IOException
    {
        return read(List.of(fileOrDirectory));
    }

    /**
     * Reads the given files, and every {@code *.sql} file directly in the given directories, as one schema: a foreign key resolves only into a table
     * among them, and an object defined twice fails.
     */
    public static SnapshotReadResult read(Collection<Path> filesOrDirectories) throws IOException
    {
        List<Path> files = new ArrayList<>();
        for (Path path : filesOrDirectories) {
            if (Files.isDirectory(path)) {
                try (Stream<Path> list = Files.list(path)) {
                    List<Path> inDirectory = list.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().endsWith(SQL_SUFFIX)).toList();
                    if (inDirectory.isEmpty()) {
                        throw new PostgresDdlException("No " + SQL_SUFFIX + " files in " + path);
                    }
                    files.addAll(inDirectory);
                }
            } else {
                files.add(path);
            }
        }
        PostgresDdlReader reader = new PostgresDdlReader();
        for (Path file : files.stream().sorted(Comparator.comparing(file -> file.getFileName().toString())).toList()) {
            reader.parseFile(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
        }
        return new PostgresModelBuilder(reader.schema).build();
    }

    /**
     * Splits a schema file into its statements, without parsing them beyond the object name, for comparing two files object by object. A statement about
     * a schema has no schema and the schema's name as its name.
     *
     * @param fileName names the file in errors
     */
    public static List<SnapshotStatement> statements(String fileName, String content)
    {
        return PostgresStatementSplitter.split(fileName, content).stream().map(Statement::statement).toList();
    }

    private void parseFile(String fileName, String content)
    {
        for (Statement statement : PostgresStatementSplitter.split(fileName, content)) {
            String location = fileName + ":" + statement.line();
            try {
                parse(fileName, location, statement);
            } catch (PostgresTokens.SyntaxException e) {
                throw PostgresStatementSplitter.error(fileName, statement.line(), statement.sql(), e);
            }
            // The constraints first, since the other headers name them.
            statement.headers().stream().filter(header -> header.name().equals(PostgresSchemaDumper.CONSTRAINT_HEADER)).forEach(header -> parseHeader(fileName, header, statement.head()));
            statement.headers().stream().filter(header -> !header.name().equals(PostgresSchemaDumper.CONSTRAINT_HEADER)).forEach(header -> parseHeader(fileName, header, statement.head()));
        }
    }

    private void parse(String fileName, String location, Statement statement)
    {
        Head head = statement.head();
        PostgresTokens tokens = head.rest();
        switch (head.kind()) {
            case CREATE_SCHEMA -> {
                tokens.expectEnd();
                schema.schemas.putIfAbsent(head.object(), "");
            }
            case CREATE_TYPE -> {
                defineType(head.name(), location);
                parseType(location, head.name(), tokens);
            }
            case CREATE_DOMAIN -> {
                defineType(head.name(), location);
                schema.domains.put(head.name(), parseDomain(location, tokens));
            }
            case CREATE_SEQUENCE -> {
                ParsedSchema.Sequence earlier = schema.sequences.putIfAbsent(head.name(), parseSequence(location, tokens));
                failIfDefinedTwice(head.name(), earlier == null ? null : earlier.location, location);
            }
            case CREATE_TABLE -> {
                ParsedSchema.Table table = new ParsedSchema.Table(RelationKind.TABLE, head.name());
                parseTable(fileName, statement.line(), table, tokens);
                defineType(head.name(), location);
                schema.tables.put(head.name(), table);
            }
            case CREATE_VIEW, CREATE_MATERIALIZED_VIEW -> {
                RelationKind kind = head.kind() == Kind.CREATE_VIEW ? RelationKind.VIEW : RelationKind.MATERIALIZED_VIEW;
                ParsedSchema.Table view = parseView(fileName, location, kind, statement);
                defineType(head.name(), location);
                schema.tables.put(head.name(), view);
            }
            case CREATE_FUNCTION, CREATE_PROCEDURE, CREATE_AGGREGATE -> {
                ParsedSchema.Routine earlier = schema.routines.putIfAbsent(head.routine(), PostgresRoutineReader.parse(fileName, location, statement));
                failIfDefinedTwice(head.routine(), earlier == null ? null : earlier.location, location);
            }
            case CREATE_INDEX, CREATE_UNIQUE_INDEX -> {
                ParsedSchema.Table table = table(location, head, RelationKind.TABLE, RelationKind.MATERIALIZED_VIEW);
                ParsedSchema.Index index = parseIndex(head, table, tokens);
                // PostgreSQL keeps an index in the schema of its table.
                PostgresName name = new PostgresName(table.name.schema(), index.name());
                failIfDefinedTwice(name, schema.indexLocations.putIfAbsent(name, location), location);
                table.indexes.add(index);
            }
            // jOOQ reads a partition like any other table, so the statement says nothing the reader needs.
            case ATTACH_PARTITION -> table(location, head, RelationKind.TABLE);
            case SET_VIEW_DEFAULT -> {
                ParsedSchema.Table view = table(location, head, RelationKind.VIEW);
                String name = Objects.requireNonNull(head.part(), "the column of an ALTER VIEW");
                ParsedSchema.Column earlier = view.columns.stream().filter(column -> column.name().equals(name)).findFirst()
                    .orElseThrow(() -> notDefined(location, "column " + name + " of " + view.name));
                if (earlier.defaultValue() != null) {
                    throw new PostgresDdlException(location + ": a statement above this one sets the default of the column " + name + " of " + view.name + " already");
                }
                String defaultValue = tokens.defaultExpression();
                view.columns.replaceAll(column -> column.name().equals(name) ? new ParsedSchema.Column(name, column.type(), false, null, null, defaultValue) : column);
            }
            case COMMENT_ON_SCHEMA -> {
                String earlier = schema.schemas.get(head.object());
                if (earlier == null) {
                    throw notDefined(location, "schema " + head.object());
                }
                schema.schemas.put(head.object(), parseComment(location, earlier.isEmpty() ? null : earlier, tokens));
            }
            case COMMENT_ON_TYPE -> {
                ParsedSchema.EnumType enumType = schema.enums.get(head.name());
                ParsedSchema.CompositeType composite = schema.composites.get(head.name());
                ParsedSchema.RangeType range = schema.ranges.get(head.name());
                if (range != null) {
                    range.comment = parseComment(location, range.comment, tokens);
                } else if (enumType != null) {
                    enumType.comment = parseComment(location, enumType.comment, tokens);
                } else if (composite != null) {
                    composite.comment = parseComment(location, composite.comment, tokens);
                } else {
                    throw notDefined(location, "type " + head.name());
                }
            }
            case COMMENT_ON_DOMAIN -> {
                ParsedSchema.Domain domain = schema.domains.get(head.name());
                if (domain == null) {
                    throw notDefined(location, "domain " + head.name());
                }
                domain.comment = parseComment(location, domain.comment, tokens);
            }
            case COMMENT_ON_SEQUENCE -> {
                ParsedSchema.Sequence sequence = schema.sequences.get(head.name());
                if (sequence == null) {
                    throw notDefined(location, "sequence " + head.name());
                }
                sequence.comment = parseComment(location, sequence.comment, tokens);
            }
            case COMMENT_ON_TABLE, COMMENT_ON_VIEW, COMMENT_ON_MATERIALIZED_VIEW -> {
                ParsedSchema.Table table = table(location, head, head.kind() == Kind.COMMENT_ON_TABLE ? RelationKind.TABLE
                    : head.kind() == Kind.COMMENT_ON_VIEW ? RelationKind.VIEW : RelationKind.MATERIALIZED_VIEW);
                table.comment = parseComment(location, table.comment, tokens);
            }
            case COMMENT_ON_FUNCTION, COMMENT_ON_PROCEDURE, COMMENT_ON_AGGREGATE -> {
                ParsedSchema.RoutineKind kind = head.kind() == Kind.COMMENT_ON_FUNCTION ? ParsedSchema.RoutineKind.FUNCTION
                    : head.kind() == Kind.COMMENT_ON_PROCEDURE ? ParsedSchema.RoutineKind.PROCEDURE : ParsedSchema.RoutineKind.AGGREGATE;
                ParsedSchema.Routine routine = schema.routines.get(head.routine());
                if (routine == null || routine.kind != kind) {
                    throw notDefined(location, kind.name().toLowerCase(Locale.ROOT) + " " + head.routine());
                }
                tokens.parenthesized();
                routine.comment = parseComment(location, routine.comment, tokens);
            }
            case COMMENT_ON_COLUMN -> {
                String column = Objects.requireNonNull(head.part(), "the column of a COMMENT ON COLUMN");
                ParsedSchema.CompositeType composite = schema.composites.get(head.name());
                if (composite != null) {
                    if (!composite.hasAttribute(column)) {
                        throw notDefined(location, "attribute " + column + " of " + head.name());
                    }
                    composite.attributeComments.put(column, parseComment(location, composite.attributeComments.get(column), tokens));
                } else {
                    ParsedSchema.Table table = table(location, head, RelationKind.values());
                    if (!table.hasColumn(column)) {
                        throw notDefined(location, "column " + column + " of " + table.name);
                    }
                    table.columnComments.put(column, parseComment(location, table.columnComments.get(column), tokens));
                }
            }
        }
    }

    /** The relation that a statement is about, of one of these kinds. */
    private ParsedSchema.Table table(String location, Head head, RelationKind... kinds)
    {
        ParsedSchema.Table table = schema.tables.get(head.name());
        if (table == null || !List.of(kinds).contains(table.kind)) {
            throw notDefined(location, kinds[0].sqlName + " " + head.name());
        }
        return table;
    }

    private static PostgresDdlException notDefined(String location, String object)
    {
        return new PostgresDdlException(location + ": no statement above this one creates the " + object);
    }

    private static void failIfDefinedTwice(PostgresName name, @Nullable String earlier, String location)
    {
        if (earlier != null) {
            throw new PostgresDdlException(name + " is defined twice: " + earlier + " and " + location);
        }
    }

    /** Notes the name of a type, domain or table, none of which can have the name of another one. */
    private void defineType(PostgresName name, String location)
    {
        failIfDefinedTwice(name, schema.typeLocations.putIfAbsent(name, location), location);
    }

    private void parseHeader(String fileName, Header header, Head head)
    {
        boolean table = head.kind() == Kind.CREATE_TABLE;
        boolean view = head.kind() == Kind.CREATE_VIEW || head.kind() == Kind.CREATE_MATERIALIZED_VIEW;
        boolean routine = head.kind() == Kind.CREATE_FUNCTION || head.kind() == Kind.CREATE_PROCEDURE || head.kind() == Kind.CREATE_AGGREGATE;
        boolean type = head.kind() == Kind.CREATE_TYPE || head.kind() == Kind.CREATE_DOMAIN;
        boolean belongs = switch (header.name()) {
            case PostgresSchemaDumper.COLUMN_HEADER, PostgresSchemaDumper.NO_COLUMNS_HEADER -> view;
            case PostgresSchemaDumper.CONSTRAINT_HEADER, PostgresSchemaDumper.REFERENCES_HEADER -> table;
            case PostgresTypeDumper.ARRAY_TYPE_HEADER -> table || view || type || routine;
            case PostgresTypeDumper.NOT_GENERATED_HEADER -> table || view || (type && !schema.enums.containsKey(head.name()));
            case PostgresRoutineDumper.OVERLOAD_HEADER -> routine;
            case PostgresRoutineDumper.TABLE_HEADER -> head.kind() == Kind.CREATE_FUNCTION;
            case PostgresRoutineDumper.RETURNS_HEADER -> head.kind() == Kind.CREATE_AGGREGATE;
            default -> throw new PostgresDdlException(fileName + ":" + header.line() + ": the reader does not know the header " + header.name());
        };
        if (!belongs) {
            throw new PostgresDdlException(fileName + ":" + header.line() + ": the header " + header.name() + " does not belong above this statement");
        }
        try {
            PostgresTokens tokens = new PostgresTokens(header.payload());
            switch (header.name()) {
                case PostgresSchemaDumper.CONSTRAINT_HEADER -> parseConstraint(fileName, header.line(), parsedTable(head), tokens);
                case PostgresSchemaDumper.REFERENCES_HEADER -> parseReferences(parsedTable(head), tokens);
                case PostgresTypeDumper.ARRAY_TYPE_HEADER -> parseArrayType(tokens);
                case PostgresSchemaDumper.COLUMN_HEADER, PostgresSchemaDumper.NO_COLUMNS_HEADER -> {
                    // Read with the view.
                }
                case PostgresRoutineDumper.OVERLOAD_HEADER, PostgresRoutineDumper.TABLE_HEADER, PostgresRoutineDumper.RETURNS_HEADER -> {
                    // Read with the routine.
                }
                default -> {
                    tokens.expectEnd();
                    if (!schema.notGenerated.add(head.name())) {
                        throw new PostgresTokens.SyntaxException("the header is there twice", 0);
                    }
                }
            }
        } catch (PostgresTokens.SyntaxException e) {
            throw new PostgresDdlException(fileName + ":" + header.line() + ": " + e.getMessage(), e);
        }
    }

    private ParsedSchema.Table parsedTable(Head head)
    {
        return Objects.requireNonNull(schema.tables.get(head.name()), "the table just parsed");
    }

    private void parseArrayType(PostgresTokens tokens)
    {
        PostgresName type = tokens.qualifiedName();
        String arrayType = tokens.identifier();
        tokens.expectEnd();
        String earlier = schema.arrayTypes.putIfAbsent(type, arrayType);
        if (arrayType.isEmpty() || (earlier != null && !earlier.equals(arrayType))) {
            throw new PostgresTokens.SyntaxException("the arrays of " + type + " have another type in a header above this one", 0);
        }
    }

    private void parseType(String location, PostgresName name, PostgresTokens tokens)
    {
        tokens.expect("AS");
        if (tokens.accept("ENUM")) {
            schema.enums.put(name, new ParsedSchema.EnumType(parseLabels(tokens.parenthesized())));
        } else if (tokens.at("(")) {
            schema.composites.put(name, new ParsedSchema.CompositeType(parseAttributes(tokens.parenthesized())));
        } else if (tokens.accept("RANGE")) {
            parseRange(location, name, tokens.parenthesized());
        } else {
            throw tokens.fail("expected ENUM, RANGE or the attributes in parentheses");
        }
        tokens.expectEnd();
    }

    private void parseRange(String location, PostgresName name, PostgresTokens tokens)
    {
        tokens.expect("SUBTYPE", "=");
        PostgresType subtype = PostgresType.parse(tokens.until(","));
        PostgresName multirange = null;
        if (tokens.accept(",")) {
            tokens.expect("MULTIRANGE_TYPE_NAME", "=");
            multirange = tokens.qualifiedName();
            defineType(multirange, location);
        }
        tokens.expectEnd();
        schema.ranges.put(name, new ParsedSchema.RangeType(subtype, multirange));
    }

    private static List<String> parseLabels(PostgresTokens tokens)
    {
        List<String> labels = new ArrayList<>();
        for (PostgresTokens element : tokens.commaSeparated()) {
            int start = element.offset();
            String label = element.string();
            element.expectEnd();
            if (labels.contains(label)) {
                throw new PostgresTokens.SyntaxException("the enum has the label " + label + " twice", start);
            }
            labels.add(label);
        }
        return labels;
    }

    private static List<ParsedSchema.Attribute> parseAttributes(PostgresTokens tokens)
    {
        List<ParsedSchema.Attribute> attributes = new ArrayList<>();
        for (PostgresTokens element : tokens.commaSeparated()) {
            int start = element.offset();
            String name = element.identifier();
            PostgresType type = PostgresType.parse(element.untilColumnAttribute());
            if (element.accept("COLLATE")) {
                element.qualifiedName();
            }
            element.expectEnd();
            if (attributes.stream().anyMatch(attribute -> attribute.name().equals(name))) {
                throw new PostgresTokens.SyntaxException("the type has the attribute " + name + " twice", start);
            }
            attributes.add(new ParsedSchema.Attribute(name, type));
        }
        return attributes;
    }

    private static ParsedSchema.Domain parseDomain(String location, PostgresTokens tokens)
    {
        tokens.expect("AS");
        PostgresType base = PostgresType.parse(tokens.untilColumnAttribute());
        if (tokens.accept("COLLATE")) {
            tokens.qualifiedName();
        }
        boolean notNull = tokens.accept("NOT", "NULL");
        Set<String> constraints = new HashSet<>();
        List<String> checks = new ArrayList<>();
        while (tokens.accept("CONSTRAINT")) {
            int constraint = tokens.offset();
            String name = tokens.identifier();
            if (!constraints.add(name)) {
                throw new PostgresTokens.SyntaxException("the domain has two constraints with the name " + name, constraint);
            }
            int start = tokens.offset();
            tokens.expect("CHECK");
            tokens.parenthesized();
            tokens.accept("NOT", "VALID");
            checks.add(tokens.textFrom(start));
        }
        String defaultValue = tokens.accept("DEFAULT") ? tokens.defaultExpression() : null;
        tokens.expectEnd();
        return new ParsedSchema.Domain(location, base, notNull, constraints, checks, defaultValue);
    }

    private static void parseReferences(ParsedSchema.Table table, PostgresTokens tokens)
    {
        int start = tokens.offset();
        String foreignKey = tokens.identifier();
        String index = tokens.identifier();
        tokens.expectEnd();
        if (!table.hasForeignKey(foreignKey)) {
            throw new PostgresTokens.SyntaxException("the table has no foreign key " + foreignKey, start);
        }
        if (table.referencedIndexes.putIfAbsent(foreignKey, index) != null) {
            throw new PostgresTokens.SyntaxException("a header above this one names the index of the foreign key " + foreignKey + " already", start);
        }
    }

    /** @param earlier the comment that the object has already, or null */
    private static String parseComment(String location, @Nullable String earlier, PostgresTokens tokens)
    {
        if (earlier != null) {
            throw new PostgresDdlException(location + ": a statement above this one comments the same object");
        }
        tokens.expect("IS");
        String comment = tokens.string();
        tokens.expectEnd();
        return comment;
    }

    private static ParsedSchema.Sequence parseSequence(String location, PostgresTokens tokens)
    {
        tokens.expect("AS");
        String type = tokens.identifier();
        tokens.expect("START");
        BigInteger start = tokens.integer();
        tokens.expect("INCREMENT");
        BigInteger increment = tokens.integer();
        tokens.expect("MINVALUE");
        BigInteger minimum = tokens.integer();
        tokens.expect("MAXVALUE");
        BigInteger maximum = tokens.integer();
        boolean cycle = tokens.accept("CYCLE");
        tokens.expectEnd();
        return new ParsedSchema.Sequence(location, type, start, increment, minimum, maximum, cycle);
    }

    /** @param firstLine the line of the file that the statement starts on */
    private static void parseTable(String fileName, int firstLine, ParsedSchema.Table table, PostgresTokens tokens)
    {
        for (PostgresTokens element : tokens.parenthesized().commaSeparated()) {
            if (element.accept("CONSTRAINT")) {
                parseConstraint(fileName, firstLine, table, element);
            } else {
                int start = element.offset();
                ParsedSchema.Column column = parseColumn(element);
                if (table.hasColumn(column.name())) {
                    throw new PostgresTokens.SyntaxException("the table has the column " + column.name() + " twice", start);
                }
                table.columns.add(column);
            }
        }
        // jOOQ reads nothing of these.
        if (!tokens.done() && !tokens.at("PARTITION", "BY") && !tokens.at("INHERITS") && !tokens.at("SERVER")) {
            throw tokens.fail("expected the end of the table, PARTITION BY, INHERITS or SERVER");
        }
    }

    /** A view, whose columns are in the header lines above it, since no DDL says what their types are. */
    private static ParsedSchema.Table parseView(String fileName, String location, RelationKind kind, Statement statement)
    {
        ParsedSchema.Table view = new ParsedSchema.Table(kind, statement.head().name());
        List<PostgresViewPlaceholder.Column> columns = new ArrayList<>();
        boolean withoutColumns = false;
        for (Header header : statement.headers()) {
            try {
                if (header.name().equals(PostgresSchemaDumper.COLUMN_HEADER)) {
                    columns.add(parseViewColumn(view, new PostgresTokens(header.payload())));
                } else if (header.name().equals(PostgresSchemaDumper.NO_COLUMNS_HEADER)) {
                    new PostgresTokens(header.payload()).expectEnd();
                    withoutColumns = true;
                }
            } catch (PostgresTokens.SyntaxException e) {
                throw new PostgresDdlException(fileName + ":" + header.line() + ": " + e.getMessage(), e);
            }
        }
        if (withoutColumns != columns.isEmpty()) {
            throw new PostgresDdlException(location + ": " + (withoutColumns
                ? "the view " + view.name + " has both a -- " + PostgresSchemaDumper.NO_COLUMNS_HEADER + " and a -- " + PostgresSchemaDumper.COLUMN_HEADER + " header"
                : "the columns of the view " + view.name + " are unknown. Dump it with a -- " + PostgresSchemaDumper.COLUMN_HEADER + " header per column, which the header mode never leaves out"));
        }

        PostgresTokens tokens = statement.head().rest();
        tokens.expect("AS");
        String rest = tokens.rest();
        if (!rest.startsWith("\n") || rest.isBlank()) {
            throw tokens.fail("expected a line break and the view's select after AS");
        }
        String select = rest.substring(1);
        if (!PostgresViewPlaceholder.isPlaceholder(select)) {
            failUnlessPrintedByPostgres(select, statement.sql().length() - select.length());
            view.select = select;
        } else if (!select.equals(PostgresViewPlaceholder.select(columns))) {
            throw new PostgresDdlException(location + ": the select of the view " + view.name + ", which stands for the one left out of the dump, does not have the columns of the header lines above it");
        }
        return view;
    }

    /**
     * Fails on a view's select that PostgreSQL does not print. It starts one with a space, or with the parenthesis around the first select of a set
     * operation. It prints no comment, and no operator has a name with the start of a comment in it.
     *
     * @param offset where the select starts in its statement
     */
    private static void failUnlessPrintedByPostgres(String select, int offset)
    {
        if (!select.startsWith(" ") && !select.startsWith("(")) {
            throw new PostgresTokens.SyntaxException("expected a view's select as PostgreSQL prints it, with a space or a parenthesis at its start", offset);
        }
        int comment = PostgresTokens.commentIn(select);
        if (comment >= 0) {
            throw new PostgresTokens.SyntaxException("expected no comment in a view's select", offset + comment);
        }
    }

    private static PostgresViewPlaceholder.Column parseViewColumn(ParsedSchema.Table view, PostgresTokens tokens)
    {
        int start = tokens.offset();
        String name = tokens.identifier();
        String quotedName = tokens.textFrom(start);
        int typeStart = tokens.offset();
        PostgresType type = PostgresType.parse(tokens.untilColumnAttribute());
        tokens.expectEnd();
        if (view.hasColumn(name)) {
            throw new PostgresTokens.SyntaxException("the view has the column " + name + " twice", start);
        }
        view.columns.add(new ParsedSchema.Column(name, type, false, null, null, null));
        return new PostgresViewPlaceholder.Column(quotedName, tokens.textFrom(typeStart));
    }

    private static ParsedSchema.Column parseColumn(PostgresTokens tokens)
    {
        String name = tokens.identifier();
        PostgresType type = PostgresType.parse(tokens.untilColumnAttribute());
        boolean notNull = false;
        ParsedSchema.Identity identity = null;
        ParsedSchema.Generated generated = null;
        String defaultValue = null;
        while (!tokens.done()) {
            if (tokens.accept("COLLATE")) {
                tokens.qualifiedName();
            } else if (tokens.accept("GENERATED", "ALWAYS", "AS", "IDENTITY")) {
                identity = ParsedSchema.Identity.ALWAYS;
            } else if (tokens.accept("GENERATED", "BY", "DEFAULT", "AS", "IDENTITY")) {
                identity = ParsedSchema.Identity.BY_DEFAULT;
            } else if (tokens.accept("GENERATED", "ALWAYS", "AS")) {
                int start = tokens.offset();
                tokens.parenthesized();
                String parenthesized = tokens.textFrom(start);
                String expression = parenthesized.substring(1, parenthesized.length() - 1);
                if (!tokens.at("STORED") && !tokens.at("VIRTUAL")) {
                    throw tokens.fail("expected STORED or VIRTUAL");
                }
                generated = new ParsedSchema.Generated(expression, tokens.token());
            } else if (tokens.accept("NOT", "NULL")) {
                notNull = true;
            } else {
                // Always last, so the expression does not have to be parsed to find its end.
                tokens.expect("DEFAULT");
                defaultValue = tokens.defaultExpression();
            }
        }
        return new ParsedSchema.Column(name, type, notNull, identity, generated, defaultValue);
    }

    /**
     * A constraint after the word {@code CONSTRAINT}.
     *
     * @param firstLine the line of the file that the tokens' text starts on
     */
    private static void parseConstraint(String fileName, int firstLine, ParsedSchema.Table table, PostgresTokens tokens)
    {
        int start = tokens.offset();
        String location = fileName + ":" + (firstLine + tokens.line() - 1);
        String name = tokens.identifier();
        if (table.hasConstraint(name)) {
            throw new PostgresTokens.SyntaxException("the table has two constraints with the name " + name, start);
        }
        if (tokens.accept("PRIMARY", "KEY")) {
            table.keys.add(parseKey(name, true, table, tokens));
        } else if (tokens.accept("UNIQUE")) {
            tokens.accept("NULLS", "NOT", "DISTINCT");
            table.keys.add(parseKey(name, false, table, tokens));
        } else if (tokens.accept("FOREIGN", "KEY")) {
            table.foreignKeys.add(parseForeignKey(location, name, table, tokens));
        } else if (tokens.at("CHECK")) {
            table.checks.add(parseCheck(name, tokens));
        } else if (tokens.accept("EXCLUDE")) {
            table.exclusions.add(name);
        } else {
            throw tokens.fail("expected PRIMARY KEY, UNIQUE, FOREIGN KEY, CHECK or EXCLUDE");
        }
    }

    private static ParsedSchema.Key parseKey(String name, boolean primary, ParsedSchema.Table table, PostgresTokens tokens)
    {
        int start = tokens.offset();
        if (primary && table.keys.stream().anyMatch(ParsedSchema.Key::primary)) {
            throw new PostgresTokens.SyntaxException("the table has two primary keys", start);
        }
        List<String> columns = ownColumns(table, tokens);
        failOnRepeat(columns, start);
        if (tokens.accept("INCLUDE")) {
            ownColumns(table, tokens);
        }
        expectConstraintEnd(tokens);
        return new ParsedSchema.Key(name, primary, columns);
    }

    private static ParsedSchema.Check parseCheck(String name, PostgresTokens tokens)
    {
        int start = tokens.offset();
        tokens.expect("CHECK");
        tokens.parenthesized();
        tokens.accept("NO", "INHERIT");
        expectConstraintEnd(tokens);
        return new ParsedSchema.Check(name, tokens.textFrom(start));
    }

    private static ParsedSchema.ForeignKey parseForeignKey(String location, String name, ParsedSchema.Table table, PostgresTokens tokens)
    {
        List<String> columns = ownColumns(table, tokens);
        tokens.expect("REFERENCES");
        PostgresName referencedTable = tokens.qualifiedName();
        int start = tokens.offset();
        List<String> referencedColumns = keyColumns(tokens);
        failOnRepeat(referencedColumns, start);
        if (columns.size() != referencedColumns.size()) {
            throw new PostgresTokens.SyntaxException("the foreign key " + name + " has " + columns.size() + " columns and references " + referencedColumns.size(), start);
        }
        tokens.accept("MATCH", "FULL");
        ForeignKeyRule onUpdate = tokens.accept("ON", "UPDATE") ? foreignKeyRule(tokens) : ForeignKeyRule.NO_ACTION;
        ForeignKeyRule onDelete = tokens.accept("ON", "DELETE") ? foreignKeyRule(tokens) : ForeignKeyRule.NO_ACTION;
        if (tokens.at("(")) {
            // ON DELETE SET NULL (column)
            ownColumns(table, tokens);
        }
        expectConstraintEnd(tokens);
        return new ParsedSchema.ForeignKey(location, name, columns, referencedTable, referencedColumns, onDelete, onUpdate);
    }

    /** What PostgreSQL prints at the end of a constraint. jOOQ reads it only as a part of a check's text. */
    private static void expectConstraintEnd(PostgresTokens tokens)
    {
        tokens.accept("DEFERRABLE");
        tokens.accept("INITIALLY", "DEFERRED");
        tokens.accept("NOT", "ENFORCED");
        tokens.accept("NOT", "VALID");
        tokens.expectEnd();
    }

    private static ForeignKeyRule foreignKeyRule(PostgresTokens tokens)
    {
        for (ForeignKeyRule rule : ForeignKeyRule.values()) {
            if (tokens.accept(rule.name().split("_"))) {
                return rule;
            }
        }
        throw tokens.fail("expected what the foreign key does, such as CASCADE");
    }

    /** The columns of a key or foreign key, of which each is a column of the table. */
    private static List<String> ownColumns(ParsedSchema.Table table, PostgresTokens tokens)
    {
        int start = tokens.offset();
        List<String> columns = keyColumns(tokens);
        for (String column : columns) {
            if (!table.hasColumn(column)) {
                throw new PostgresTokens.SyntaxException("the table has no column " + column, start);
            }
        }
        return columns;
    }

    /** The columns of a key or foreign key, whose last one can be a period: {@code (id, valid WITHOUT OVERLAPS)} and {@code (id, PERIOD valid)}. */
    private static List<String> keyColumns(PostgresTokens tokens)
    {
        List<String> columns = new ArrayList<>();
        for (PostgresTokens column : tokens.parenthesized().commaSeparated()) {
            String name = column.identifier();
            // The word PERIOD is not reserved, so a column can have that name too.
            if (name.equals("period") && column.atIdentifier() && !column.at("WITHOUT", "OVERLAPS")) {
                name = column.identifier();
            }
            column.accept("WITHOUT", "OVERLAPS");
            column.expectEnd();
            columns.add(name);
        }
        return columns;
    }

    /** Fails on a column twice in a key. The referencing columns of a foreign key and the ones a key includes can repeat. */
    private static void failOnRepeat(List<String> columns, int start)
    {
        Set<String> seen = new HashSet<>();
        for (String column : columns) {
            if (!seen.add(column)) {
                throw new PostgresTokens.SyntaxException("the column " + column + " is there twice", start);
            }
        }
    }

    private static ParsedSchema.Index parseIndex(Head head, ParsedSchema.Table table, PostgresTokens tokens)
    {
        String name = Objects.requireNonNull(head.part(), "the name of a CREATE INDEX");
        tokens.expect("USING");
        tokens.identifier();
        List<ParsedSchema.IndexPart> parts = tokens.parenthesized().commaSeparated().stream().map(part -> parseIndexPart(table, part)).toList();
        boolean included = tokens.accept("INCLUDE");
        if (included) {
            ownColumns(table, tokens);
        }
        tokens.accept("NULLS", "NOT", "DISTINCT");
        if (tokens.accept("WITH")) {
            tokens.parenthesized();
        }
        if (!tokens.at("WHERE")) {
            tokens.expectEnd();
        }
        return new ParsedSchema.Index(name, head.kind() == Kind.CREATE_UNIQUE_INDEX, parts, included);
    }

    /** {@code column}, {@code function(…)} or {@code (expression)}, then its collation, operator class and order. */
    private static ParsedSchema.IndexPart parseIndexPart(ParsedSchema.Table table, PostgresTokens tokens)
    {
        String column;
        if (tokens.at("(")) {
            column = columnOfExpression(tokens.parenthesized().text());
        } else {
            int start = tokens.offset();
            column = tokens.identifier();
            boolean function = tokens.at("(");
            while (tokens.accept(".")) {
                tokens.identifier();
                function = true;
            }
            if (function) {
                tokens.parenthesized();
                column = columnOfExpression(tokens.textFrom(start));
            } else if (!table.hasColumn(column)) {
                throw new PostgresTokens.SyntaxException("the table has no column " + column, start);
            }
        }
        boolean descending = false;
        while (!tokens.done()) {
            descending |= tokens.accept("DESC");
            if (!tokens.done()) {
                tokens.token();
            }
        }
        return new ParsedSchema.IndexPart(column, descending);
    }

    /**
     * The column that jOOQ takes an indexed expression for, or null. {@code PostgresDatabase.tryParseColumnName} parses the expression to unquote a
     * column's name, and so takes the name jOOQ's parser gives any expression, such as {@code a} for {@code a::text}, for a column's.
     */
    private static @Nullable String columnOfExpression(String expression)
    {
        try {
            return DSL.using(SQLDialect.POSTGRES)
                .configuration()
                .deriveSettings(settings -> settings.withParseUnknownFunctions(ParseUnknownFunctions.IGNORE))
                .dsl()
                .parser()
                .parseField(expression)
                .getName();
        } catch (ParserException e) {
            return null;
        }
    }
}
