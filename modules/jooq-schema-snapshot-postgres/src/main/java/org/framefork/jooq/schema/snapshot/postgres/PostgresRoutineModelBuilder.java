package org.framefork.jooq.schema.snapshot.postgres;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.framefork.jooq.schema.snapshot.postgres.ParsedSchema.RoutineKind;
import org.framefork.jooq.schema.snapshot.postgres.PostgresParameter.Mode;
import org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotModel.RoutineType;
import org.framefork.schema.dump.format.Annotations;
import org.jooq.meta.InOutDefinition;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.IdentityGeneration;

/**
 * Adds the routines to the model that {@link PostgresModelBuilder} builds, the way jOOQ's {@code PostgresRoutineDefinition} and
 * {@code PostgresTableValuedFunction} read them: a function that returns rows is a routine and a table.
 */
final class PostgresRoutineModelBuilder
{

    /**
     * jOOQ looks for a function that returns rows by {@code <name>_<OID>}, in place of which PostgreSQL has a shorter name when that is over 63 bytes. Then it
     * generates no table of it. An OID of a young server has five digits.
     */
    private static final int LONGEST_TABLE_NAME = 57;

    private final ParsedSchema parsed;
    private final PostgresSnapshotModel model;

    PostgresRoutineModelBuilder(ParsedSchema parsed, PostgresSnapshotModel model)
    {
        this.parsed = parsed;
        this.model = model;
    }

    void addRoutines()
    {
        SortedMap<PostgresName, List<ParsedSchema.Routine>> routines = new TreeMap<>();
        for (ParsedSchema.Routine routine : parsed.routines.values()) {
            routines.computeIfAbsent(routine.name, name -> new ArrayList<>()).add(routine);
        }
        SortedMap<PostgresName, List<ParsedSchema.Routine>> constructors = new TreeMap<>();
        parsed.ranges.forEach((name, range) -> addConstructors(constructors, name, range));
        constructors.forEach((name, ofName) -> numberConstructors(ofName, routines.computeIfAbsent(name, other -> new ArrayList<>())));

        for (List<ParsedSchema.Routine> ofName : routines.values()) {
            failUnlessNumbered(ofName);
            List<ParsedSchema.Routine> returningRows = ofName.stream().filter(routine -> routine.returnsSet).toList();

            ofName.sort(Comparator.comparingInt(routine -> Objects.requireNonNullElse(routine.overload, 1)));
            for (ParsedSchema.Routine routine : ofName) {
                model.databaseRoutines().add(routine(routine));
                if (routine.comment != null) {
                    model.comments().add(new PostgresSnapshotModel.Comment(routine.name.schema(), routine.name.name(), routine.comment));
                }
            }
            if (!returningRows.isEmpty() && returningRows.getFirst().name.name().getBytes(StandardCharsets.UTF_8).length <= LONGEST_TABLE_NAME) {
                ParsedSchema.Routine routine = table(returningRows);
                PostgresType returnType = returnType(routine);
                String typeName = returnType.isVector() ? returnType.sqlName() : returnType.isArray() ? arrayTypeName(returnType) : returnType.name();
                model.tableFunctions().add(new PostgresSnapshotModel.TableFunction(routine(routine), routine.comment,
                    new RoutineType(returnType.routineDataType(), returnType.routinePrecision(), returnType.schema(), typeName), resultColumns(routine)));
            }
        }
    }

    private String arrayTypeName(PostgresType type)
    {
        return Objects.requireNonNullElse(parsed.arrayTypes.get(new PostgresName(type.schema(), type.name())), "_" + type.name());
    }

    /** The one of these functions of one name that jOOQ generates as a table. */
    private static ParsedSchema.Routine table(List<ParsedSchema.Routine> returningRows)
    {
        ParsedSchema.Routine first = returningRows.getFirst();
        if (returningRows.size() == 1) {
            return first;
        }
        List<ParsedSchema.Routine> marked = returningRows.stream().filter(routine -> routine.table).toList();
        if (marked.size() != 1) {
            throw new PostgresDdlException((marked.isEmpty() ? first : marked.getLast()).location + ": of the functions with the name " + first.name
                + " that return rows, exactly one needs a -- " + Annotations.TABLE + " header, not " + marked.size());
        }
        return marked.getFirst();
    }

    /** Fails unless every one of several routines of one name has a header line with another number, without which jOOQ's names of their classes are unknown. */
    private static void failUnlessNumbered(List<ParsedSchema.Routine> routines)
    {
        if (routines.size() < 2) {
            return;
        }
        Set<Integer> numbers = new HashSet<>();
        for (ParsedSchema.Routine routine : routines) {
            Integer ofRoutine = routine.overload;
            if (ofRoutine == null) {
                throw new PostgresDdlException(routine.location + ": there are other routines with the name " + routine.name + ", so it needs a -- " + Annotations.OVERLOAD + " header");
            }
            if (!numbers.add(ofRoutine)) {
                throw new PostgresDdlException(routine.location + ": another routine with the name " + routine.name + " has the header -- " + Annotations.OVERLOAD + " " + ofRoutine + " too");
            }
        }
    }

