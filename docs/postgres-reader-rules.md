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

Comment lines above a statement say what no DDL can:

- `-- @constraint <name> FOREIGN KEY …`: PostgreSQL turns a foreign key to a partitioned table into one more per partition. jOOQ generates them all.
- `-- @references <foreign key> <index>`: the index a foreign key uses, when several unique indexes cover its columns. The choice depends on the order in which they were created.
- `-- @not-generated`: the domain is in the file only because a column or another domain is of it. It is of a schema that is not dumped, or an exclude pattern leaves it out. jOOQ generates nothing for it, but gives the column the domain's base type.
- `-- @column <name> <type>`: a column of the view below, one line per column in their order. A view without columns has `-- @no-columns` instead. The reader fails on a view with neither, so `viewColumnHeader = "never"` makes a file that it does not read, unless there are no views.
- `-- @array-type <type> <name>`: the name of the array type of `<type>`, when it is not `_<type>`. PostgreSQL picks another one when that name is taken or too long, and jOOQ shows it. It is above every object with a column of such arrays.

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

## Known gaps

- A view with a column whose name has a line break: the dump fails, and names the view. Exclude it, or set `views = "none"`.
- A CRLF line end inside a default or a check always drifts: the reader reads it as a line feed, like the line ends of a checkout.
- Checks of one table whose names differ only in case can be generated in another order than from the live database. jOOQ's query does not sort the checks of a table, and its own sorting ignores case.
- Functions, procedures and range types are not dumped.
- The comment of an index or constraint that has the name of a domain or composite type: jOOQ takes it for the comment of that.
- An index with the name of a `NOT NULL` constraint: jOOQ leaves it out, and the reader, whose file does not hold these names, generates it. On PostgreSQL 18 the constraint can be of a column or a domain, on 17 of a domain only.
- A domain over `oidvector` or `int2vector`, and columns of `oidvector[]` and `int2vector[]`.
- A sequence and an enum of one name that both have a comment: jOOQ generates either comment for the sequence.
- An index with the name of a constraint of a table that the dump's patterns leave out: jOOQ leaves it out, the reader generates it.
