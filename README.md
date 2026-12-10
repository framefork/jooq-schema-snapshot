# jOOQ Schema Snapshot

Dump your database schema into one SQL file, commit it, and generate jOOQ classes from it. Compiling then needs no database and no Docker.

> **Status: under development, not released.** The repository so far holds the dialect-neutral core (`org.framefork:jooq-schema-snapshot`) and the MySQL dialect (`org.framefork:jooq-schema-snapshot-mysql`). The Gradle plugin comes next; the sections that depend on it say so. Nothing is published to Maven Central yet.

This project is not affiliated with jOOQ or Data Geekery GmbH. "jOOQ" is their trademark, used here to say what the library works with.

## Why

jOOQ generates its classes from a schema, and it has two ways to do that without a live database. Both cost something:

- `DDLDatabase` parses your DDL and runs it on an in-memory H2 database, then reads H2's metadata. H2 is not your database: MySQL's `tinyint(1)` becomes a `Byte`, unsigned types widen, index names clash, and on PostgreSQL much of a real `pg_dump` does not load at all.
- `XMLDatabase` reads a committed export of jOOQ's information_schema model. That works, but the XML of a real schema runs to megabytes, and nobody can review a change to it.

Generating from a live database on every build needs Docker or a database server for every compile, which is what the two options above exist to avoid.

This library takes a third way. A dialect's dumper writes the schema as plain, canonical SQL, as the database itself prints it: one schema-qualified statement per table and view, in a stable order. That file is small enough to review, and a new column is a one-line diff. The dialect's reader turns exactly that SQL into jOOQ's information_schema model, following the rules jOOQ applies when it reads the live database, so the generated code is the same as jOOQ would generate from the database itself. A drift check, which comes with the Gradle plugin, is meant to prove that on every build that can start the database; the core module already holds its comparisons.

## How it works

1. **Dump.** The dumper connects to a database that holds the schema: a throwaway container from your image, optionally migrated first, or an existing database. It writes the snapshot `.sql`.
2. **Commit.** The snapshot goes into the repository next to the migration that changed it.
3. **Generate.** jOOQ's code generator reads the snapshot through the dialect's snapshot `Database` (`SnapshotXMLDatabase` and its subclasses). No database, no temporary file: the reader's model goes to jOOQ in memory.
4. **Verify** (comes with the Gradle plugin). In CI, a fresh dump is compared with the committed snapshot, and the reader's result with what jOOQ reads from the live database, both as a model and as generated Java. A difference fails the build.

The core module defines the pieces every dialect shares:

| Piece | What it is |
| --- | --- |
| `SnapshotDialect` | The SPI of one dialect, found with `ServiceLoader` (`SnapshotDialects.find("…")`): its dumper, its reader, and the jOOQ `Database` classes that pair with it. |
| `SchemaDumper`, `DumpOptions` | Dumps a live schema into the snapshot through any JDBC connection: which schemas, include and exclude patterns, the view header mode, dialect-specific switches. |
| `SnapshotReader` | Reads the snapshot into jOOQ's information_schema model, and splits it into statements to name changed objects. |
| `SnapshotFile`, `ViewColumnHeader` | The file layout and the view column header, the same for every dialect. |
| `SnapshotXMLDatabase` | The base of every dialect's jOOQ `Database`: reads the files of its `scripts` property with the dialect's reader. |
| `check.*` | The drift comparisons and their messages: `SnapshotDiff`, `ModelDiff`, `SourceTreeDiff`, `DriftMessages`. |
| `migration.MigrationRunner` | The hook a build tool calls to migrate the source database before the dump. |
| `testcontainers.DialectTestcontainers` | Starts a throwaway database of one dialect, found with `DialectTestcontainersLookup`. Separate from the dialect, so code generation never needs Testcontainers. |

## Supported databases

| Dialect | Artifact | Tested servers | Column types |
| --- | --- | --- | --- |
| `mysql` | `org.framefork:jooq-schema-snapshot-mysql` | MySQL 8.4 LTS, MySQL 9.7 | the integer types, `decimal`, `double`, `float`, `bit`, `date`, `datetime`, `timestamp`, `time`, `char`, `varchar`, `binary`, `varbinary`, `text`, `mediumtext`, `longtext`, `longblob`, `json`, `enum` |

Limits of the MySQL reader:

- It reads the dumper's canonical form only: normalized `SHOW CREATE` output, one table element per line. Plain `mysqldump` output is not read yet.
- A column type outside the list above (`set`, `year`, `blob`, the spatial types) fails with the file and line.
- A view needs a view column header, unless it is a plain projection of one table that is in the snapshot.
- Routines, triggers and events are not dumped or read.

