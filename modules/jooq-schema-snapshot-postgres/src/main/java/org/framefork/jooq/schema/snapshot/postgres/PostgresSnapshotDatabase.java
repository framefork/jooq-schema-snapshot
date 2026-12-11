package org.framefork.jooq.schema.snapshot.postgres;

import static org.jooq.meta.postgres.information_schema.Tables.ROUTINES;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SQLDialect;
import org.jooq.TableOptions.TableType;
import org.jooq.impl.DSL;
import org.jooq.impl.QOM.GenerationMode;
import org.jooq.impl.QOM.GenerationOption;
import org.jooq.impl.SQLDataType;
import org.jooq.meta.AbstractTableDefinition;
import org.jooq.meta.AbstractUDTDefinition;
import org.jooq.meta.AttributeDefinition;
import org.jooq.meta.ColumnDefinition;
import org.jooq.meta.DataTypeDefinition;
import org.jooq.meta.DefaultAttributeDefinition;
import org.jooq.meta.DefaultColumnDefinition;
import org.jooq.meta.DefaultDataTypeDefinition;
import org.jooq.meta.DefaultDomainDefinition;
import org.jooq.meta.DefaultEnumDefinition;
import org.jooq.meta.DefaultParameterDefinition;
import org.jooq.meta.DefaultRelations;
import org.jooq.meta.Definition;
import org.jooq.meta.DomainDefinition;
import org.jooq.meta.EnumDefinition;
import org.jooq.meta.ParameterDefinition;
import org.jooq.meta.RoutineDefinition;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.UDTDefinition;
import org.jooq.meta.postgres.PostgresRoutineDefinition;
import org.jooq.util.xml.jaxb.Attribute;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.IdentityGeneration;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.View;
import org.jspecify.annotations.Nullable;

/**
 * The jOOQ {@code Database} that generates from a PostgreSQL snapshot: the same code jOOQ's {@code PostgresDatabase} generates from the live database,
 * without one. Name it as the generator's database, with the property {@code scripts} set to the snapshot:
 *
 * <pre>
 * &lt;database&gt;
 *   &lt;name&gt;org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotDatabase&lt;/name&gt;
 *   &lt;properties&gt;&lt;property&gt;&lt;key&gt;scripts&lt;/key&gt;&lt;value&gt;src/main/jooq/schema.sql&lt;/value&gt;&lt;/property&gt;&lt;/properties&gt;
 * &lt;/database&gt;
 * </pre>
 *
 * <p>{@code scripts} is a file, a directory of {@code .sql} files or a pattern, resolved against jOOQ's basedir (see {@link SnapshotXMLDatabase}).
 * No {@code dialect} property is needed.
 */
public class PostgresSnapshotDatabase extends SnapshotXMLDatabase
{

    /** The columns that {@code PostgresRoutineDefinition} reads by their aliases. */
    private static final Field<String> ROUTINE_DATA_TYPE = DSL.field(DSL.name("data_type"), SQLDataType.VARCHAR);
    private static final Field<String> ROUTINE_OVERLOAD = DSL.field(DSL.name("overload"), SQLDataType.VARCHAR);
    private static final Field<Boolean> ROUTINE_IS_AGGREGATE = DSL.field(DSL.name("is_agg"), SQLDataType.BOOLEAN);

    @Override
    protected SnapshotReader reader()
    {
        return PostgresSnapshotDialect.READER;
    }

    @Override
    protected SQLDialect dialect()
    {
        return SQLDialect.POSTGRES;
    }

    private PostgresSnapshotModel model()
    {
        return (PostgresSnapshotModel) informationSchema();
    }

    /**
     * The tables and views that the super class has, with other definitions: {@code XMLDatabase}'s look the type of a column up in the schema of the table,
     * {@code PostgresDatabase}'s in the one of the type.
     */
    @Override
    protected List<TableDefinition> getTables0()
    {
        Set<PostgresName> wanted = super.getTables0().stream().map(table -> new PostgresName(table.getSchema().getInputName(), table.getInputName())).collect(Collectors.toSet());
        Map<PostgresName, List<Column>> columns = new HashMap<>();
        for (Column column : model().getColumns()) {
            columns.computeIfAbsent(new PostgresName(column.getTableSchema(), column.getTableName()), table -> new ArrayList<>()).add(column);
        }
        List<TableDefinition> result = new ArrayList<>();
        Map<PostgresName, String> sources = new HashMap<>();
        for (View view : model().getViews()) {
            sources.put(new PostgresName(view.getTableSchema(), view.getTableName()), view.getViewDefinition());
        }
        for (Table table : model().getTables()) {
            PostgresName name = new PostgresName(table.getTableSchema(), table.getTableName());
            SchemaDefinition schema = getSchema(table.getTableSchema());
            if (schema != null && wanted.contains(name)) {
                result.add(new SnapshotTable(schema, table, sources.get(name), columns.getOrDefault(name, List.of())));
            }
        }
        if (tableValuedFunctionsAsTables()) {
            List<TableDefinition> functions = new ArrayList<>();
            for (PostgresSnapshotModel.TableFunction function : model().tableFunctions()) {
                SchemaDefinition schema = getSchema(function.routine().name().schema());
                if (schema != null) {
                    functions.add(new SnapshotTableFunction(schema, function));
                }
            }
            // jOOQ generates the first one of a name: a function rather than a table.
            result.addAll(0, functions);
            result.sort(Comparator.comparing(table -> new PostgresName(table.getSchema().getName(), table.getName())));
        }
        return result;
    }

