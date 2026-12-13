# jOOQ Schema Snapshot

Dump your database schema into one SQL file, commit it, and generate jOOQ classes from it. Compiling then needs no database and no Docker.

Four parts are published to Maven Central: the dialect-neutral core (`org.framefork:jooq-schema-snapshot`), the MySQL dialect (`org.framefork:jooq-schema-snapshot-mysql`), the PostgreSQL dialect (`org.framefork:jooq-schema-snapshot-postgres`) and the Gradle plugin (plugin id `org.framefork.jooq-schema-snapshot`).

This project is not affiliated with jOOQ or Data Geekery GmbH. "jOOQ" is their trademark, used here to say what the library works with.

## Why

jOOQ generates its classes from a schema, and it has two ways to do that without a live database. Both cost something:

- `DDLDatabase` parses your DDL and runs it on an in-memory H2 database, then reads H2's metadata. H2 is not your database: MySQL's `tinyint(1)` becomes a `Byte`, unsigned types widen, index names clash, and on PostgreSQL much of a real `pg_dump` does not load at all.
- `XMLDatabase` reads a committed export of jOOQ's information_schema model. That works, but the XML of a real schema runs to megabytes, and nobody can review a change to it.

Generating from a live database on every build needs Docker or a database server for every compile, which is what the two options above exist to avoid.

This library takes a third way. A dialect's dumper writes the schema as plain, canonical SQL in the database's own dialect: one schema-qualified statement per table, view, function and procedure, in a stable order. That file is small enough to review, and a new column is a one-line diff. The dialect's reader turns exactly that SQL into jOOQ's information_schema model, following the rules jOOQ applies when it reads the live database, so the generated code is the same as jOOQ would generate from the database itself. A drift check proves that on every build that can start the database.

## How it works

1. **Dump.** The dumper connects to a database that holds the schema: a throwaway container from your image, optionally migrated first, or an existing database. It writes the snapshot `.sql`.
2. **Commit.** The snapshot goes into the repository next to the migration that changed it.
3. **Generate.** jOOQ's code generator reads the snapshot through the dialect's snapshot `Database` (`SnapshotXMLDatabase` and its subclasses). No database, no temporary file: the reader's model goes to jOOQ in memory.
4. **Verify.** In CI, a fresh dump is compared with the committed snapshot, and the reader's result with what jOOQ reads from the live database, both as a model and as generated Java. A difference fails the build.

The core module defines the pieces every dialect shares:

| Piece | What it is |
| --- | --- |
| `SnapshotDialect` | The SPI of one dialect, found with `ServiceLoader` (`SnapshotDialects.find("…")`): its dumper, its reader, and the jOOQ `Database` classes that pair with it. |
| `SchemaDumper`, `DumpOptions` | Dumps a live schema into the snapshot through any JDBC connection: which schemas, include and exclude patterns, the dump modes, the view header mode, dialect-specific switches. The MySQL and PostgreSQL dumpers load and write the schema with schema-dump (`org.framefork:schema-dump`). |
| `SnapshotReader` | Reads the snapshot into jOOQ's information_schema model, and splits it into statements to name changed objects. |
| `SnapshotFile`, `ViewColumnHeader` | Reads a snapshot file, and names the view column header, the same for every dialect. schema-dump's renderer owns the file layout. |
| `SnapshotXMLDatabase` | The base of every dialect's jOOQ `Database`: reads the files of its `scripts` property with the dialect's reader. |
| `check.*` | The drift comparisons and their messages: `SnapshotDiff`, `ModelDiff`, `SourceTreeDiff`, `DriftMessages`. |
| `migration.MigrationRunner` | The hook a build tool calls to migrate the source database before the dump. |
| `testcontainers.DialectTestcontainers` | Starts a throwaway database of one dialect, found with `DialectTestcontainersLookup`. Separate from the dialect, so code generation never needs Testcontainers. |

## Supported databases

| Dialect | Artifact | Tested servers | Column types |
| --- | --- | --- | --- |
| `mysql` | `org.framefork:jooq-schema-snapshot-mysql` | MySQL 8.4 LTS, MySQL 9.7 | the integer types, `decimal`, `double`, `float`, `bit`, `date`, `datetime`, `timestamp`, `time`, `year`, `char`, `varchar`, `binary`, `varbinary`, the text and blob types, `json`, `enum`, `set`, the spatial types, `vector` |
| `postgres` | `org.framefork:jooq-schema-snapshot-postgres` | PostgreSQL 17, PostgreSQL 18 | any, with the Java type that jOOQ gives it: also enums, domains, composite types, arrays, ranges and the types of extensions |

Limits of the MySQL reader:

