package com.example.drift;

import java.sql.Connection;
import java.sql.SQLException;
import org.framefork.jooq.schema.snapshot.mysql.MySqlTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

public class ModelDriftTestcontainers implements DialectTestcontainers {

    private final DialectTestcontainers mysql = new MySqlTestcontainers();

    public String dialectId() { return "mysql-model-drift"; }
    public String defaultImage() { return mysql.defaultImage(); }
    public String dataDirectory() { return mysql.dataDirectory(); }
    public JdbcDatabaseContainer<?> create(DockerImageName image) { return mysql.create(image); }
    public Connection privilegedConnection(JdbcDatabaseContainer<?> container) throws SQLException { return mysql.privilegedConnection(container); }
}