    /**
     * Leaves out the routines that jOOQ's configuration leaves out, and takes their numbers from the ones after them, since jOOQ numbers the others only.
     * Other numbers can be missing, the ones of routines that the snapshot does not hold.
     */
    @Override
    protected List<RoutineDefinition> getRoutines0()
    {
        SortedMap<PostgresName, List<PostgresSnapshotModel.Routine>> byName = new TreeMap<>();
        model().databaseRoutines().forEach(routine -> byName.computeIfAbsent(routine.name(), name -> new ArrayList<>()).add(routine));
        List<RoutineDefinition> result = new ArrayList<>();
        byName.forEach((name, routines) -> {
            List<PostgresSnapshotModel.Routine> read = routines.stream().filter(this::isRead).toList();
            List<PostgresSnapshotModel.Routine> others = routines.stream().filter(routine -> !isRead(routine)).toList();
            if (getSchema(name.schema()) == null) {
                return;
            }
            for (PostgresSnapshotModel.Routine routine : read) {
                result.add(new SnapshotRoutine(routine, others.isEmpty() ? routine.overload() : overload(routine, others, read.size() == 1)));
            }
        });
        return result;
    }

    private boolean isRead(PostgresSnapshotModel.Routine routine)
    {
        return (tableValuedFunctionsAsRoutines() || !routine.returnsSet()) && (getIncludeTriggerRoutines() || !routine.trigger());
    }

    /** The number of a routine without the others. */
    private static @Nullable Integer overload(PostgresSnapshotModel.Routine routine, List<PostgresSnapshotModel.Routine> others, boolean alone)
    {
        if (routine.overload() == null) {
            return null;
        }
        int number = routine.overload() - (int) others.stream().filter(other -> other.overload() != null && other.overload() < routine.overload()).count();
        return alone && number == 1 ? null : number;
    }

    /** {@code XMLDatabase} has the attributes of composite types in the same wrong schema as the columns of tables, and all of them nullable. */
    @Override
    protected List<UDTDefinition> getUDTs0()
    {
        List<UDTDefinition> result = new ArrayList<>();
        for (PostgresSnapshotModel.CompositeType type : model().compositeTypes()) {
            SchemaDefinition schema = getSchema(type.name().schema());
            if (schema != null) {
                result.add(new SnapshotUdt(schema, type));
            }
        }
        return result;
    }

    @Override
    protected List<EnumDefinition> getEnums0()
    {
        List<EnumDefinition> result = new ArrayList<>();
        for (PostgresSnapshotModel.EnumType type : model().enumTypes()) {
            SchemaDefinition schema = getSchema(type.name().schema());
            if (schema != null) {
                DefaultEnumDefinition definition = new DefaultEnumDefinition(schema, type.name().name(), type.comment());
                type.labels().forEach(definition::addLiteral);
                result.add(definition);
            }
        }
        return result;
    }

    @Override
    protected List<DomainDefinition> getDomains0()
    {
        List<DomainDefinition> result = new ArrayList<>();
        for (PostgresSnapshotModel.DomainType type : model().domainTypes()) {
            SchemaDefinition schema = getSchema(type.name().schema());
            if (schema != null) {
                // The base type's name with the domain's schema, as PostgresDatabase has it.
                DefaultDomainDefinition definition = new DefaultDomainDefinition(schema, type.name().name(), new DefaultDataTypeDefinition(this, schema, type.baseType(),
                    type.length(), type.precision(), type.scale(), type.nullable(), type.defaultValue(), DSL.name(type.name().schema(), type.baseType())));
                type.checks().forEach(definition::addCheckClause);
                result.add(definition);
            }
        }
        return result;
    }

