/**
 * The MySQL dialect of jooq-schema-snapshot, for MySQL 8.4 and later.
 *
 * <ul>
 *   <li>{@link org.framefork.jooq.schema.snapshot.mysql.MySqlSchemaDumper} dumps a live schema into the snapshot through schema-dump: normalized {@code SHOW CREATE}
 *       statements, schema-qualified, with a view column header above the views;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.mysql.MySqlDdlReader} reads it into jOOQ's information_schema model, without a database;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase} generates from the snapshot, through its {@code scripts} property, the
 *       same code jOOQ's {@code MySQLDatabase} generates from the live database, ENUM types included;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.mysql.MySqlEnumColumns} and {@link org.framefork.jooq.schema.snapshot.mysql.MySqlLiveComments}
 *       complete a live {@code XMLGenerator} export, so the drift check can compare it with the reader's model;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDialect} and {@link org.framefork.jooq.schema.snapshot.mysql.MySqlTestcontainers}
 *       register the dialect for {@code ServiceLoader}.</li>
 * </ul>
 */
@NullMarked
package org.framefork.jooq.schema.snapshot.mysql;

import org.jspecify.annotations.NullMarked;
