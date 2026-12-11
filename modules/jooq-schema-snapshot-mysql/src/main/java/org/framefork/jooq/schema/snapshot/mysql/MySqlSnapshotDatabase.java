package org.framefork.jooq.schema.snapshot.mysql;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase;
import org.jooq.Name;
import org.jooq.SQLDialect;
import org.jooq.meta.AbstractRoutineDefinition;
import org.jooq.meta.ColumnDefinition;
import org.jooq.meta.DataTypeDefinition;
import org.jooq.meta.DefaultDataTypeDefinition;
import org.jooq.meta.DefaultEnumDefinition;
import org.jooq.meta.DefaultParameterDefinition;
import org.jooq.meta.EnumDefinition;
import org.jooq.meta.InOutDefinition;
import org.jooq.meta.RoutineDefinition;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.tools.csv.CSVReader;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Parameter;
import org.jooq.util.xml.jaxb.Routine;
import org.jspecify.annotations.Nullable;

/**
 * The jOOQ {@code Database} that generates from a MySQL snapshot: the same code jOOQ's {@code MySQLDatabase} generates from the live database,
 * ENUM types included, without one. Name it as the generator's database, with the property {@code scripts} set to the snapshot:
 *
 * <pre>
 * &lt;database&gt;
 *   &lt;name&gt;org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase&lt;/name&gt;
 *   &lt;properties&gt;&lt;property&gt;&lt;key&gt;scripts&lt;/key&gt;&lt;value&gt;src/main/jooq/schema.sql&lt;/value&gt;&lt;/property&gt;&lt;/properties&gt;
 * &lt;/database&gt;
 * </pre>
 *
 * <p>{@code scripts} is a file, a directory of {@code .sql} files or a pattern, resolved against jOOQ's basedir (see {@link SnapshotXMLDatabase}).
 * No {@code dialect} property is needed. The property {@code defaultSchema} names the schema of a file that does not, such as mysqldump's output of one
 * database.
 *
 * <p>jOOQ's information_schema format has no element for enum literals, and OSS {@code XMLDatabase} declares no enums. So {@link MySqlDdlReader}
 * writes an ENUM column with its full type ({@code enum('A','B')}) as the data type and {@code <table>_<column>} as its user type, the name
 * {@code MySQLDatabase} gives it, and this class declares an enum of that name with the literals parsed from the data type and the column's comment, as
 * {@code MySQLDatabase} does, so JavaGenerator links the column to it.
 */
public class MySqlSnapshotDatabase extends SnapshotXMLDatabase
{

    private static final Pattern ENUM_TYPE = Pattern.compile("(?is)enum\\((.*)\\)");

    @Override
    protected SnapshotReader reader()
    {
        return MySqlSnapshotDialect.READER;
    }

    @Override
    protected SQLDialect dialect()
    {
        return SQLDialect.MYSQL;
    }

    @Override
    protected List<EnumDefinition> getEnums0()
    {
        List<EnumDefinition> result = new ArrayList<>();
        for (SchemaDefinition schema : getSchemata()) {
            for (TableDefinition table : getTables(schema)) {
                for (ColumnDefinition column : table.getColumns()) {
                    DataTypeDefinition type = column.getDefinedType();
                    Matcher literals = ENUM_TYPE.matcher(type.getType());
                    Name userType = type.getQualifiedUserType();
                    if (!literals.matches() || userType == null) {
                        continue;
                    }
                    DefaultEnumDefinition definition = new DefaultEnumDefinition(schema, userType.last(), column.getComment(), true);
                    // The same parsing as MySQLDatabase.getEnums0(): comma separated, single-quoted, strict quotes.
                    try {
                        for (String literal : new CSVReader(new StringReader(literals.group(1)), ',', '\'', true).readNext()) {
                            definition.addLiteral(literal);
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    result.add(definition);
                }
            }
        }
        return result;
    }

    /**
     * The routines as {@code MySQLDatabase} reads them. {@code XMLDatabase} numbers a function and a procedure that share a name, where
     * {@code MySQLDatabase} adds the type to the names of their classes, and it names a type jOOQ does not know differently.
     */
    @Override
    protected List<RoutineDefinition> getRoutines0()
    {
        InformationSchema info = informationSchema();
        List<RoutineDefinition> result = new ArrayList<>();
        for (Routine routine : info.getRoutines()) {
            SchemaDefinition schema = getInputSchemata().contains(routine.getRoutineSchema()) ? getSchema(routine.getRoutineSchema()) : null;
            if (schema != null) {
                boolean overloaded = !routine.getSpecificName().equals(routine.getRoutineName());
                List<Parameter> parameters = info.getParameters().stream()
                    .filter(parameter -> parameter.getSpecificSchema().equals(routine.getSpecificSchema()) && parameter.getSpecificName().equals(routine.getSpecificName()))
                    .toList();
                result.add(new SnapshotRoutine(schema, routine, parameters, overloaded ? "_" + routine.getRoutineType().name() : null));
            }
        }
        return result;
    }

    /** Copies {@code MySQLRoutineDefinition}, which reads its parameters from a live database. */
    private static final class SnapshotRoutine extends AbstractRoutineDefinition
    {

        private final Routine routine;
        private final List<Parameter> parameters;

        SnapshotRoutine(SchemaDefinition schema, Routine routine, List<Parameter> parameters, @Nullable String overload)
        {
            super(schema, null, routine.getRoutineName(), routine.getComment(), overload);
            this.routine = routine;
            this.parameters = parameters;
        }

        @Override
        protected void init0()
        {
            if (routine.getDataType() != null) {
                DataTypeDefinition type = type(routine.getDataType(), routine.getCharacterMaximumLength(), routine.getNumericPrecision(), routine.getNumericScale());
                addParameter(InOutDefinition.RETURN, new DefaultParameterDefinition(this, "RETURN_VALUE", -1, type));
            }
            for (Parameter parameter : parameters) {
                DataTypeDefinition type = type(parameter.getDataType(), parameter.getCharacterMaximumLength(), parameter.getNumericPrecision(), parameter.getNumericScale());
                addParameter(InOutDefinition.getFromString(parameter.getParameterMode().name()),
                    new DefaultParameterDefinition(this, parameter.getParameterName(), parameter.getOrdinalPosition(), type));
            }
        }

        private DataTypeDefinition type(String name, Integer length, Integer precision, Integer scale)
        {
            return new DefaultDataTypeDefinition(getDatabase(), getSchema(), name, length, precision, scale, null, (String) null);
        }
    }
}
