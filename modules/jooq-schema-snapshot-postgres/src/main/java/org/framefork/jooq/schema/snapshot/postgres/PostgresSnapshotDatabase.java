package org.framefork.jooq.schema.snapshot.postgres;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase;
import org.jooq.SQLDialect;
import org.jooq.TableOptions.TableType;
import org.jooq.impl.DSL;
import org.jooq.impl.QOM.GenerationMode;
import org.jooq.impl.QOM.GenerationOption;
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
import org.jooq.meta.DefaultRelations;
import org.jooq.meta.Definition;
import org.jooq.meta.DomainDefinition;
import org.jooq.meta.EnumDefinition;
import org.jooq.meta.RoutineDefinition;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.UDTDefinition;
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

    /** {@code XMLDatabase}'s tables look the type of a column up in the schema of the table, {@code PostgresDatabase}'s in the one of the type. */
    @Override
    protected List<TableDefinition> getTables0()
    {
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
            if (schema != null) {
                result.add(new SnapshotTable(schema, table, sources.get(name), columns.getOrDefault(name, List.of())));
            }
        }
        return result;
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

    /** Copies {@code AbstractDatabase.getComments0()}, which finds the object of a comment by its name. Only the rows come from the model. */
    @Override
    protected Map<Definition, String> getComments0()
    {
        Map<Definition, String> result = new LinkedHashMap<>();
        for (PostgresSnapshotModel.Comment comment : model().comments()) {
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
        String typeSchema, String typeName)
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
            List<ColumnDefinition> result = new ArrayList<>();
            for (Column column : columns) {
                boolean generated = Boolean.TRUE.equals(column.isIsGenerated());
                DataTypeDefinition type = type(PostgresSnapshotDatabase.this.getSchema(column.getUdtSchema()), column.getDataType(), column.getCharacterMaximumLength(),
                    column.getNumericPrecision(), column.getNumericScale(), column.isIsNullable(), column.getColumnDefault(), column.getUdtSchema(), column.getUdtName())
                        .generatedAlwaysAs(column.getGenerationExpression())
                        .generationOption(generated ? GenerationOption.valueOf(column.getGenerationOption()) : null);
                IdentityGeneration identity = column.getIdentityGeneration();
                result.add(new DefaultColumnDefinition(this, column.getColumnName(), column.getOrdinalPosition(), type,
                    identity == null ? null : identity == IdentityGeneration.ALWAYS ? GenerationMode.ALWAYS : GenerationMode.BY_DEFAULT, column.getComment()));
            }
            return result;
        }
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
