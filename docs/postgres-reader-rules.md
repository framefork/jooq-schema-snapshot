# PostgreSQL reader rules

`PostgresSchemaDumper` writes a live schema as DDL, and `PostgresDdlReader` reads that file into jOOQ's information_schema model. The Java that jOOQ generates from the model must equal what it generates through `PostgresDatabase` from the live database. So must the export of jOOQ's `XMLGenerator`.

The two halves keep different facts:

- The file says what is in the database. It holds nothing of how jOOQ reads it.
- The reader copies what PostgreSQL's `information_schema` reports for such a schema, and what `PostgresDatabase` makes of it. These rules change with a jOOQ release, and no committed snapshot has to change with them.

The drift suite in `testing/testing-jooq-schema-snapshot-postgres` keeps the rules true, on PostgreSQL 17 and 18. Each fixture file there holds cases of one subject, with comment lines that say what jOOQ generates for a case from the live database.

## The file

- The dumper uses `pg_catalog` only. It never changes the connection's `search_path`: PostgreSQL leaves the schema out of an expression for what is on the path, and jOOQ generates that text.
- Names of objects, and of types outside `pg_catalog`, come with their schema. Expressions (defaults, checks, generated columns, partition bounds) are the text PostgreSQL prints.
- A type is what `format_type` prints, plus two things it leaves out: the schema of a type outside `pg_catalog`, and the number of dimensions of an array.
- A column's `DEFAULT` comes last, and a view's is a statement of its own (`ALTER VIEW … SET DEFAULT`), so the reader takes the rest for the expression. Some expressions start with a line break, which jOOQ generates, so the reader keeps it.
- A comment with a carriage return is an escaped literal (`E'…\r…'`). The reader drops a carriage return before a line feed elsewhere, since a checkout with `core.autocrlf` adds them.
- Left out, because jOOQ does not read it: the options of identity columns and their sequences, storage parameters, the options of views and their `WITH CHECK OPTION`, triggers, rules, policies, and the comments of indexes and constraints.
- The snapshot does not promise to load into an empty server.
- Any role that can connect can make the dump, since `pg_catalog` hides nothing from it. jOOQ reads `information_schema`, which shows a role only what it has privileges on, and some parts, such as defaults, only the owner. So the drift check needs a connection of the owner of everything, or of a superuser.

Comment lines above a statement say what no DDL can:

- `-- @constraint <name> FOREIGN KEY …`: PostgreSQL turns a foreign key to a partitioned table into one more per partition. jOOQ generates them all.
- `-- @references <foreign key> <index>`: the index a foreign key uses, when several unique indexes cover its columns. The choice depends on the order in which they were created.
- `-- @not-generated`: jOOQ generates nothing for the statement's object, which is of a schema that is not dumped, or left out by an exclude pattern or a dump mode. It is in the file because the reader needs its definition: a domain that a column or another domain is of, or the table, view or composite type that a function returns rows of. A table then has only its columns, and a view a placeholder. Above a range type, it says that jOOQ reads only the functions of its multirange type.
- `-- @column <name> <type>`: a column of the view below, one line per column in their order. A view without columns has `-- @no-columns` instead. The reader fails on a view with neither, so `viewColumnHeader = "never"` makes a file that it does not read, unless there are no views.
- `-- @overload <n>`: jOOQ's number of a routine that shares its name with others. Functions, procedures and aggregates are numbered together, in the order of their OIDs as text, so by the age of the functions, and differently on another server. Trigger functions count here, except an extension's that are left out.
- `-- @table`: of several functions of one name that return rows, jOOQ generates this one as a table.
- `-- @returns <type>`: what the aggregate below returns, which `CREATE AGGREGATE` does not say.
- `-- @array-type <type> <name>`: the name of the array type of `<type>`, when it is not `_<type>`. PostgreSQL picks another one when that name is taken or too long, and jOOQ shows it. It is above every object with a column or parameter of such arrays.