- It reads the dumper's canonical form: normalized `SHOW CREATE` output, one table element per line, and the dumper's own form of a routine. It also reads the tables and views of `mysqldump --no-data` output, see [A mysqldump file as the snapshot](#a-mysqldump-file-as-the-snapshot). Any other SQL fails with the file and line.
- A column type outside the list above fails with the file and line.
- A view needs a view column header, unless the snapshot holds its SQL and it is a plain projection of one table that is in the snapshot. A view without column types fails the build only when jOOQ would generate its class, see [Views without column types](#views-without-column-types).
- An expression in a check constraint, a default or a generated column can read differently from how jOOQ reads it from the live database, when it holds a non-ASCII string, or a string in another character set than `utf8mb4`. The generated code then differs, and `verifyJooqSnapshot` reports it. To pass the check, leave the table out with the dump's `excludes`.
- A function or procedure is in the snapshot as its signature, see [Functions and procedures](#functions-and-procedures). Triggers and events are not in it; jOOQ generates nothing from them.

The full rule list, and what each rule copies from MySQL or from jOOQ's `MySQLDatabase`, is in [docs/mysql-reader-rules.md](docs/mysql-reader-rules.md).

Limits of the PostgreSQL dialect:

- The reader reads the dumper's own output only, not a `pg_dump` file. The snapshot of a small schema usually loads into an empty server, but a larger one can fail, mostly on the order of objects that use each other.
- What an extension owns is not in the snapshot, unless you set [`postgres.extensionObjects`](#dumping-a-schema). A column of an extension's type keeps that type.
- jOOQ numbers the classes of overloaded functions (`Discount1`, `Discount2`) in the order in which the database created them. A long-lived database can number them differently than a fresh container, and the snapshot then differs.
- Defaults, checks and view SQL name the objects on the connection's `search_path` without their schema, also in the code that jOOQ generates. Two connections with another `search_path` give two snapshots.
- Some code does not compile: the DAO of a table with a composite column, and a domain over an array. jOOQ generates the same code from the live database.
- Every view needs its column header, so `viewColumnHeader = "never"` works only for a schema without views.
- On PostgreSQL 17, jOOQ logs the warning "Version mismatch". It is harmless.

The other rules and the known gaps are in [docs/postgres-reader-rules.md](docs/postgres-reader-rules.md).

## Installation

The plugin is published to Maven Central, not to the Gradle Plugin Portal, so `pluginManagement` needs `mavenCentral()`:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

```kotlin
// build.gradle.kts
plugins {
    `java-library`
    id("org.framefork.jooq-schema-snapshot") version "0.3.0"
}

repositories {
    mavenCentral() // the workers resolve jOOQ, the dialect, the JDBC driver, Flyway and Testcontainers from the project's repositories
}

dependencies {
    api("org.jooq:jooq:3.21.10") // the jOOQ the generated code compiles against; the plugin generates with the same version
}
```

Requirements: Java 21 or newer for the Gradle daemon, Gradle 9 (the suite runs on 9.6.1; older 9.x releases are untested), jOOQ 3.21 (the open-source edition; a commercial edition's group should work through `jooqGroup`, untested), and Docker for the export and verify tasks with the default database source.

The plugin jar holds no jOOQ and no database tooling. Each task runs its work in an isolated class loader with the jOOQ version found on the source set's `compileClasspath`, so the generated code always comes from the jOOQ it compiles against. Gradle puts the build script's own classpath behind that worker classpath in the same class loader, so a jOOQ there (from another plugin, or build logic) does not win; the worker checks the version once more before it generates.

## Quick start

A MySQL schema created by Flyway migrations, the most common setup:

```kotlin
jooqSchemaSnapshot {
    dialect = "mysql"
    packageName = "com.example.app.jooq"
    database {
        testcontainers {
            databaseName = "app" // the schema name in the snapshot and in the generated code
        }
    }
    migrations {
        flyway {
            locations.from(layout.projectDirectory.dir("src/main/resources/db/migration"))
        }
    }
    dump {
        excludes = listOf(".*\\.flyway_schema_history")
    }
}
```

The same for PostgreSQL, with the image pinned:

```kotlin
jooqSchemaSnapshot {
    dialect = "postgres"
    packageName = "com.example.app.jooq"
    database {
        testcontainers {
            image = "postgres:18.7"
        }
    }
    migrations {
        flyway {
            locations.from(layout.projectDirectory.dir("src/main/resources/db/migration"))
        }
    }
    dump {
        excludes = listOf(".*\\.flyway_schema_history")
    }
}
```

Flyway creates the tables in the schema `public` then, and the dump takes that one. For other schemas, set `schemas = listOf("app", "app_reporting")`.

Without `migrations { }` nothing is migrated, and the dump is of whatever the database holds, for example an image built with the schema in it:

```kotlin
jooqSchemaSnapshot {
    dialect = "mysql"
    packageName = "com.example.app.jooq"
    database {
        testcontainers {
            image = "registry.example.com/app-db-with-schema:2026-12-01"
        }
    }
}
```

Then:

```shell
./gradlew exportJooqSnapshot          # starts the database in Docker, migrates, writes src/main/jooq/schema.sql; commit it
./gradlew compileJava                 # generateJooqFromSnapshot runs first, with no database and no Docker
./gradlew verifyJooqSnapshot          # the drift check, also part of ./gradlew check
```

A build without Docker runs `./gradlew build -x test`: `check` then leaves `verifyJooqSnapshot` out.

## The snapshot file

The Gradle plugin keeps the snapshot in `src/main/jooq/schema.sql`, unless `snapshotFile` names another file. It is always SQL. Each dialect defines what its statements look like; the core defines how they are laid out, so every snapshot has the same shape:

- objects grouped by kind in load order: schemas, types, domains, sequences, tables, functions, procedures, views, then materialized views;
- within each kind, ordered by schema and then by name, in Unicode code point order, so the order depends on no database collation. It does not follow dependencies, see [Loading a snapshot into MySQL](#loading-a-snapshot-into-mysql);
- every object name qualified with its schema, so each statement stands alone in a diff and one file holds any number of schemas;
- each statement ends with `;` (on MySQL, a routine with its body stands in a `DELIMITER` block), objects are separated by one blank line, and the file ends with a line break.

The dumper normalizes what would otherwise depend on the data or on who created an object, for example an auto-increment counter or a view's definer. The same schema always gives the same bytes, which is what lets the stale-snapshot check compare the committed file byte for byte.

### Views

By default the snapshot holds only the signature of a view: its [column header](#the-view-column-header), and a placeholder that returns no rows in place of its SQL. A change to the SQL then makes the snapshot stale only if the columns change. The view mode decides how much of the views the snapshot holds:

| Mode | The snapshot holds | Generated view classes |
| --- | --- | --- |
| `none` | no views | none |
| `signatures` (default) | the columns, with a placeholder select | without the view's SQL |
| `full` | the columns and the SQL | with the view's SQL, as jOOQ generates them from the database |

Use `full` if changes to the SQL of a view should show in the snapshot's diff, or if your code reads the SQL from the generated classes. To keep the views in the snapshot but generate no classes of them, set `generateViews = false` next to `dump { }`.

With `none`, or with `generateViews = false`, the drift check cannot compare a function or procedure that has the name of a view: jOOQ's exclude patterns leave out both. With `none`, `verifyJooqSnapshot` reports the routine as drift. Use another view mode then, or leave the routine out too, with `excludes`. With `generateViews = false`, it skips the routine in the comparison of the generated Java.

#### The view column header

No SQL dialect states a view's column types in `CREATE VIEW`: the database derives them from the select. So the dumper writes them above the view, one comment line per column, in the view's column order:

```sql
-- @column `id` bigint unsigned NOT NULL
-- @column `total` decimal(12,2) DEFAULT NULL
CREATE VIEW `app`.`order_totals` AS select NULL AS `id`, NULL AS `total` from DUAL where false;
```

The marker `-- @column ` is the same for every dialect; the payload after it is the dialect's own column-definition syntax. On PostgreSQL it is the column's name and type, as in `-- @column id integer`. Because the header is a plain comment, the file stays valid SQL that any client loads unchanged.

With the view mode `signatures`, the default, every view gets a header. With `full`, the view header mode decides which ones do:

| Mode | Header above |
| --- | --- |
| `always` (default) | every view |
| `when-needed` | only views whose column types the reader cannot derive from the select alone, which keeps the file shorter. On PostgreSQL these are all views |
| `never` | no view; the reader then [cannot type](#views-without-column-types) some of them, on PostgreSQL none |

The header mode `never` contradicts `signatures`. If you set only the header mode, the view mode is `full`; if you set both, the dump fails.

#### Views without column types

A snapshot from another source than the dumper, or with the header mode `never`, can hold views whose column types the reader cannot tell.

On PostgreSQL, the reader fails on the first such view, whatever jOOQ would generate. Add the header of each view, or export the snapshot with the header mode `always`; the other ways out below do not help.

On MySQL, such a view fails the generation only when jOOQ would generate its class. The message lists all of these views with their file and line. The ways out:

- **Leave the view out:** name it in `<excludes>` of your [generator configuration](#generator-configuration). A programmatic jOOQ filter, or `<tables>` and `<records>` both off, does not count.
- **Generate no views:** set `generateViews = false`. With jOOQ's own plugins, set the database property `includeViews` to `false` next to `scripts`. This works for every snapshot, and leaves the views in it. To keep them out of the dump, use the view mode `none`.

  ```kotlin
  jooqSchemaSnapshot {
      generateViews = false
  }
  ```

- **Add the column types:** write a column header above the view.
- **Export the snapshot:** `exportJooqSnapshot` writes the headers from a database, unless the header mode is `never`.

### Functions and procedures

jOOQ generates a class from a routine's name, parameters, return type and comment. It does not read the body. So by default the snapshot holds only the signature, and a change to a body does not make the snapshot stale. A body that fails takes the place of the real one, so nobody takes a database loaded from the snapshot for a working one:

```sql
CREATE FUNCTION `app`.`discount`(
  `rate` decimal(5,2),
  `days` int unsigned
) RETURNS decimal(12,4)
    COMMENT 'the discount of a late order'
    NO SQL
RETURN (SELECT 1 UNION ALL SELECT 2);

CREATE PROCEDURE `app`.`close_order`(
  IN `order_id` bigint unsigned
)
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The jOOQ schema snapshot holds only the signature of this procedure';
```

On PostgreSQL, the same placeholder is an exception. Aggregates and range types are in the snapshot too, since jOOQ generates classes from them:

```sql
CREATE FUNCTION app.discount(rate numeric, days integer DEFAULT 1) RETURNS numeric LANGUAGE plpgsql AS $$BEGIN RAISE EXCEPTION 'body not dumped'; END$$;
```

The routine mode decides how much of the functions and procedures the snapshot holds:

| Mode | The snapshot holds | Generated routine classes |
| --- | --- | --- |
| `none` | no routines, and no range types | none |
| `signatures` (default) | the signatures, with a body that fails | yes, the same as with `full` |
| `full` | the signatures with their characteristics and bodies | yes |

To keep the signatures in the snapshot but generate no classes, leave the routines out in your [generator configuration](#generator-configuration).

Limits of `full` on MySQL:

- The snapshot does not hold the SQL mode of a routine. A body that depends on one, such as `ANSI_QUOTES`, may not load, or may load with another meaning.
- CRLF line ends in a body become LF, also inside string literals.
- A routine in another language than SQL, such as JavaScript on MySQL 9, fails the dump. Leave it out with `excludes`, or use `signatures`.

### Loading a snapshot into MySQL

A snapshot is meant for the code generator, but MySQL can load it, with these limits:

- Set `FOREIGN_KEY_CHECKS = 0` first, because a table can refer to one later in the file.
- A view that selects from a view later in the file does not load in file order.
- With the view mode `full`, load a view with its own schema as the current database: MySQL leaves the schema out of some function calls in a view.

### A mysqldump file as the snapshot

`generateJooqFromSnapshot` and `MySqlSnapshotDatabase` also read what MySQL's own `mysqldump` writes, in place of a snapshot from `exportJooqSnapshot`:

```shell
mysqldump --no-data --skip-triggers --set-gtid-purged=OFF app > src/main/jooq/schema.sql
```

`--skip-triggers` and `--set-gtid-purged=OFF` are not necessary for the reader. The first leaves out what jOOQ does not use. The second keeps a value out of the file that changes with every transaction on the server.

```kotlin
jooqSchemaSnapshot {
    dialect = "mysql"
    generateViews = false // if the generated code needs no views
    verify {
        addToCheck = false // verifyJooqSnapshot fails on a mysqldump file
    }
}
```

What differs between two dumps of the same schema, such as `AUTO_INCREMENT=` values, dates or definers, shows in the file's diff, and does not change the generated code.

The schema of a table:

- **A dump of one database:** you do nothing. mysqldump names the database in a comment at the top of the file (`-- Host: …    Database: app`). A dump with `--skip-comments` or `--compact` has no such comment. Then set `schemas = listOf("app")`, or dump with `--databases app`.
- **A dump of several databases** (`--databases app reporting`, `--all-databases`): you do nothing. The file has a `USE` for each database. MySQL's own databases are left out.
- **Dumps joined by hand into one file:** you do nothing if each part still has its comment or its `USE`. Otherwise, write a `USE app;` line above each part.
- **A dump of a database with another name than in the generated code:** set the dump's name as the input schema and the other one as jOOQ's `outputSchema`, in your [generator configuration](#generator-configuration). Leave `schemas` unset.

  ```xml
  <database>
    <inputSchema>app_dev</inputSchema>
    <outputSchema>app</outputSchema>
  </database>
  ```

The reader takes the first of these: the qualified name of the table, the last `USE` or comment of mysqldump above it, the default schema, a file name `<schema>.<object>.sql`. The default schema is the entry in `schemas`, if there is exactly one. With jOOQ's own plugins it is the database property `defaultSchema`, next to `scripts`, and with the Java API a parameter of `MySqlDdlReader.read`.

What the reader takes from the file:

- **Tables** are read as from a snapshot.
- **Views:** mysqldump writes no column types. The reader takes the types of a view that selects plain columns of one table from that table. For any other view, see [Views without column types](#views-without-column-types). A column header in the file is lost with the next dump. On MySQL 9.7, the live database gives a view's `bit` column another default than its table's, and code generated from the file has the table's.
- **Functions and procedures** (`--routines`) are left out, with a warning that names them.
- **The drift check:** `verifyJooqSnapshot` fails with an explanation, because the file never equals a fresh dump.

The reader skips a fixed list of statements that say nothing about the schema, in the form `mysqldump` from MySQL 8.4 and 9.7 writes them: `SET`, `DROP`, `CREATE DATABASE`, `ALTER DATABASE`, triggers, events, `FLUSH PRIVILEGES`, and rows (`INSERT`, `REPLACE`) with their locks and transactions. Everything else fails. The file has to be UTF-8: mysqldump with rows can write binary values, unless you use `--hex-blob`. Output of `mariadb-dump` is not supported.

#### From a mysqldump file to a full snapshot

If a build can use Docker, let `exportJooqSnapshot` load the file into a throwaway database and dump that. The snapshot then has the column types of all views, and `verifyJooqSnapshot` works:

```shell
mysqldump --no-data --skip-triggers --set-gtid-purged=OFF app \
  | sed "s/, SQL_MODE='NO_AUTO_VALUE_ON_ZERO'//" > src/main/mysql/app.sql
```

```kotlin
jooqSchemaSnapshot {
    dialect = "mysql"
    database {
        testcontainers {
            databaseName = "app"
            username = "root" // the DEFINER of a view needs a privileged user
        }
    }
    migrations {
        sqlScripts {
            scripts.from(layout.projectDirectory.file("src/main/mysql/app.sql"))
        }
    }
}
```

- Do not use `--routines`, `--events` or `--compact`. The first two write `DELIMITER`, which only the `mysql` client understands. With `--compact`, the foreign key checks stay on, and a table that refers to a later one fails.
- `sed` keeps the strict SQL mode of the server. mysqldump's own mode is not strict, and MySQL can then report other nullability and defaults for a view's column than in the original database. An example is `upper(email)`, which becomes `NOT NULL`. The drift check cannot find that, because it loads the same file.
- A view that calls a function does not load, because the file has no functions. Leave the view out with `--ignore-table=app.<view>`.

## Dumping a schema

The dumper is a feature of its own, usable from any Java code with a JDBC connection; the caller brings the connection and the JDBC driver:

```java
SchemaDumper dumper = SnapshotDialects.find("mysql").dumper(); // or "postgres"
DumpOptions options = DumpOptions.builder()
    .schemas("app", "app_reporting")             // none: the connection's current database, or current schema on PostgreSQL
    .excludes("app\\.flyway_schema_history")      // regular expressions on "schema.object", after the includes
    .routines(DumpMode.FULL)
    .views(DumpMode.FULL)
    .viewColumnHeader(ViewColumnHeader.Mode.WHEN_NEEDED)
    .dialectOption(MySqlSchemaDumper.STRIP_TABLE_OPTIONS, "true")
    .build();
try (Connection connection = DriverManager.getConnection(url, user, password)) {
    dumper.dump(connection, options, Path.of("src/main/jooq/schema.sql"));
}
```

| Option | Default | Meaning |
| --- | --- | --- |
| `schemas` | the connection's current database; on PostgreSQL, its current schema | The schemas to dump. |
| `includes` | every table, view and routine | Regular expressions matched against the whole `schema.object`. |
| `excludes` | none | Applied after the includes. |
| `routines` | `SIGNATURES` | How much of the functions and procedures to dump, see [Functions and procedures](#functions-and-procedures). |
| `views` | `SIGNATURES`; `FULL` with the header mode `NEVER` | How much of the views to dump, see [Views](#views). |
| `viewColumnHeader` | `ALWAYS` | Which views get a view column header with the view mode `FULL`, see [The view column header](#the-view-column-header). |
| `mysql.stripTableOptions` | `false` | Leaves `ENGINE=`, `DEFAULT CHARSET=`, `COLLATE=` and `ROW_FORMAT=` out of every `CREATE TABLE`, for teams whose servers differ in those defaults. The table comment stays, and so does a character set that decides the length of text columns: `ucs2`, `utf16`, `utf16le` or `utf32`. jOOQ's generated code does not use the rest. |
| `postgres.extensionObjects` | `false` | `true` puts the functions, tables and types that extensions own into the snapshot. Four common extensions bring over 140 classes, and an upgrade of one can make the snapshot stale. A function of your own with the name of an extension's is in the snapshot either way, with the number it has among all of them: `similarity(int, int)` is `Similarity2` next to `pg_trgm`. |

An unknown dialect option fails.

With the Gradle plugin, the same options go into `jooqSchemaSnapshot { }`, and `exportJooqSnapshot` and `verifyJooqSnapshot` both dump with them, so the verify task's dump compares byte for byte with the committed file:

```kotlin
jooqSchemaSnapshot {
    schemas = listOf("app", "app_reporting")
    dump {
        includes = listOf("app\\..*", "app_reporting\\.report_.*")
        excludes = listOf("app\\.flyway_schema_history")
        routines = "full" // none | signatures (the default) | full
        views = "full" // none | signatures (the default) | full
        viewColumnHeader = "when-needed" // always | when-needed | never; for the view mode full
        dialectOptions.put("mysql.stripTableOptions", "true")
    }
}
```

A dump that holds no objects fails, because an empty snapshot would generate an empty jOOQ schema without complaint.

The file is written through a sibling `.<name>.partial` file and moved over the target once complete, so a failed dump leaves the old snapshot as it was.

A root connection to a throwaway container sees everything the dump needs. For an existing MySQL database, a user that cannot change data is enough, with these privileges on the dumped schemas:

- `SELECT`, for the tables and the columns of views;
- `SHOW VIEW`, only for the view mode `full`;
- `EXECUTE`, for the functions and procedures. If MySQL shows the user none of them, the dump has no routines, and nothing fails;
- `SHOW_ROUTINE`, a global privilege, only for the routine mode `full`. If MySQL hides a body from the user, the dump fails.

On PostgreSQL, any role that can connect can export the snapshot. `verifyJooqSnapshot` needs the role that owns the objects, or a superuser: jOOQ reads them from PostgreSQL's `information_schema`, which hides some of them, or a part of them, from any other role, and the check reports these as drift.

## Database source

`database { }` holds exactly one source. Configuring both fails: when both blocks are there, while the build script is evaluated; when the JDBC URL is set through `database.jdbc.url` next to a `testcontainers { }` block, when the task graph is calculated.

**Testcontainers** (`database { testcontainers { } }`, the default): a throwaway database from an image, started for every run and stopped after it. The dump then depends only on the image and the migrations, which makes `verifyJooqSnapshot` cacheable.

| Property | Default | Notes |
| --- | --- | --- |
| `image` | the dialect's image, `mysql:8.4` or `postgres:18` | Pin a patch tag or a digest: the tag is part of the cache key, so a floating tag lets a cached verify result go stale. A prebuilt image with the schema in it works too. |
| `tmpfs` | `true` | Mounts the data directory on tmpfs. |
| `databaseName`, `username`, `password` | Testcontainers' defaults (`test`) | `databaseName` is also the schema name in the snapshot and in the generated code. A prebuilt image needs the values baked into it. |
| `env`, `command`, `labels` | empty; the label `framefork.jooq-schema-snapshot=<task name>` is always set | `command` replaces the image's command, such as server flags. |
| `startupTimeout` | Testcontainers' default | |

The dumper connects as the privileged user (MySQL: root, with the container's password; PostgreSQL: the container's user, a superuser), because the application user may not see every object.

**JDBC** (`database { jdbc { } }`): an existing database by URL, such as a local development database or a CI service container. It needs neither Docker nor Testcontainers: the plugin adds no Testcontainers to the worker classpath for this source and never loads it.

```kotlin
jooqSchemaSnapshot {
    dialect = "mysql"
    database {
        jdbc {
            url = "jdbc:mysql://localhost:3306/app"
            username = "schema_reader"
            password = providers.environmentVariable("SCHEMA_READER_PASSWORD")
        }
    }
    verify {
        addToCheck = false // a database the build does not own should not decide whether check passes
    }
}
```

| Property | Default | Notes |
| --- | --- | --- |
| `url` | none, required | |
| `username`, `password` | none | Pass the password from an environment variable or a Gradle property, never as a literal: a literal lands in the configuration cache. |
| `privilegedUsername`, `privilegedPassword` | `username`, `password` | The dumper's user, which must see every object to dump (MySQL: `SELECT` and `EXECUTE` on the dumped schemas, and more for a full dump; PostgreSQL: the owner of the objects; see [Dumping a schema](#dumping-a-schema)). |
| `allowMigrations` | `false` | With migrations configured, the tasks fail unless this is `true`, because the migrations would change whatever database the URL points at. |

With no migrations the tasks only read, so a user with the privileges above is enough. `verifyJooqSnapshot` is never cached and never up to date with this source: the database's state is no task input. The dump of a long-lived database can hold objects no migration creates; `dump { excludes }` keeps them out of the snapshot.

## Migrations (optional)

None by default. Every block is optional, and a block runs only when it is configured. Configured blocks run in this order, each as the application user: Flyway, then the SQL scripts, then the custom runner.

```kotlin
jooqSchemaSnapshot {
    migrations {
        flyway {
            locations.from(layout.projectDirectory.dir("db/migration")) // without any, src/main/resources/db/migration
            table = "flyway_schema_history"
            defaultSchema = "app"
            schemas = listOf("app")
            outOfOrder = true
            validateOnMigrate = false
            properties.put("flyway.placeholders.env", "test") // any flyway.* key
        }
        sqlScripts {
            scripts.from(layout.projectDirectory.dir("db/after-migrations"))
        }
        custom {
            runnerClass = "com.example.LiquibaseRunner"
            properties.put("changelog", "db/changelog.xml")
        }
    }
}

dependencies {
    jooqSchemaSnapshotTooling(project(":db-migration-runner")) // the custom runner's classes
}
```

- **Flyway**: the block runs as soon as it is there, even empty, or once `flyway.locationsFromSpringConfig` is set. Its `locations` default to `src/main/resources/db/migration`, and once you name one, only the named ones run. A location that does not exist fails the task, unless you set `properties.put("flyway.failOnMissingLocations", "false")`. Every property maps to Flyway's `flyway.*` configuration key, and `properties` takes any other key, so the plugin mirrors none of Flyway's API. Other unset properties are left to Flyway. The plugin adds `flyway-core` and the dialect's Flyway module to the worker classpath only when the block is configured.
- **Flyway locations from Spring Boot**: see [below](#flyway-locations-from-a-spring-boot-configuration-file).
- **SQL scripts**: run when there is at least one script. Files, and the `.sql` files directly in the given directories, run ordered by file name, each file as one JDBC `execute`, which can hold several statements. On PostgreSQL, a file with several statements runs as one transaction, so a statement that cannot run in one, such as `CREATE INDEX CONCURRENTLY`, fails there. Give it a file of its own.
- **Custom**: runs when `runnerClass` is set. A class implementing `org.framefork.jooq.schema.snapshot.migration.MigrationRunner` with a public no-arg constructor, from the `jooqSchemaSnapshotTooling` configuration. It gets the JDBC URL and credentials of the application user, the `schemas`, the project directory and its `properties`. A Liquibase runner, or the application's own migration code, plugs in here. Its `properties` are task inputs as strings only: a file they name, such as a changelog, is no input, so a change to it does not make a cached `verifyJooqSnapshot` run again.
- **Functions and triggers on MySQL**: a migration with `CREATE FUNCTION` or `CREATE TRIGGER` fails in the default container with `You do not have the SUPER privilege and binary logging is enabled`. Run the migrations as root:

  ```kotlin
  jooqSchemaSnapshot {
      database {
          testcontainers {
              username = "root"
          }
      }
  }
  ```

  MySQL refuses a function without `DETERMINISTIC`, `NO SQL` or `READS SQL DATA` even from root. If your migrations have one, set `command = listOf("--log-bin-trust-function-creators=1")` there instead.

The worker classpath follows the build's versions through `jooqSchemaSnapshotTooling`: the plugin adds Flyway, SnakeYAML, the JDBC driver and Testcontainers at versions it is tested with, but only as preferred versions, so a platform wins:

```kotlin
dependencies {
    jooqSchemaSnapshotTooling(platform("org.springframework.boot:spring-boot-dependencies:4.1.0"))
}
```

### Flyway locations from a Spring Boot configuration file

An application that already names its locations in `spring.flyway.locations` does not have to repeat them:

```kotlin
jooqSchemaSnapshot {
    migrations {
        flyway {
            locationsFromSpringConfig = file("src/main/resources/application.yml")
            springResourceRoots.from(rootProject.file("db-module/src/main/resources")) // only when classpath: locations live elsewhere
        }
    }
}
```

- **What is read**: the locations only, from this one `.yml`, `.yaml` or `.properties` file. Without the setting, Spring Boot's default applies, `classpath:db/migration`. The plugin does not read the other `spring.flyway.*` settings, files that `spring.config.import` names, profile files or environment variables. It skips a document with `spring.config.activate` (or the older `spring.profiles`), with a warning when that document sets locations.
- **Where the directories are**: `classpath:`, or no prefix, means the resource directories of `sourceSet` plus `springResourceRoots`, and every one that has the path counts. When another project or a library has the path too, the plugin finds it there only if you add that resource directory to `springResourceRoots`. `filesystem:` is relative to the project directory. `{vendor}` becomes Spring's id of the database.
- **What fails**: a location without a directory, a `${…}` placeholder, a wildcard, and any other prefix. The message names the location and the file.

`locations` are added to the locations of the file. The plugin's own default location does not apply. Java-based migrations do not run. SnakeYAML is on the worker classpath only with this option.

## Generator configuration

The generator settings (forced types, `unsignedTypes`, includes and excludes, the `<generate>` flags, the naming strategy) live in a jOOQ configuration XML file, jOOQ's own format, which the worker reads with the build's jOOQ. The plugin mirrors none of jOOQ's settings, and the same file works with jOOQ's own codegen plugins.

```kotlin
jooqSchemaSnapshot {
    codegenConfiguration = layout.projectDirectory.file("src/main/jooq/codegen.xml")
}
```

```xml
<configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
  <generator>
    <database>
      <includes>.*</includes>
      <forcedTypes>
        <forcedType><name>BOOLEAN</name><includeTypes>(?i:tinyint\(1\))</includeTypes></forcedType>
      </forcedTypes>
    </database>
    <generate>
      <pojos>true</pojos>
    </generate>
  </generator>
</configuration>
```

What the plugin sets on top of the file:

| Element | Generation | Drift check, live Java | Drift check, live model |
| --- | --- | --- | --- |
| `<generator><name>` | `JavaGenerator`, unless the file names a subclass of it | same | `XMLGenerator` |
| `<database><name>` | the dialect's snapshot `Database`, with `scripts` set to the snapshot | jOOQ's live `Database` (`MySQLDatabase`, or a subclass of `PostgresDatabase` that leaves out what the dump does and sorts what jOOQ reads in no order) | same |
| `<jdbc>` | removed | the source database | same |
| `<database><schemata>` | `schemas`, when the file names neither schemata nor an input schema | same, or the dumped schemas | the dumped schemas |
| `<database><properties>` | the file's; plus `includeViews = false` with `generateViews = false`, and `defaultSchema` with one entry in `schemas` | the file's, plus `dump { dialectOptions }` | `dump { dialectOptions }` |
| includes, excludes | the file's | the file's, plus the objects the dump's options left out | only the dumped objects |
| views | the file's; none with `generateViews = false` | same | all the dump holds |
| routines | the file's; none with `dump { routines = "none" }` | same | all; none with `dump { routines = "none" }` |
| forced types, strategy, `<generate>` | the file's | the file's | none: unsigned types kept, nothing forced |
| `<target>` | `packageName`, `outputDirectory`, `clean = true` | under `reader-check/java/live` | a temporary directory |
| `<logging>`, `<onError>` | `WARN` and `FAIL`, unless the file sets them | same | same |

To generate no classes of functions and procedures, set `<routines>false</routines>`. They then stay in the snapshot; `dump { routines = "none" }` keeps them out of it too.

The top-level properties override the file: `packageName` (default `<project group>.jooq`), `outputDirectory` (default `build/generated-sources/jooq`), `schemas`, and `sourceSet` (default `main`), which compiles the generated code and whose `compileClasspath` gives `jooqVersion` and `jooqGroup`.

Static analysis of the generated code is the build's own business. With Error Prone (`net.ltgt.errorprone`) and Checkstyle, for example:

```kotlin
tasks.withType<JavaCompile>().configureEach {
    options.errorprone.excludedPaths = ".*/generated-sources/jooq/.*"
}
tasks.named<Checkstyle>("checkstyleMain") {
    exclude("com/example/app/jooq/**")
}
```

## Tasks

| Task | Does | Docker | Cached |
| --- | --- | --- | --- |
| `generateJooqFromSnapshot` | Runs jOOQ's `JavaGenerator` on the dialect's snapshot `Database` over the committed snapshot. Its output is a source directory of `sourceSet`, so `compileJava` runs it. | no | yes, relocatable: the inputs are the snapshot, the codegen file, `dialect`, `schemas`, `packageName`, `generateViews`, `dump { routines }`, the jOOQ version and the worker classpath |
| `exportJooqSnapshot` | Opens the database source, runs the migrations, dumps with the `dump { }` options, and writes the snapshot. | Testcontainers source only | never, and never up to date |
| `verifyJooqSnapshot` | The drift check, below. | Testcontainers source only | with the Testcontainers source; never with the JDBC source |

`check` depends on `verifyJooqSnapshot`, unless `verify { addToCheck = false }`, or the build excludes `test` (`-x test`) while `verify { skipWhenTestExcluded }` is on, the default. All three tasks work with the configuration cache.

| `verify { }` | Default | |
| --- | --- | --- |
| `addToCheck` | `true` | |
| `skipWhenTestExcluded` | `true` | |
| `readerDriftCheck` | `true` | Off, only the stale-snapshot check runs. Faster, not recommended. |
| `reportDirectory` | `build/jooq-schema-snapshot` | |
| `exportCommand` | `./gradlew <path of exportJooqSnapshot>`, prefixed with `cd <directory> && ` when the Gradle root project is below the directory that holds the repository's `.git` | Quoted in the stale-snapshot message, so it runs from the repository root. |

The plugin creates three configurations: `jooqSchemaSnapshotTooling` for what you add, and the resolvable worker classpaths `jooqSchemaSnapshotGenerateClasspath` and `jooqSchemaSnapshotDatabaseClasspath`. For the `mysql` and `postgres` dialects, the plugin adds the dialect's artifact at its own version, `jooq-codegen` at the detected version, the database's JDBC driver, and Testcontainers' module of the database and Flyway only when the source and the migrations need them, and SnakeYAML only with `locationsFromSpringConfig`. For a dialect id it does not know, it adds only `jooq-codegen`, and `jooqSchemaSnapshotTooling` brings the rest. Every jOOQ module on the worker classpaths is pinned to the detected group and version with `strictly`, so neither the dialect artifact nor a platform can raise it; a conflicting requirement fails the resolution instead.

### Memory of the Gradle daemon

Each run of one of these tasks leaves 20 to 30 MB of metaspace in use in the Gradle daemon. A task that is up to date or comes from the build cache leaves nothing. With Gradle's default limit of 384 MB, a build can fail after about ten runs, in one build or in several with the same daemon. The error then is `Metaspace` or `Error in code generator`.

Raise the limit in `gradle.properties`. This line replaces Gradle's default, so it also sets the heap size:

```properties
org.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=1g
```

`./gradlew --stop` frees the memory.

## The drift check

`verifyJooqSnapshot` opens the database source, runs the migrations and dumps, as the export does, into `build/jooq-schema-snapshot/`. While the database is still open, it also exports jOOQ's own model of it with `XMLGenerator`, and generates jOOQ's Java from it. Then it closes the database and runs three checks, and reports every problem it finds, not only the first.

1. **Stale snapshot.** The committed file differs from the fresh dump. The message names the changed, missing and removed objects, and the fix is to export again:

   ```
   The committed jOOQ schema snapshot does not match the schema the migrations produce.
     changed: app.orders
     missing: app.notes
   Run:  ./gradlew :exportJooqSnapshot
   and commit src/main/jooq/schema.sql. The expected file is build/jooq-schema-snapshot/schema.sql.
   ```

2. **Reader drift, model.** The reader's model of the fresh dump differs from jOOQ's model of the live database, part by part (a table or view, the routines, or the schemata). A dialect can have jOOQ export both models with `XMLGenerator` instead, when that export loses something the reader's model has. When the snapshot holds only the signatures of views, both reader checks leave the views' SQL out.
3. **Reader drift, Java.** The Java generated from the fresh dump through the snapshot `Database` differs from the Java jOOQ generates from the live database, both with your full generator configuration. This is what the application compiles, so it covers your forced types and naming as well.

The two reader checks report together as "The reader rules have drifted". Exporting again does not fix that: a jOOQ or database upgrade, or a schema construct the reader does not know, changed what jOOQ reads, and the reader has to follow. Both sides are kept for a look and for a bug report:

```
build/jooq-schema-snapshot/
├── schema.sql                 # the fresh dump, the expected snapshot
└── reader-check/              # only after a reader drift
    ├── model/reader/app.orders.xml, model/live/app.orders.xml
    └── java/reader/…, java/live/…
```

If the committed file is [mysqldump output](#a-mysqldump-file-as-the-snapshot), the task fails before it opens the database.

Run it in CI on every change, and always on a jOOQ or database upgrade.

## Using the library without our Gradle plugin

`MySqlSnapshotDatabase` is an ordinary jOOQ `Database`, and so is `PostgresSnapshotDatabase`. For PostgreSQL, the examples below need the artifact `org.framefork:jooq-schema-snapshot-postgres` and the class `org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotDatabase`. Name the class in any jOOQ code generator configuration, with the property `scripts` set to the snapshot: a file, a directory of `.sql` files or a pattern, resolved against jOOQ's basedir, as for jOOQ's own `DDLDatabase`. No `dialect` property and no JDBC connection are needed. This route only generates; it has no dump and no drift check.

With jOOQ's Gradle plugin (tested by the Gradle plugin's TestKit suite), the artifact goes on the build script's classpath, not into the `jooqCodegen` configuration. jOOQ's plugin loads `jooqCodegen` in a class loader of its own below the one that holds its jooq-meta, and the split package described under [Versioning and compatibility](#versioning-and-compatibility) works only within one class loader; from `jooqCodegen`, generation fails with an `IllegalAccessError` on `XMLDatabase.info`.

```kotlin
buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        classpath("org.framefork:jooq-schema-snapshot-mysql:0.3.0")
    }
}

plugins {
    id("org.jooq.jooq-codegen-gradle") version "3.21.10"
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
            <version>0.3.0</version>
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

The reader is a Java API as well, for tools of your own: `SnapshotDialects.find("mysql").reader().read(List.of(Path.of("src/main/jooq/schema.sql")))` returns jOOQ's information_schema model and the reader's warnings, and `MySqlDdlReader` and `PostgresDdlReader` have the same as static methods. Both fail on a view without column types. `MySqlDdlReader.readPartially` reports such views instead.

## Versioning and compatibility

The reader does not ask the database. It encodes two sets of rules that each can change without a compile error:

- what the database prints for a schema, and what it reports in its information schema for the same schema;
- which of that jOOQ's own live `Database` reads, and how: which indexes it skips, how it names constraints, how it maps types.

A database upgrade can change the first, and a jOOQ upgrade the second. In both cases the generated code still compiles, but it may no longer match what jOOQ would generate from the database. That is what [the drift check](#the-drift-check) is for. Its comparisons live in the core module's `check` package, so other build tools can reuse them.

`SnapshotXMLDatabase` hands the reader's model to jOOQ in memory through `org.jooq.meta.xml.FrameforkInMemoryXMLDatabase`, a small class in jOOQ's own package that sets the model field jOOQ's `XMLDatabase` reads. This has two consequences:

- It is a split package. It needs the classpath, with this library and jooq-meta in the same class loader, and does not work on the Java module path. jOOQ's own code generator runs on the classpath, so jOOQ's Gradle and Maven codegen plugins work, as long as this library sits in the class loader that holds their jooq-meta: the build script's classpath for jOOQ's Gradle plugin (tested), the plugin's `<dependencies>` for the Maven plugin (untested). This library's own Gradle plugin puts both into one worker class loader. The jars therefore ship an `Automatic-Module-Name` and no `module-info`.
- If a jOOQ release renames that field, this library fails to compile against it instead of failing at runtime.

Supported versions: Java 21+, jOOQ 3.21 (the open-source edition, `org.jooq`), MySQL 8.4 and 9.7, PostgreSQL 17 and 18. The drift suites in `testing/testing-jooq-schema-snapshot-mysql` and `testing/testing-jooq-schema-snapshot-postgres` run on each of these database versions.

A consumer with dependency locking pins the library's worker artifacts (the core, the dialect and schema-dump) in its `gradle.lockfile`, so an upgrade of the plugin, or the switch from a SNAPSHOT to a release, changes the lockfile too: run the build with `--write-locks` and commit the lockfile with the version bump.

The library's own version starts at 0.x: the SPI and the per-dialect SQL forms may still change. The snapshot file format, including the view header marker, is a contract between the dumper and the reader of the same version. After a change to it, export the snapshot once again.

### Upgrading from 0.1.0

Run `exportJooqSnapshot` once after the upgrade, and commit the result. Until then, `verifyJooqSnapshot` reports the old snapshot as stale if the new dump differs from it. These are the main differences:

- **Views are in the snapshot without their SQL**, and the generated view classes no longer hold it. To keep the SQL, set `dump { views = "full" }`, or `.views(DumpMode.FULL)` on the `DumpOptions` builder of the Java API.
- **Functions and procedures are in the snapshot**, and jOOQ generates their classes, unless your generator configuration leaves routines out. On MySQL, the dump's user needs the `EXECUTE` privilege to see them. Without it the dump has none, and nothing fails. To keep them out, set `dump { routines = "none" }`, or `.routines(DumpMode.NONE)` in the Java API.

Even before the export, the generated code can differ from 0.1.0's in places where 0.1.0 differed from what jOOQ generates from the live database. Some examples:

- the comment of an enum column is also in its enum class;
- an invisible auto-increment column is no identity, and an invisible generated column is no generated column;
- an expression with backslashes, the default of a `binary` column and the length of a `utf16` text column are as MySQL reports them.

**A snapshot written with `viewColumnHeader` set to `when-needed` or `never` can lack the column types of a view**, which fails the build if jOOQ would generate the class of the view. That happens when a view has no header and the reader cannot tell its column types from its SQL. Examples are a view with `UNION`, `EXCEPT`, `STRAIGHT_JOIN`, `HIGH_PRIORITY` or a scalar subquery.

- With `when-needed`, export the snapshot once. The new dump writes a header above such a view.
- With `never`, set another mode and export the snapshot, or [leave the view out of the generated code](#views-without-column-types).

**A Flyway location that does not exist fails the export** and the verification. Correct the location, or set `properties.put("flyway.failOnMissingLocations", "false")` in the `flyway` block to ignore it.

**Schemas that are not in the snapshot fail the generation**, if it holds none of the schemas that `schemas` or your generator configuration names. Correct the names. They are case-sensitive.

In the Java API, **`SnapshotObject` and `MySqlViewColumnHeader` are gone, and `SnapshotFile` only reads**. A third-party dialect's dumper writes the file itself, in the layout that the Javadoc of `SnapshotFile` describes.

**A third-party dialect written against 0.1.0 can report drift in `_routines`**. That happens when the database has functions or procedures and your generator configuration turns routines off, because the drift check compares them anyway. Set `dump { routines = "none" }`.

## Adding a dialect

A dialect is one module: a `SnapshotDialect` with its `SchemaDumper` and `SnapshotReader`, a subclass of `SnapshotXMLDatabase` that jOOQ's configuration names as its `Database`, and optionally a `DialectTestcontainers`. The `SnapshotDialect` and the `DialectTestcontainers` are registered in `META-INF/services`, where `SnapshotDialects` and `DialectTestcontainersLookup` find them. The Gradle plugin needs no change for a new dialect: with an id it does not know, it adds no default artifacts, and the build adds the dialect, its JDBC driver and, as needed, its Testcontainers module and Flyway support to `jooqSchemaSnapshotTooling`. The MySQL module is the one to copy: `modules/jooq-schema-snapshot-mysql` for the dialect, and `testing/testing-jooq-schema-snapshot-mysql` for the drift suite that compares its reader with jOOQ's live `Database` on real servers.

## License

Released under the [Apache License 2.0](LICENSE).
