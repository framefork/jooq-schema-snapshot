package org.framefork.jooq.schema.snapshot.postgres;

import java.util.Optional;

/**
 * The sequence that {@code PostgresDatabase.columnDefaultFromIdentityExpression()} hides because of a column.
 *
 * <p>jOOQ does not look for the sequences that serial columns own. It hides the sequence {@code <table>_<column>_seq}, the name PostgreSQL gives the
 * sequence of a serial column, when the column has it as its default. So it generates the sequence of a table that was renamed later, and one whose
 * name PostgreSQL quotes in the default.
 */
final class SerialSequence
{

    private SerialSequence()
    {
    }

    /** @param defaultValue the column's default as PostgreSQL prints it */
    static Optional<PostgresName> hiddenBy(PostgresName table, String column, String defaultValue)
    {
        String sequence = table.name() + "_" + column + "_seq";
        boolean hidden = defaultValue.equals("nextval('" + sequence + "'::regclass)") || defaultValue.equals("nextval('" + table.schema() + "." + sequence + "'::regclass)");
        return hidden ? Optional.of(new PostgresName(table.schema(), sequence)) : Optional.empty();
    }
}