    /** The functions that PostgreSQL creates with a range type, in their order. */
    private void addConstructors(SortedMap<PostgresName, List<ParsedSchema.Routine>> constructors, PostgresName name, ParsedSchema.RangeType range)
    {
        PostgresType type = type(name, 0);
        if (!parsed.notGenerated.contains(name)) {
            addConstructor(constructors, type, name, range.subtype, range.subtype);
            addConstructor(constructors, type, name, range.subtype, range.subtype, PostgresType.parse(new PostgresTokens("text")));
        }
        if (range.multirange != null) {
            PostgresType multirange = type(range.multirange, 0);
            // In the schema of the range type, also when the multirange type is in another one.
            PostgresName constructor = new PostgresName(name.schema(), range.multirange.name());
            addConstructor(constructors, multirange, constructor);
            addConstructor(constructors, multirange, constructor, type);
            addConstructor(constructors, multirange, constructor, type(name, 1));
        }
    }

    private static PostgresType type(PostgresName name, int dimensions)
    {
        return new PostgresType(name.schema(), name.name(), name.name(), List.of(), null, dimensions);
    }

    private void addConstructor(SortedMap<PostgresName, List<ParsedSchema.Routine>> constructors, PostgresType returnType, PostgresName name, PostgresType... parameters)
    {
        List<PostgresParameter> list = new ArrayList<>();
        for (PostgresType parameter : parameters) {
            list.add(new PostgresParameter(Mode.IN, null, parameter, "", null));
        }
        String location = Objects.requireNonNullElse(parsed.typeLocations.get(name), "");
        constructors.computeIfAbsent(name, n -> new ArrayList<>()).add(new ParsedSchema.Routine(location, RoutineKind.FUNCTION, name, list, returnType, false));
    }

    /** Adds the constructors to the routines of their name, with the numbers that these do not have. */
    private static void numberConstructors(List<ParsedSchema.Routine> constructors, List<ParsedSchema.Routine> routines)
    {
        Set<Integer> taken = new HashSet<>();
        for (ParsedSchema.Routine routine : routines) {
            if (routine.overload != null) {
                taken.add(routine.overload);
            }
        }
        int number = 1;
        for (ParsedSchema.Routine constructor : constructors) {
            while (!taken.add(number)) {
                number++;
            }
            constructor.overload = number;
        }
        routines.addAll(constructors);
    }

    private static PostgresType returnType(ParsedSchema.Routine routine)
    {
        return Objects.requireNonNull(routine.returnType, "the type of a function");
    }

    private PostgresSnapshotModel.Routine routine(ParsedSchema.Routine routine)
    {
        List<PostgresSnapshotModel.Parameter> parameters = new ArrayList<>();
        for (PostgresParameter parameter : routine.parameters) {
            int position = parameters.size() + 1;
            boolean sharesName = parameter.name() != null && routine.parameters.stream().filter(other -> parameter.name().equals(other.name())).count() > 1;
            parameters.add(new PostgresSnapshotModel.Parameter(switch (parameter.mode()) {
                case IN -> InOutDefinition.IN;
                case OUT, TABLE -> InOutDefinition.OUT;
                case INOUT -> InOutDefinition.INOUT;
            }, parameter.name(), position, routineType(parameter.type()), parameter.defaultValue(), sharesName ? Integer.toString(position) : null));
        }
        // jOOQ reads the result in the OUT parameters, when there are any.
        boolean outParameters = routine.parameters.stream().anyMatch(parameter -> parameter.mode() == Mode.OUT || parameter.mode() == Mode.INOUT);
        PostgresType returnType = routine.returnType;
        return new PostgresSnapshotModel.Routine(routine.name, routine.overload, routine.kind == RoutineKind.PROCEDURE, routine.kind == RoutineKind.AGGREGATE, routine.returnsSet,
            returnType != null && returnType.isBuiltIn() && returnType.name().equals("trigger"), outParameters || returnType == null ? null : routineType(returnType), parameters);
    }

    private RoutineType routineType(PostgresType type)
    {
        PostgresType named = parsed.withNameOfArray(type);
        return new RoutineType(named.routineDataType(), named.routinePrecision(), named.schema(), named.name());
    }

    /** A column with the place that jOOQ sorts it by. */
    private record PlacedColumn(int place, Column column)
    {
    }