The full rule list, and what each rule copies from MySQL or from jOOQ's `MySQLDatabase`, is in [docs/mysql-reader-rules.md](docs/mysql-reader-rules.md).

A PostgreSQL dialect is planned as a separate module with its own dumper and reader.

## Installation

Added with the Gradle plugin.

## Quick start

Added with the Gradle plugin.

## The snapshot file

The snapshot is always SQL. Each dialect defines what its statements look like; the core defines how they are laid out, so every snapshot has the same shape:

- objects grouped by kind in load order: types, domains, sequences, tables, views, then materialized views (MySQL has only tables and views). Within a kind the order is by name, not by dependency, as in a `mysqldump` file: load a MySQL snapshot with `SET FOREIGN_KEY_CHECKS = 0`, and a view that selects from a view later in the file does not load in file order;
- within each kind, ordered by schema and then by name, in Unicode code point order, so the order depends on no database collation (a view over another view is ordered by name only);
- every object name qualified with its schema, so each statement stands alone in a diff and one file holds any number of schemas;
- each statement ends with `;`, objects are separated by one blank line, and the file ends with a line break.

The dumper normalizes what would otherwise depend on the data or on who created an object, for example an auto-increment counter or a view's definer. The same schema always gives the same bytes, which is what lets the stale-snapshot check compare the committed file byte for byte.

### The view column header

No SQL dialect states a view's column types in `CREATE VIEW`: the database derives them from the select. So the dumper writes them above the view, one comment line per column, in the view's column order:

```sql
-- @jooq-column `id` bigint unsigned NOT NULL
-- @jooq-column `total` decimal(12,2) DEFAULT NULL
CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `app`.`order_totals` AS select …;
```

The marker `-- @jooq-column ` is the same for every dialect; the payload after it is the dialect's own column-definition syntax. Because the header is a plain comment, the file stays valid SQL that any client loads unchanged.

The dumper's view header mode decides which views get a header:

| Mode | Header above |
| --- | --- |
| `always` (default) | every view |
| `when-needed` | only views whose column types the reader cannot derive from the select alone, which keeps the file shorter |
| `never` | no view; the reader then fails on a view it cannot type |

## Dumping a schema

The dumper is a feature of its own, usable from any Java code with a JDBC connection; the caller brings the connection and the JDBC driver:

```java
SchemaDumper dumper = SnapshotDialects.find("mysql").dumper(); // or new MySqlSchemaDumper()
DumpOptions options = DumpOptions.builder()
    .schemas("app", "app_reporting")             // none: the connection's current database
    .excludes("app\\.flyway_schema_history")      // regular expressions on "schema.object", after the includes
    .viewColumnHeader(ViewColumnHeader.Mode.WHEN_NEEDED)
    .dialectOption(MySqlSchemaDumper.STRIP_TABLE_OPTIONS, "true")
    .build();
try (Connection connection = DriverManager.getConnection(url, user, password)) {
    dumper.dump(connection, options, Path.of("src/main/jooq/schema.sql"));
}
```

| Option | Default | Meaning |
| --- | --- | --- |
| `schemas` | the connection's current database | The schemas to dump. |
| `includes` | every table and view | Regular expressions matched against the whole `schema.object`. |
| `excludes` | none | Applied after the includes. |
| `viewColumnHeader` | `ALWAYS` | Which views get a view column header, see above. |
| `mysql.stripTableOptions` | `false` | Leaves `ENGINE=`, `DEFAULT CHARSET=`, `COLLATE=` and `ROW_FORMAT=` out of every `CREATE TABLE`, for teams whose servers differ in those defaults. The table comment stays. jOOQ's generated code does not use them. An unknown dialect option fails. |

The file is written through a sibling `.<name>.partial` file and moved over the target once complete, so a failed dump leaves the old snapshot as it was.

The MySQL connection needs to see every view definition of the dumped schemas: `SELECT` and `SHOW VIEW` on them. A root connection to a throwaway container has both; for an existing database, a read-only user with those two privileges is enough.

## Database source

Added with the Gradle plugin.

## Migrations (optional)

Added with the Gradle plugin.

## Generator configuration

Added with the Gradle plugin.

## Tasks

Added with the Gradle plugin.

## The drift check

Added with the Gradle plugin.

## Using the library without our Gradle plugin

`MySqlSnapshotDatabase` is an ordinary jOOQ `Database`. Name it in any jOOQ code generator configuration, with the property `scripts` set to the snapshot: a file, a directory of `.sql` files or a pattern, resolved against jOOQ's basedir, as for jOOQ's own `DDLDatabase`. No `dialect` property and no JDBC connection are needed. This route only generates; it has no dump and no drift check.