    /**
     * Copies {@code AbstractDatabase.getComments0()}, which finds the object of a comment by its name. Only the rows come from the model. The last one of a
     * name wins, so they are in the order in which {@link PostgresLiveDatabase} has them, the one of their bytes.
     */
    @Override
    protected Map<Definition, String> getComments0()
    {
        Map<Definition, String> result = new LinkedHashMap<>();
        for (PostgresSnapshotModel.Comment comment : model().comments().stream().sorted(Comparator.comparing(comment -> comment.text().getBytes(StandardCharsets.UTF_8), Arrays::compareUnsigned)).toList()) {
            SchemaDefinition schema = getSchema(comment.schema());
            Definition definition = schema == null ? null : commented(schema, comment.name());
            if (definition != null) {
                result.put(definition, comment.text());
            }
        }
        return result;
    }

    private @Nullable Definition commented(SchemaDefinition schema, String name)
    {
        Definition definition = getTable(schema, name);
        if (definition == null) {
            definition = getDomain(schema, name);
        }
        if (definition == null) {
            definition = getRoutine(schema, name);
        }
        if (definition == null) {
            definition = getSequence(schema, name);
        }
        return definition != null ? definition : getUDT(schema, name);
    }

    /** The definition of a type by what {@code information_schema} reports of it. */
    private DefaultDataTypeDefinition type(@Nullable SchemaDefinition schema, String dataType, int length, int precision, int scale, boolean nullable, @Nullable String defaultValue,
        @Nullable String typeSchema, String typeName)
    {
        return new DefaultDataTypeDefinition(this, schema, dataType, length, precision, scale, nullable, defaultValue, DSL.name(typeSchema, typeName));
    }

    /** Copies {@code PostgresTableDefinition} and {@code PostgresMaterializedViewDefinition}, which read their columns from a live database. */
    private final class SnapshotTable extends AbstractTableDefinition
    {

        private final List<Column> columns;

        SnapshotTable(SchemaDefinition schema, Table table, @Nullable String source, List<Column> columns)
        {
            super(schema, table.getTableName(), table.getComment(), switch (table.getTableType()) {
                case VIEW -> TableType.VIEW;
                case MATERIALIZED_VIEW -> TableType.MATERIALIZED_VIEW;
                default -> TableType.TABLE;
            }, source);
            this.columns = columns;
        }

        @Override
        protected List<ColumnDefinition> getElements0()
        {
            return columns(this, columns);
        }
    }

    private List<ColumnDefinition> columns(TableDefinition table, List<Column> columns)
    {
        List<ColumnDefinition> result = new ArrayList<>();
        for (Column column : columns) {
            boolean generated = Boolean.TRUE.equals(column.isIsGenerated());
            DataTypeDefinition type = type(getSchema(column.getUdtSchema()), column.getDataType(), column.getCharacterMaximumLength(),
                column.getNumericPrecision(), column.getNumericScale(), column.isIsNullable(), column.getColumnDefault(), column.getUdtSchema(), column.getUdtName())
                    .generatedAlwaysAs(column.getGenerationExpression())
                    .generationOption(generated ? GenerationOption.valueOf(column.getGenerationOption()) : null);
            IdentityGeneration identity = column.getIdentityGeneration();
            result.add(new DefaultColumnDefinition(table, column.getColumnName(), column.getOrdinalPosition(), type,
                identity == null ? null : identity == IdentityGeneration.ALWAYS ? GenerationMode.ALWAYS : GenerationMode.BY_DEFAULT, column.getComment()));
        }
        return result;
    }

    /** Copies {@code PostgresTableValuedFunction}, which reads its columns and parameters from a live database. */
    private final class SnapshotTableFunction extends AbstractTableDefinition
    {

        private final PostgresSnapshotModel.TableFunction function;

        SnapshotTableFunction(SchemaDefinition schema, PostgresSnapshotModel.TableFunction function)
        {
            super(schema, function.routine().name().name(), function.comment(), TableType.FUNCTION, null, PostgresSnapshotDatabase.this.getSchema(function.returnType().schema()),
                function.returnType().name());
            this.function = function;
        }

        @Override
        protected List<ColumnDefinition> getElements0()
        {
            return columns(PostgresSnapshotDatabase.this.getTable(getSchema(), getName()), function.columns());
        }

        @Override
        protected List<ParameterDefinition> getParameters0()
        {
            return new SnapshotRoutine(function.routine(), null).getInParameters();
        }
    }

    /**
     * Copies {@code PostgresRoutineDefinition}, which reads its parameters from a live database. It extends that one because jOOQ's {@code JavaGenerator} asks
     * it whether a routine is a procedure, which no function call in SQL can be generated for.
     */
    private final class SnapshotRoutine extends PostgresRoutineDefinition
    {

        private final PostgresSnapshotModel.Routine routine;

