# MySQL reader rules

`MySqlDdlReader` does not parse SQL in general. It reads MySQL's own canonical `SHOW CREATE TABLE` and `SHOW CREATE VIEW` output and the headers of functions and procedures, as `MySqlSchemaDumper` writes them, or the tables and views of [mysqldump](#mysqldump-output), and builds jOOQ's information_schema model from it. The model must equal what jOOQ's `XMLGenerator` exports from the live database through `MySQLDatabase`, so that the generated Java is the same as when jOOQ reads the database itself.

What the reader encodes is therefore not a grammar but two sets of facts:

- what MySQL reports in `information_schema` for what `SHOW CREATE` prints;
- which of that `MySQLDatabase` reads, and how it filters and names it.

Every rule below was found by diffing the reader's model against a live `XMLGenerator` export of the same database. The drift suite in `testing/testing-jooq-schema-snapshot-mysql` keeps them true: it dumps a fixture schema that has one of each construct, on MySQL 8.4 and on the newest MySQL 9, and compares the reader's model and the generated Java with jOOQ's live result. A rule that changes with a MySQL or jOOQ release fails that suite. The Gradle plugin's `verifyJooqSnapshot` task, added with the plugin, is meant to run the same check against a consumer's own schema.

## Input

- A file holds any number of statements. A statement ends with `;` at the end of a line. A routine with a body stands in a `DELIMITER` block instead. The first line that holds only the delimiter ends it, and `DELIMITER ;` has to follow. The dumper picks a delimiter that is nowhere in the statement.
- An object's schema comes from its qualified name (`` CREATE TABLE `app`.`orders` ``), else from the last `` USE `app`; `` or header comment of mysqldump above it in the file, else it is the default schema given to the reader, else it comes from a file name `<schema>.<object>.sql`. The dumper always qualifies names, so each statement stands alone.
- Comment lines above a statement are kept with it. Lines starting with the view column header marker (`-- @column `) belong to the `CREATE VIEW` below them; above anything else they fail.
- CRLF line ends read like LF, for checkouts with `core.autocrlf`.
- Version comments such as `/*!80000 INVISIBLE */` are unwrapped.
- Anything the reader does not recognize fails with a `MySqlDdlException` naming the file and line, so a new construct fails the build instead of generating something wrong.
- Splitting and parsing are separate stages: `MySqlStatementSplitter`, then the parser.

## mysqldump output

`mysqldump --no-data` prints a table as `SHOW CREATE TABLE` does, so the rules below apply to it. `MySqlDump` holds what differs, and nothing in it applies to a statement that the dumper writes.

- Statements that say nothing about the schema are skipped. The list is fixed, in mysqldump's exact form: `SET`, `DROP`, `CREATE DATABASE`, `ALTER DATABASE … CHARACTER SET`, and `INSERT … VALUES` or `REPLACE … VALUES` with the `LOCK TABLES`, `DISABLE KEYS` and `set autocommit` around it, and `FLUSH PRIVILEGES`. All but the `SET` of the GTID set and the rows have to stand on one line, so that a missing `;` cannot swallow the statement after it.
- A `DELIMITER` block is the dumper's when its statement is a `CREATE FUNCTION` or `CREATE PROCEDURE` with a qualified name. mysqldump never qualifies the name. Any other block has to hold a trigger, an event or a routine, and is skipped whole, because a body can hold anything, a `CREATE TABLE` at the start of a line included. The block ends at a line `DELIMITER ;` after a line that ends with the delimiter. Skipped routines give a warning.
- mysqldump writes a view twice: first a placeholder (`` CREATE VIEW `v` AS SELECT 1 AS `id` ``), then the view, in several version comments. The placeholder is skipped, and the file fails if the view does not follow. The view is read without its `WITH … CHECK OPTION`.
- mysqldump leaves the view's own schema out of its select. A table without a schema there is one of the view's schema.
- A file without any `CREATE TABLE` fails. So does a file that drops a table it creates above.
- The header comment (`-- Host: …    Database: app`) names the schema of what follows it, until the next header or `USE`. It goes before a default schema, so the configuration cannot give the tables of one database to another. It counts only between two statements, and below the line `-- MySQL dump …`.
- A file with the header comment but without its closing line `-- Dump completed` gives a warning that it may be cut off.
- `USE` is read in every form that MySQL's client takes, and ends with its line.
- The tables and views of MySQL's own schemas (`mysql`, `sys`, `information_schema`, `performance_schema`) are left out.
- A file that is not valid UTF-8 fails. A byte order mark is ignored.

