package org.framefork.jooq.schema.snapshot.mysql.testing;

/** The drift suite on MySQL 8.4 LTS. */
class MySql84DriftTest extends MySqlDriftSuite
{

    @Override
    String image()
    {
        return "mysql:8.4.10";
    }
}
