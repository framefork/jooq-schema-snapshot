package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import org.jooq.meta.DomainDefinition;
import org.jooq.meta.postgres.PostgresDatabase;

/**
 * jOOQ's {@code PostgresDatabase} as the live side of the drift check: the same code for the same schema, whenever it runs.
 *
 * <p>jOOQ reads the checks of a domain in the order of a column that is always null, so PostgreSQL can return them in any order. This class sorts them,
 * as the reader does. The order has no other effect than the one in the generated code.
 */
public class PostgresLiveDatabase extends PostgresDatabase
{

    @Override
    protected List<DomainDefinition> getDomains0() throws SQLException
    {
        List<DomainDefinition> domains = super.getDomains0();
        domains.forEach(domain -> Collections.sort(domain.getCheckClauses()));
        return domains;
    }
}
