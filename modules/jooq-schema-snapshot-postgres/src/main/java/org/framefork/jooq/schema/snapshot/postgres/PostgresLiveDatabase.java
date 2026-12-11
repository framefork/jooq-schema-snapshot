package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jooq.Name;
import org.jooq.Record5;
import org.jooq.ResultQuery;
import org.jooq.Select;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.meta.DomainDefinition;
import org.jooq.meta.TableDefinition;
import org.jooq.meta.postgres.PostgresDatabase;

/**
 * jOOQ's {@code PostgresDatabase} as the live side of the drift check: the same code for the same schema, whenever it runs.
 *
 * <p>jOOQ reads the checks of a domain in the order of a column that is always null, so PostgreSQL can return them in any order. This class sorts them,
 * as the reader does. The order has no other effect than the one in the generated code.
 *
 * <p>jOOQ finds what a comment is on by its name, and of several comments of one name, such as the ones of overloaded functions, it takes the last one. It
 * does not sort these, so this class sorts them by their text, as {@link PostgresSnapshotDatabase} does. jOOQ's own class can generate another one of them.
 *
 * <p>Of several functions of one name that return rows, jOOQ generates the first one as a table, and warns about the others. This class leaves these out, so
 * that the snapshot does not have to say in which order they come.
 */
public class PostgresLiveDatabase extends PostgresDatabase
{

    @Override
    protected List<TableDefinition> getTables0() throws SQLException
    {
        Set<Name> functions = new HashSet<>();
        List<TableDefinition> tables = super.getTables0();
        tables.removeIf(table -> table.isTableValuedFunction() && !functions.add(table.getQualifiedInputNamePart()));
        return tables;
    }

    @Override
    protected List<DomainDefinition> getDomains0() throws SQLException
    {
        List<DomainDefinition> domains = super.getDomains0();
        domains.forEach(domain -> Collections.sort(domain.getCheckClauses()));
        return domains;
    }

    @Override
    public ResultQuery<Record5<String, String, String, String, String>> comments(List<String> schemas)
    {
        Table<Record5<String, String, String, String, String>> comments = ((Select<Record5<String, String, String, String, String>>) super.comments(schemas)).asTable("sorted_comments");
        return create().selectFrom(comments).orderBy(DSL.field(DSL.name("schema_name")), DSL.field(DSL.name("table_name")), DSL.field("remarks COLLATE \"C\""));
    }
}
