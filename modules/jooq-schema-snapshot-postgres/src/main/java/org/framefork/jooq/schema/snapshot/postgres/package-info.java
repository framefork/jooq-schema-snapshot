/**
 * The PostgreSQL dialect of jooq-schema-snapshot, for PostgreSQL 17 and 18.
 *
 * <ul>
 *   <li>{@link org.framefork.jooq.schema.snapshot.postgres.PostgresSchemaDumper} dumps a live schema into the snapshot through schema-dump, from {@code pg_catalog};</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.postgres.PostgresDdlReader} reads it into jOOQ's information_schema model, without a database;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotDatabase} generates from the snapshot, through its {@code scripts} property,
 *       the same code jOOQ's {@code PostgresDatabase} generates from the live database;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.postgres.PostgresLiveDatabase} is jOOQ's {@code PostgresDatabase} as the drift check uses it;</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotDialect} and
 *       {@link org.framefork.jooq.schema.snapshot.postgres.PostgresTestcontainers} register the dialect for {@code ServiceLoader}.</li>
 * </ul>
 */
@NullMarked
package org.framefork.jooq.schema.snapshot.postgres;

import org.jspecify.annotations.NullMarked;
