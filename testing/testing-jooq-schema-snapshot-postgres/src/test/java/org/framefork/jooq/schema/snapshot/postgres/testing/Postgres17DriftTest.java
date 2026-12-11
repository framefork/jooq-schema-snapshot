package org.framefork.jooq.schema.snapshot.postgres.testing;

/** The drift suite on PostgreSQL 17. */
class Postgres17DriftTest extends PostgresDriftSuite
{

    @Override
    String image()
    {
        return "postgres:17.12";
    }
}