## Types

- `data_type` is the base type, then `unsigned`, then the display width MySQL 8 still prints, all without spaces: `bigintunsigned`, `tinyint(1)`, `intunsigned`. `MySQLDatabase` reads it that way, and the `tinyint(1)` display width is what a `BOOLEAN` forced type matches.
- `decimal(p,s) unsigned` reports plain `decimal`.
- Precision and length are MySQL's fixed values: `tinyint` 3, `smallint` 5, `mediumint` 7, `int` 10, `bigint` 19 (20 unsigned), `double` 22, `float` 12 (p and s for `double(p,s)` and `float(p,s)`), `bit(n)` n, `decimal(p,s)` p and s (10 and 0 without arguments), `datetime(n)`, `timestamp(n)` and `time(n)` n, `char(n)`, `varchar(n)`, `binary(n)` and `varbinary(n)` n, `tinytext` and `tinyblob` 255, `text` and `blob` 65535, `mediumtext` and `mediumblob` 16777215, `longtext` and `longblob` -1 (4294967295 as jOOQ's int), `vector(n)` 4 times n, an `enum` the length of its longest literal, and a `set` the length of all its literals with commas between them. Any other type has none.
- The length of a text type is in characters: half of the above in the character sets `ucs2`, `utf16` and `utf16le`, and a quarter in `utf32`, also for `longtext`. The character set is the column's, else the table's. The dumper writes it into a view column header and a routine's signature, and `mysql.stripTableOptions` keeps it.
- Supported types: the integer types, `decimal`, `double`, `float`, `bit`, `date`, `datetime`, `timestamp`, `time`, `char`, `varchar`, `binary`, `varbinary`, the text and blob types, `year`, `json`, `enum`, `set`, the spatial types and `vector`. Any other type fails.
- jOOQ has no type of its own for `vector` and for the spatial types other than `geometry`. It generates an `Object` column with the user type `<schema>.<table>_<column>`, which `MySQLDatabase` gives every column. The reader gives the column that user type, and the drift check adds it to the live model (`MySqlUserTypes`), because `XMLGenerator` does not export it.

## Columns

