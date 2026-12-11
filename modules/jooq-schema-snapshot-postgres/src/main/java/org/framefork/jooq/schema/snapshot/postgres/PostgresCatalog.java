package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Queries of the {@code pg_catalog} of a live database. */
final class PostgresCatalog
{

    private final Connection connection;

    PostgresCatalog(Connection connection)
    {
        this.connection = connection;
    }

    interface RowMapper<T>
    {

        T map(ResultSet row) throws SQLException;
    }

    /** The rows of a query without parameters. */
    <T> List<T> all(String sql, RowMapper<T> mapper) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            return rows(statement, mapper);
        }
    }

    /** The rows of a query with one parameter, the schemas. */
    <T> List<T> inSchemas(String sql, List<String> schemas, RowMapper<T> mapper) throws SQLException
    {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("text", schemas.toArray()));
            return rows(statement, mapper);
        }
    }

    /** The rows of a query with one parameter, OIDs, by the OID in their first column. */
    <T> Map<Long, List<T>> byOid(String sql, Collection<Long> oids, RowMapper<T> mapper) throws SQLException
    {
        Map<Long, List<T>> result = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, connection.createArrayOf("oid", oids.toArray()));
            rows(statement, row -> result.computeIfAbsent(row.getLong(1), oid -> new ArrayList<>()).add(mapper.map(row)));
        }
        return result;
    }

    private static <T> List<T> rows(PreparedStatement statement, RowMapper<T> mapper) throws SQLException
    {
        List<T> result = new ArrayList<>();
        try (ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                result.add(mapper.map(rows));
            }
        }
        return result;
    }
}