    /**
     * The columns of the rows that a function returns: its OUT and INOUT parameters, and unless there is an OUT parameter, the columns of the type it returns.
     * A function with INOUT parameters has both.
     */
    private List<Column> resultColumns(ParsedSchema.Routine function)
    {
        List<PlacedColumn> columns = new ArrayList<>();
        for (PostgresParameter parameter : function.parameters) {
            if (parameter.isOutput()) {
                PostgresType type = parsed.withNameOfArray(parameter.type());
                columns.add(new PlacedColumn(columns.size() + 1, new Column().withColumnName(parameter.name()).withDataType(type.resultDataType(1)).withCharacterMaximumLength(0)
                    .withNumericPrecision(type.routinePrecision()).withNumericScale(0).withIsNullable(true).withColumnDefault(parameter.defaultValue())
                    .withUdtSchema(type.schema()).withUdtName(type.name())));
            }
        }
        if (function.parameters.stream().noneMatch(parameter -> parameter.mode() == Mode.OUT || parameter.mode() == Mode.TABLE)) {
            int place = 1;
            for (Column column : columnsOfReturnType(function)) {
                columns.add(new PlacedColumn(place++, column));
            }
        }
        List<Column> result = new ArrayList<>(columns.stream().sorted(Comparator.comparingInt(PlacedColumn::place)).map(PlacedColumn::column).toList());
        for (int i = 0; i < result.size(); i++) {
            Column column = result.get(i).withTableSchema(function.name.schema()).withTableName(function.name.name()).withOrdinalPosition(i + 1);
            if (column.getColumnDefault() != null && column.getColumnDefault().startsWith("nextval")) {
                column.withIsIdentity(true).withIdentityGeneration(IdentityGeneration.BY_DEFAULT);
            }
        }
        return result;
    }

    private List<Column> columnsOfReturnType(ParsedSchema.Routine function)
    {
        PostgresType returnType = returnType(function);
        PostgresName name = new PostgresName(returnType.schema(), returnType.name());
        ParsedSchema.Table table = returnType.isArray() ? null : parsed.tables.get(name);
        if (table != null && table.kind != ParsedSchema.RelationKind.MATERIALIZED_VIEW) {
            return table.columns.stream().map(column -> column(function, table, column)).toList();
        }
        ParsedSchema.CompositeType composite = returnType.isArray() ? null : parsed.composites.get(name);
        if (composite != null) {
            return composite.attributes.stream().map(attribute -> column(function, name, attribute)).toList();
        }
        PostgresType type = parsed.withNameOfArray(returnType);
        return List.of(new Column().withColumnName(function.name.name()).withDataType(type.resultDataType(1)).withCharacterMaximumLength(0).withNumericPrecision(0).withNumericScale(0)
            .withIsNullable(true).withUdtName(type.name()));
    }

    /** A column of a table or view, of which {@code information_schema.columns} reports the base type of a domain. */
    private Column column(ParsedSchema.Routine function, ParsedSchema.Table table, ParsedSchema.Column column)
    {
        PostgresType own = parsed.withNameOfArray(column.type());
        ParsedSchema.Domain domain = parsed.domain(own);
        PostgresType type = domain == null ? own : parsed.withNameOfArray(domain.base);
        return withLengths(new Column(), type).withColumnName(column.name()).withDataType(type.resultDataType(dimensions(function, table.name, column.name())))
            .withIsNullable(!column.notNull() && (domain == null || !domain.notNull)).withColumnDefault(column.defaultValue())
            .withUdtSchema(type.schema()).withUdtName(type.name());
    }

    /** An attribute of a composite type, of which {@code information_schema.attributes} reports a domain, with the length of its base type. */
    private Column column(ParsedSchema.Routine function, PostgresName composite, ParsedSchema.Attribute attribute)
    {
        PostgresType type = parsed.withNameOfArray(attribute.type());
        ParsedSchema.Domain domain = parsed.domain(type);
        return withLengths(new Column(), domain == null ? type : domain.base).withColumnName(attribute.name()).withDataType(type.resultDataType(dimensions(function, composite, attribute.name())))
            .withIsNullable(domain == null || !domain.notNull).withUdtSchema(type.schema()).withUdtName(type.name());
    }

    private static Column withLengths(Column column, PostgresType type)
    {
        return column.withCharacterMaximumLength(type.isArray() ? 0 : type.length()).withNumericPrecision(type.isArray() ? 0 : type.precision()).withNumericScale(type.isArray() ? 0 : type.scale());
    }

    /** The dimensions of an array. jOOQ looks the column up by the name of its type, and in the schema of the function in place of the type's. */
    private int dimensions(ParsedSchema.Routine function, PostgresName rowType, String column)
    {
        PostgresName name = new PostgresName(function.name.schema(), rowType.name());
        ParsedSchema.Table table = parsed.tables.get(name);
        ParsedSchema.CompositeType composite = parsed.composites.get(name);
        int dimensions = 0;
        if (table != null) {
            dimensions = table.columns.stream().filter(c -> c.name().equals(column)).findFirst().map(c -> c.type().dimensions()).orElse(0);
        } else if (composite != null) {
            dimensions = composite.attributes.stream().filter(a -> a.name().equals(column)).findFirst().map(a -> a.type().dimensions()).orElse(0);
        }
        return Math.max(1, dimensions);
    }
}
