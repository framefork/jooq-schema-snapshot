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
import org.jooq.meta.ColumnDefinition;
import org.jooq.meta.DataTypeDefinition;
import org.jooq.meta.DefaultEnumDefinition;
import org.jooq.meta.EnumDefinition;
import org.jooq.meta.SchemaDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.tools.csv.CSVReader;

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
 * No {@code dialect} property is needed.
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
}