The reader reads only this format. What it does not know fails with a `PostgresDdlException` that names the file and line. So does what no database can hold but a merge of two branches can produce, such as a column twice or a key over a column that is not there.

## Types

`PostgresType` has the rules, which are those of `PostgresTableDefinition` and of the functions behind `information_schema.columns`:

- An array is the element's `pg_type` name with ` ARRAY` once per dimension. It has a length only for characters, and a precision only for times and `numeric`.
- `int2vector` and `oidvector` count as arrays, and jOOQ removes the first character of an array's name: `nt2vector`.
- A negative scale shows as 11 bits without a sign: `numeric(5,-2)` has the scale 2046.
- An interval with fields is `INTERVAL YEAR TO MONTH` or `INTERVAL DAY TO SECOND`.
- A time without a precision has 6, a date 0.

## Columns

- `GENERATED … AS IDENTITY` is an identity. In a table without one, so is every column whose default matches `nextval('%_seq'::regclass)`, where `_` stands for any character. Such a column has no default.
- jOOQ takes a column's position from `pg_attribute`, where a dropped column keeps its number. The snapshot cannot know it, and the Java does not hold it, so the drift check numbers the columns of the live model anew.

## Enums, domains and composite types

`PostgresSnapshotModel` holds what jOOQ's information_schema model has no place for, and `PostgresSnapshotDatabase` hands it to jOOQ.

- The type of a column is in the type's own schema, where `XMLDatabase` looks in the table's. The same goes for attributes of composite types.
- An enum without labels is none. Its columns have a type jOOQ does not know, like the ones of a type that is not generated.
- A column of a domain has the domain's base type, and is not nullable when the domain is not. Over an array, the type's name is the domain's without its first character.
- A domain over a domain shows as `USER-DEFINED` in a column, and with the type at the end of the chain as its own base type, but without that type's length and precision.
- A domain has its own checks only, each once per combination of the constraints of the domains below it. jOOQ reads them in no order, so the reader sorts them, and `PostgresLiveDatabase` sorts them on the live side of the drift check.
- An attribute of a composite type has no precision for a time, and no fields for an interval. Like columns, attributes lose their number to dropped ones, and the drift check numbers them anew.
- jOOQ finds what a comment is on by the name: a table, then a domain, a routine, a sequence, a composite type. So the comment of an enum also goes to a sequence of the same name.

## Sequences

- jOOQ hides a sequence named `<table>_<column>_seq` when that column's default is `nextval` of it, whoever owns it. It generates the sequence of a renamed table, and one whose name PostgreSQL quotes in the default.
- jOOQ hides the sequence also when its configuration excludes the table. So the dumper leaves the sequence out together with such a table.
- Start, increment, minimum and maximum have no value when they are 1, 1, 1 and the type's maximum.

## Keys and constraints

- The names of foreign keys and checks are unique per table only. jOOQ's `XMLDatabase` looks constraints up by catalog, schema and name, so the model has the table's name as the catalog of each constraint.
- The columns of a foreign key pair with the key's columns by name (`position_in_unique_constraint`).
- A foreign key to a table that is not among the files, or to a unique index without a constraint, is left out with a warning, as live jOOQ leaves it out.
- A foreign key that uses a plain unique index gets the constraint with the same columns, if there is one. jOOQ then has every column but the first one twice, and no `ON DELETE` and `ON UPDATE`.
- A check's text is the constraint's definition, with every `CHECK ` removed, also inside a string, and with `NOT VALID`, `NO INHERIT` and `NOT ENFORCED` left in.
- A key or foreign key that is deferrable, temporal, not valid or not enforced is an ordinary one.
- A foreign key to a schema that the generator's configuration does not name is left out (`PostgresSnapshotDatabase.loadForeignKeys`). `XMLDatabase` alone would look for a table of that name in any schema.

## Indexes

jOOQ leaves out an index