With jOOQ's Gradle plugin (this route gets a test with the Gradle plugin module):

```kotlin
plugins {
    id("org.jooq.jooq-codegen-gradle") version "3.21.10"
}

dependencies {
    jooqCodegen("org.framefork:jooq-schema-snapshot-mysql:0.1.0")
}

jooq {
    configuration {
        generator {
            database {
                name = "org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase"
                inputSchema = "app"
                properties {
                    property {
                        key = "scripts"
                        value = "src/main/jooq/schema.sql"
                    }
                }
            }
            target {
                packageName = "com.example.app.jooq"
            }
        }
    }
}
```

With jOOQ's Maven plugin (untested), the artifact goes into the plugin's dependencies:

```xml
<plugin>
    <groupId>org.jooq</groupId>
    <artifactId>jooq-codegen-maven</artifactId>
    <version>3.21.10</version>
    <dependencies>
        <dependency>
            <groupId>org.framefork</groupId>
            <artifactId>jooq-schema-snapshot-mysql</artifactId>
            <version>0.1.0</version>
        </dependency>
    </dependencies>
    <configuration>
        <generator>
            <database>
                <name>org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase</name>
                <inputSchema>app</inputSchema>
                <properties>
                    <property>
                        <key>scripts</key>
                        <value>${project.basedir}/src/main/jooq/schema.sql</value>
                    </property>
                </properties>
            </database>
            <target>
                <packageName>com.example.app.jooq</packageName>
            </target>
        </generator>
    </configuration>
</plugin>
```

Version 0.1.0 is not released yet; a local build installs `0.1.0-SNAPSHOT` with `./gradlew publishToMavenLocal`.

The reader is a Java API as well, for tools of your own: `SnapshotDialects.find("mysql").reader().read(List.of(Path.of("src/main/jooq/schema.sql")))` returns jOOQ's information_schema model and the reader's warnings, and `MySqlDdlReader` has the same as static methods.

## Versioning and compatibility

The reader does not ask the database. It encodes two sets of rules that each can change without a compile error:

- what the database prints for a schema, and what it reports in its information schema for the same schema;
- which of that jOOQ's own live `Database` reads, and how: which indexes it skips, how it names constraints, how it maps types.

A database upgrade can change the first, and a jOOQ upgrade the second. In both cases the generated code still compiles, but it may no longer match what jOOQ would generate from the database. That is what the drift check is for. It comes with the Gradle plugin; the comparisons it runs are already in the core module (`check.SnapshotDiff`, `check.ModelDiff`, `check.SourceTreeDiff`). It compares the reader's model and the Java generated from it with jOOQ's own result on a live database of the same schema, and names the tables and files that differ. The recommendation is to run it in CI, and always on a jOOQ or database upgrade.

`SnapshotXMLDatabase` hands the reader's model to jOOQ in memory through `org.jooq.meta.xml.FrameforkInMemoryXMLDatabase`, a small class in jOOQ's own package that sets the model field jOOQ's `XMLDatabase` reads. This has two consequences:

- It is a split package. It needs the classpath, with this library and jooq-meta in the same class loader, and does not work on the Java module path. jOOQ's own code generator runs on the classpath, so jOOQ's Gradle and Maven codegen plugins should work; the Gradle plugin route gets a test with the Gradle plugin module, and the Maven route is untested. The jars therefore ship an `Automatic-Module-Name` and no `module-info`.
- If a jOOQ release renames that field, this library fails to compile against it instead of failing at runtime.

Supported versions: Java 21+, jOOQ 3.21 (the open-source edition, `org.jooq`), MySQL 8.4 and 9.7. The drift suite in `testing/testing-jooq-schema-snapshot-mysql` runs on each tested MySQL version.

The library's own version starts at 0.x: the SPI and the per-dialect SQL forms may still change once the second dialect exists. The snapshot file format, including the view header marker, is a contract between the dumper and the reader of the same version. After a change to it, export the snapshot once again.

## Adding a dialect

A dialect is one module: a `SnapshotDialect` with its `SchemaDumper` and `SnapshotReader`, a subclass of `SnapshotXMLDatabase` that jOOQ's configuration names as its `Database`, and optionally a `DialectTestcontainers`. The `SnapshotDialect` and the `DialectTestcontainers` are registered in `META-INF/services`, where `SnapshotDialects` and `DialectTestcontainersLookup` find them. The MySQL module is the one to copy: `modules/jooq-schema-snapshot-mysql` for the dialect, and `testing/testing-jooq-schema-snapshot-mysql` for the drift suite that compares its reader with jOOQ's live `Database` on real servers.

## License

Released under the [Apache License 2.0](LICENSE).
