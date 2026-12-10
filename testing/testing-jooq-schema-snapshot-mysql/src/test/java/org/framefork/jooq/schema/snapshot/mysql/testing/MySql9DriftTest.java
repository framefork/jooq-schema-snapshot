package org.framefork.jooq.schema.snapshot.mysql.testing;

/** The drift suite on the newest MySQL 9 release. */
class MySql9DriftTest extends MySqlDriftSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }
}