- that has the name of any constraint of a table or domain in the schema;
- that includes columns (`INCLUDE`);
- that has an expression. jOOQ compares the name its own parser gives an expression with the table's column names, so it generates `lower(b)` as an index of a column `lower`. The reader calls the same parser.

## Tables

- Partitions, inheriting tables, unlogged and foreign tables are ordinary tables.
- Tables, sequences and schemas are in the model sorted by schema and name, as jOOQ reads them.

## Views

- With `views = "signatures"`, the select is a placeholder: `/* body not dumped */ SELECT NULL::integer AS id WHERE false`, over several lines. PostgreSQL never prints a comment in a select. The view then has no definition in the model, so jOOQ's class of it holds no SQL. The reader fails on a placeholder with other columns than the header lines.
- Any other select is the text of `pg_get_viewdef`, which starts with a space or a parenthesis and has no comments. The reader fails on one that does not. The definition is `` CREATE VIEW "<name>" AS <select>; `` with the name as it is, also when it has quotes. jOOQ generates it for views only, not for materialized ones.
- The columns of a view follow the rules of a table's columns. A default that makes a table's column an identity, or hides a sequence, does so in a view too.
- A column of a materialized view has other rules (`PostgresMaterializedViewDefinition`): the base type of a domain in place of the domain, one dimension for any array, no precision for a time, and no fields for an interval. Over another domain, the column has that domain.
- With `views = "none"`, a sequence that a view's default hides is not in the file, like the one of a table that the patterns leave out.

## Routines

- The signature is put together from `pg_proc`. `pg_get_functiondef` leaves out the schemas of types that are on the `search_path`.
- With `routines = "signatures"`, the body is a placeholder that raises an exception. PL/pgSQL refuses some signatures: parameters of the types `"any"`, `internal` or `cstring`, and a parameter with the name of a result column. These get the internal function `any_in` as their body, which fails on any call. Loading it takes a superuser.
- With `routines = "full"`, what `pg_get_functiondef` prints from `LANGUAGE` on follows the signature. The reader does not read a body. One in dollar quotes ends at the same quotes. PostgreSQL prints a `BEGIN ATOMIC` or `RETURN` body without quotes, so the dumper puts the comment `/*$body$*/` before and after it, or `/*$body1$*/` and so on, when the body has that one. It loads with them.
- An aggregate is the same in both modes: its `SFUNC`, `STYPE`, `FINALFUNC` and `INITCOND`. Its other options and the `ORDER BY` of an ordered-set aggregate are left out.
- A type has no arguments, and an array one dimension. A time has the precision 6.
- A routine with `OUT` or `INOUT` parameters has no result.
- jOOQ leaves trigger functions out, unless `includeTriggerRoutines` is set. This setting and `tableValuedFunctionsAsRoutines` change the numbers of overloads, so `PostgresSnapshotDatabase` applies them.
- A function that returns rows is a routine and a table. Its columns are its `OUT`, `INOUT` and `TABLE` parameters. Without `OUT` and `TABLE` ones, they are the columns of the table, view or composite type, or one column with the function's name, also for a materialized view. Arrays have one dimension, unless the function's schema has a table or composite type of that name.
- Of the functions and the table of one name, jOOQ generates the first one as a table: functions first, by the text of their parameters in the order of the database's collation. The others are only routines. `PostgresLiveDatabase` leaves them out of the live side's tables too.
- A function that returns rows and whose name is over 57 bytes is no table. jOOQ looks for `<name>_<OID>`, which PostgreSQL shortens to 63 bytes.
- PostgreSQL creates two functions with a range type and three with its multirange type, all in the schema of the range type. jOOQ generates them, and nothing for the type itself, so the file has `CREATE TYPE … AS RANGE` in their place. `MULTIRANGE_TYPE_NAME` is left out when a pattern leaves out the functions of that name.
- With `routines = "none"`, the range types are left out too.
- Of several comments of one name, such as those of overloaded functions, jOOQ takes the last one, in no order. Both sides of the drift check take the one whose text sorts last by its bytes. jOOQ's own class can generate another one.

