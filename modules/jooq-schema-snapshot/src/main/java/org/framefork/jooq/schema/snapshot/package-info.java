/**
 * Generates jOOQ code from a committed SQL schema snapshot instead of a live database. This package is the dialect-neutral core.
 *
 * <ul>
 *   <li>{@link org.framefork.jooq.schema.snapshot.SnapshotDialect} is the SPI of one SQL dialect: its {@link org.framefork.jooq.schema.snapshot.SchemaDumper}
 *       writes a live schema into the dialect's canonical snapshot SQL, and its {@link org.framefork.jooq.schema.snapshot.SnapshotReader} reads that SQL
 *       into jOOQ's information_schema model. {@link org.framefork.jooq.schema.snapshot.SnapshotDialects} finds the dialects on the classpath.</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.SnapshotFile} reads a snapshot file, whose layout schema-dump's renderer owns, and
 *       {@link org.framefork.jooq.schema.snapshot.ViewColumnHeader} names the comment lines that type a view's columns.</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase} is the base of every dialect's jOOQ {@code Database}: it reads the snapshot files of its
 *       {@code scripts} property and hands the model to jOOQ's code generator in memory.</li>
 *   <li>{@link org.framefork.jooq.schema.snapshot.InformationSchemaTables} and the {@code check} package compare a reader's model and generated code with
 *       what jOOQ reads from the live database.</li>
 * </ul>
 */
@NullMarked
package org.framefork.jooq.schema.snapshot;

import org.jspecify.annotations.NullMarked;
