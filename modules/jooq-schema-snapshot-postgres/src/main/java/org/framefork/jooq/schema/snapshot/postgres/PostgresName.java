package org.framefork.jooq.schema.snapshot.postgres;

/** The name of an object in its schema, both as PostgreSQL stores them, without quotes. */
record PostgresName(String schema, String name) implements Comparable<PostgresName>
{

    @Override
    public int compareTo(PostgresName other)
    {
        int bySchema = schema.compareTo(other.schema);
        return bySchema != 0 ? bySchema : name.compareTo(other.name);
    }

    @Override
    public String toString()
    {
        return schema + "." + name;
    }
}