## Extensions

- What an extension owns is left out: routines, tables, views, sequences, enums, domains, composite and range types. With the dump option `postgres.extensionObjects = "true"`, it is dumped like everything else.
- `pg_depend` says what an extension owns, by OID. So a user's function with the name of an extension's stays.
- The live side of the drift check leaves the same out, in `PostgresLiveDatabase`. The option comes to it as a database property of jOOQ. jOOQ keeps the OID of a routine in a private field only, so the class reads that field, and fails with a message when a version of jOOQ does not have it.
- jOOQ generates the first one of the functions and the table of one name. The extension's are left out before that, so a user's function or table is generated also where jOOQ's own class would generate the extension's.
- The comments of an extension's objects are left out too, since jOOQ finds objects by name. So is, in every case, the comment of a base type, such as `cube`: jOOQ generates it for a function of the same name, and the dump has no base types to hold it.
- The overloads of an extension count in the numbers: a user's `similarity(integer, integer)` is `Similarity2` without a `Similarity1`. Its trigger functions do not count.
- A column, parameter or function of a type that an extension owns reads like one of a type that a pattern leaves out, with `-- @not-generated` where the reader needs the definition.

## Known gaps

Each of these makes `verifyJooqSnapshot` fail, unless it says that the dump does. They are grouped by the way out.

**Leave the object out with the dump's `excludes`**

- A view with a column whose name has a line break. The dump fails, and names the view.
- A table or domain with a CRLF line end inside a default or a check. The reader takes it for a line feed, like the line ends of a checkout.
- A table with two checks whose names differ only in case. jOOQ does not sort the checks of a table, and its own sorting ignores case.
- A domain over `oidvector` or `int2vector`, and a table with a column of `oidvector[]` or `int2vector[]`.
- A table with an index that has the name of a `NOT NULL` constraint. jOOQ leaves such an index out. The snapshot does not hold these names, so the reader generates the index. On PostgreSQL 18 the constraint can be of a column or a domain, on 17 of a domain only.
- A table with an index that has the name of a constraint of a table that is already left out. jOOQ leaves such an index out, the reader generates it.
- A range type that was added to an extension with `ALTER EXTENSION … ADD TYPE`. Its functions do not become the extension's, so jOOQ generates them, and the dump leaves them out with the type.
- A function that returns rows and whose name is 53 to 57 bytes long. Whether jOOQ reads it as a table depends on the length of its OID.

**Change a setting, or rename the function**

- With `views = "none"`, a function that has the name of a view, also of an extension's view. The drift check excludes the view from the live side by its name, and the function with it, while the dump holds the function. When the function returns rows, every other function with a parameter, a column or a result of the view's type differs too, because jOOQ takes the function's table for the view. Use another view mode.
- With `tableValuedFunctionsAsRoutines = false`, a function with the name of an extension's that returns rows. With `includeTriggerRoutines`, one with the name of an extension's trigger function. jOOQ then numbers the overloads without those functions, which are not in the dump.
- A function that shares its name with a trigger function of yours and with a function of an extension, when its number is 1. jOOQ numbers it, the reader does not.

**Use another database role**

- A role without privileges on some objects, such as one without `EXECUTE` on a function. jOOQ does not read these from the live database, and the dump holds them. Use the role that owns the objects, or a superuser.

**Use a newly created database**

- The functions of a range type that was created while the server's OIDs went from 99999 to 100000, or got another digit later. The reader numbers the functions as if their OIDs had the same length.

**Remove the comment, or leave the object out**

The generated code differs only in a comment:

- A function's comment, when the function is not in the dump (`routines = "none"`, or a pattern) and a table or sequence without a comment has its name. jOOQ generates the comment for that.
- The comment of an index or constraint that has the name of a domain or composite type. jOOQ generates it for that.
- The comment of a multirange type. jOOQ generates it for the functions of the type.