        SnapshotRoutine(PostgresSnapshotModel.Routine routine, @Nullable Integer overload)
        {
            super(PostgresSnapshotDatabase.this, routineRecord(routine, overload));
            this.routine = routine;
        }

        @Override
        protected void init0()
        {
            for (PostgresSnapshotModel.Parameter parameter : routine.parameters()) {
                PostgresSnapshotModel.RoutineType type = parameter.type();
                DataTypeDefinition dataType = type(PostgresSnapshotDatabase.this.getSchema(type.schema()), type.dataType(), 0, type.precision(), 0, true, parameter.defaultValue(), type.schema(), type.name());
                addParameter(parameter.mode(), new DefaultParameterDefinition(this, parameter.name(), parameter.position(), dataType, parameter.defaultValue() != null,
                    parameter.name() == null, "", parameter.overload()));
            }
        }
    }

    /** The row of jOOQ's query for the routines that {@code PostgresRoutineDefinition} reads. */
    private static Record routineRecord(PostgresSnapshotModel.Routine routine, @Nullable Integer overload)
    {
        Record record = DSL.using(SQLDialect.POSTGRES).newRecord(ROUTINES.ROUTINE_SCHEMA, ROUTINES.ROUTINE_NAME, ROUTINES.SPECIFIC_NAME, ROUTINES.ROUTINE_TYPE, ROUTINE_DATA_TYPE,
            ROUTINES.CHARACTER_MAXIMUM_LENGTH, ROUTINES.NUMERIC_PRECISION, ROUTINES.NUMERIC_SCALE, ROUTINES.TYPE_UDT_SCHEMA, ROUTINES.TYPE_UDT_NAME, ROUTINE_OVERLOAD, ROUTINE_IS_AGGREGATE);
        record.set(ROUTINES.ROUTINE_SCHEMA, routine.name().schema());
        record.set(ROUTINES.ROUTINE_NAME, routine.name().name());
        record.set(ROUTINES.ROUTINE_TYPE, routine.procedure() ? "PROCEDURE" : "FUNCTION");
        record.set(ROUTINE_IS_AGGREGATE, routine.aggregate());
        if (overload != null) {
            record.set(ROUTINE_OVERLOAD, overload.toString());
        }
        PostgresSnapshotModel.RoutineType type = routine.returnType();
        if (type != null) {
            record.set(ROUTINE_DATA_TYPE, type.dataType());
            record.set(ROUTINES.CHARACTER_MAXIMUM_LENGTH, 0);
            record.set(ROUTINES.NUMERIC_PRECISION, type.precision());
            record.set(ROUTINES.NUMERIC_SCALE, 0);
            record.set(ROUTINES.TYPE_UDT_SCHEMA, type.schema());
            record.set(ROUTINES.TYPE_UDT_NAME, type.name());
        }
        return record;
    }

    /** Copies {@code PostgresUDTDefinition}, which reads its attributes from a live database. */
    private final class SnapshotUdt extends AbstractUDTDefinition
    {

        private final PostgresSnapshotModel.CompositeType type;

        SnapshotUdt(SchemaDefinition schema, PostgresSnapshotModel.CompositeType type)
        {
            super(schema, null, type.name().name(), null);
            this.type = type;
        }

        @Override
        protected List<AttributeDefinition> getElements0()
        {
            List<AttributeDefinition> result = new ArrayList<>();
            for (PostgresSnapshotModel.CompositeAttribute element : type.attributes()) {
                Attribute attribute = element.attribute();
                SchemaDefinition typeSchema = PostgresSnapshotDatabase.this.getSchema(attribute.getAttributeUdtSchema());
                DataTypeDefinition attributeType = type(typeSchema != null ? typeSchema : getSchema(), attribute.getDataType(), attribute.getCharacterMaximumLength(),
                    attribute.getNumericPrecision(), attribute.getNumericScale(), element.nullable(), null, attribute.getAttributeUdtSchema(), attribute.getAttributeUdtName());
                result.add(new DefaultAttributeDefinition(this, attribute.getAttributeName(), attribute.getOrdinalPosition(), attributeType, attribute.getComment()));
            }
            return result;
        }

        @Override
        protected List<RoutineDefinition> getRoutines0()
        {
            return List.of();
        }
    }

    /**
     * Without the foreign keys to tables of schemas that are in the snapshot and not in the generator's configuration. For a schema it does not know,
     * jOOQ would look for the referenced table by its name in every schema it does, and find another table.
     */
    @Override
    protected void loadForeignKeys(DefaultRelations relations)
    {
        informationSchema().getReferentialConstraints().removeIf(foreignKey -> !getInputSchemata().contains(foreignKey.getUniqueConstraintSchema()));
        super.loadForeignKeys(relations);
    }
}