- `NOT NULL` makes a column not nullable; anything else is nullable.
- `AUTO_INCREMENT` is an identity column, generated `BY DEFAULT`, unless the column is `INVISIBLE` or `NOT SECONDARY`: `MySQLDatabase` reads no identity of such a column. MySQL's generated invisible primary key `my_row_id` is one.
- Defaults are stored as `information_schema.COLUMNS.COLUMN_DEFAULT` stores them:
  - a quoted literal is its value, unquoted, for numbers too (`DEFAULT '0'` is `0`);
  - a literal of a `binary` or `varbinary` column is its bytes in hexadecimal, up to the first zero byte (`DEFAULT 'ab'` is `0x6162`), unless it is empty;
  - `DEFAULT NULL` and no default are no default;
  - `CURRENT_TIMESTAMP(n)` and bit literals (`b'0'`) are kept verbatim;
  - an expression default `(json_object(_utf8mb4'a',json_array()))` is the text inside the parentheses, with every `'` escaped as `\'` and every `\` as `\\`. Non-ASCII text and the character set of a string can differ, see [Known gaps](#known-gaps).
- A generated column keeps its expression, escaped the same way, and its `VIRTUAL` or `STORED`. An `INVISIBLE` or `NOT SECONDARY` one is an ordinary column: `MySQLDatabase` does not read it as generated.
- A column's `COMMENT '…'` is its comment; a column without one has the empty comment, as live.
- Table and column comments are kept verbatim, spaces, tabs and line breaks included, in a table, in a view column that inherits its table column's comment, and in a view column header. `MySQLDatabase` reads them that way and the generated Java comes from them. jOOQ's XML export changes them: `XMLGenerator` writes tabs as spaces, an XML parser reads CRLF as LF, and `MiniJAXB.unmarshal` trims every string (`StringAdapter` calls `String.trim()`). So the drift check puts the whitespace back into its live model from `information_schema` (`MySqlLiveComments`) before it compares.
- `COLLATE`, `SRID`, `ON UPDATE`, `ZEROFILL`, `COLUMN_FORMAT`, `STORAGE`, `ENGINE_ATTRIBUTE` and `SECONDARY_ENGINE_ATTRIBUTE` are read past; jOOQ does not use them. So is `CHARACTER SET`, except for the length of a text type.

## Enums

- An ENUM column's `data_type` is its full type, `enum('A','B')`, and its user type is `<schema>.<table>_<column>`, the name `MySQLDatabase` gives the generated enum.
- jOOQ's information_schema format has no element for enum literals and the open-source `XMLDatabase` declares no enums, so `MySqlSnapshotDatabase` declares one enum per such column, parsing the literals from the data type the way `MySQLDatabase` does. The enum takes the comment of its column.
- jOOQ's `XMLGenerator` export of a live database loses the literals; `MySqlEnumColumns` puts them back from `information_schema.COLUMNS` before the drift check compares the two models.

## Keys and constraints

- Primary and unique keys become constraints named `KEY_<table>_<key name>` (`KEY_orders_PRIMARY`), sorted by name case-insensitively.
- A unique key with a functional key part is left out: `MySQLDatabase` does not see its columns.
- A foreign key resolves its referenced columns to the referenced table's primary or unique key, which must be among the files read. A foreign key into a table outside them, or onto columns that are no primary or unique key, is left out with a warning, as `MySQLDatabase` leaves it out.
- `ON DELETE` and `ON UPDATE` default to `NO ACTION`.
- Check constraints keep their clause, escaped like expression defaults.
- Schemas, tables, constraints and indexes have the empty comment, unless the table has a `COMMENT='…'`. `MySQLDatabase` reads no index comment.

## Indexes

- An index named like one of the table's foreign key or check constraints (the index MySQL creates behind a foreign key) is no index for jOOQ.
- An index with a functional key part is skipped entirely.
- `FULLTEXT` and `SPATIAL` indexes are kept.
- Indexes are sorted by name case-insensitively, and `DESC` key parts are descending. A prefix length (`` `note`(20) ``) is read past.

## Views

- A view whose select is the placeholder of the view mode `signatures` (``select NULL AS `id`, NULL AS `total` from DUAL where false``) has no definition, so jOOQ's class of it holds no SQL. MySQL prints no select in this form.
- Any other view's definition is `` create view `<name>` as <select> `` (`` CREATE VIEW `<name>` AS <select> `` when the select starts with a parenthesis), the select as `information_schema.VIEWS` stores it, which qualifies every table with its schema. `SHOW CREATE VIEW` leaves out the view's own schema, so the dumper puts the `information_schema.VIEWS` text after `AS`.
- A view's column types are not in its DDL. The reader takes them from the view column header when there is one, and fails when the header's column names differ from the view's.
- A view's column names are the ones in its column list (`` CREATE VIEW `app`.`v` (`x`,`y`) AS … ``), else the top-level aliases of its select, the first one when it combines several with `union`. `values row(…)` has the columns `column_0`, `column_1` and so on. MySQL stores the column list apart from the select, so it is not in the view's definition.
- Without a header, a plain projection of one table (`` select `app`.`orders`.`id` AS `id`, … from `app`.`orders` ``) takes the types of its table's columns, which must be among the files read. Four MySQL quirks apply: a view column over a text or blob column reports no default, a view column over an `AUTO_INCREMENT` column reports `DEFAULT 0` and is no identity, a view column over a generated column is no generated column, and a view column reports the comment of the table column it selects.
- For a `float` or `double` column that an expression such as ``sum(`price`)`` created, in a view or in a `CREATE TABLE … AS SELECT`, MySQL reports a precision that depends on the expression, and the column's type in the snapshot does not hold it. The generated Java does not hold it either, so the drift check gives such a column in its live model the precision the reader does (`MySqlFloats`).
- MySQL reports the default of a `bit` column through a view: 8.4 the table column's, 9.7 `b'0'` for a `NOT NULL` column and none for another. A reader without a server cannot tell, so in the header mode `when-needed` a view with a `bit` column gets a header. Without one, the reader takes the table column's default.
- The reader cannot type any other view without a header. The generation fails if jOOQ would generate it. `MySqlDdlReader.read` always fails, and the message names the header lines to add and the `information_schema.COLUMNS` query that gives them.
- The header payload is MySQL's own column definition, built from `information_schema.COLUMNS` (`COLUMN_TYPE`, `IS_NULLABLE`, `COLUMN_DEFAULT`, `COLUMN_COMMENT`, and `CHARACTER_SET_NAME` where it decides a length), so the reader reads it with the same column parser as a table's columns.

## Functions and procedures

- The reader reads a routine's parameters, return type and comment, and nothing behind them. Any other clause in their place fails.
- The dumper builds the header from `information_schema.ROUTINES` and `PARAMETERS`, because `SHOW CREATE` repeats the parameter list as its author typed it. A body, for the routine mode `full`, comes from `SHOW CREATE`: `ROUTINES.ROUTINE_DEFINITION` loses the escapes in string literals.
- MySQL allows a function and a procedure of one name. Their specific names are then `<name>__FUNCTION` and `<name>__PROCEDURE`, and jOOQ adds the type to the names of their classes. The open-source `XMLDatabase` would number them, so `MySqlSnapshotDatabase` reads the routines itself.
- Routines are sorted by schema, then by name in MySQL's collation, which ignores case and accents and puts `_` behind the letters, then functions before procedures. The generated `Routines` class keeps that order.
- `MySQLRoutineDefinition` removes every `@` from a parameter's name.
- A parameter's type is not a column's. Its `data_type` has `unsigned` but no display width, so `tinyint(1)` is `tinyint`. An enum or a set is the bare type, and jOOQ generates a string from it. A date or time type has no precision. `float(p,s)` and `double(p,s)` have p and s.
- The dumper adds the character set and collation to a type, unless they are the default of every schema in the dump and do not decide the length of a text type. A type without them takes the default of the database that is current when the routine is created, so load the snapshot with one of its schemas as the current database. The reader reads past them.

## Loading the snapshot into a server

The snapshot is ordered by name, not by foreign key dependencies, the way `mysqldump` orders tables. Load it with `SET FOREIGN_KEY_CHECKS = 0`, as a `mysqldump` file does. Tables come before routines and routines before views, because a view can call a function. MySQL's definition of a view leaves the schema out of a function call that has none, so a view with its SQL loads with its own schema as the current database. A view over another view is ordered by name only, so a view with its SQL does not load in file order when it selects from a later view. A placeholder select depends on nothing.

## Known gaps

- Triggers and events are not read, and the dumper does not write them; jOOQ generates nothing from them.
- A literal of an enum or set parameter with a character outside the Basic Multilingual Plane, such as an emoji, comes out as `?`: `information_schema` reports it so. The generated code does not hold the literals.
- Some strings in a check constraint, an expression default or a generated column do not read as `information_schema` reports them, so the drift check fails and the generated Java differs:
  - `information_schema` reports a non-ASCII character double-encoded, such as `Å¾` for `ž`, and jOOQ's live generation copies that. `SHOW CREATE` prints the character itself, and `????` for one outside the Basic Multilingual Plane, such as an emoji. The snapshot then does not hold the character.
  - The character set in front of a string can differ, such as `_utf8mb3` and `_utf8mb4`. `SHOW CREATE` derives it again when the table is read, from the table's character set too, and then also prints the string in that character set.
- Partitioning and table options other than the comment are read past.
- Reading `XMLGenerator`'s XML back trims every string of the live model, not only comments. The drift check puts back only the comments' spaces, so a column default or a generation expression that starts or ends with whitespace still shows as a false difference in the model comparison; the generated Java comparison is not affected.
- The reader copies jOOQ's and MySQL's behavior, not MySQL's semantics. When either changes, the drift check fails, and the rule has to follow.
