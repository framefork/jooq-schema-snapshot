-- Columns: every kind of built-in type, defaults, generated columns, and the kinds of table.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;

-- live app/tables/Numbers.java: DSL.name("a"), SQLDataType.SMALLINT
-- live app/tables/Numbers.java: DSL.name("f"), SQLDataType.REAL
-- live app/tables/Numbers.java: DSL.name("g"), SQLDataType.NUMERIC,
-- live app/tables/Numbers.java: DSL.name("h"), SQLDataType.BIGINT
-- live app/tables/Numbers.java: DSL.name("k"), SQLDataType.NUMERIC(5, 2046)
-- live app/tables/Numbers.java: DSL.name("l"), SQLDataType.NUMERIC(12, 4)
-- live app/tables/Numbers.java: DSL.name("m"), DefaultDataType.getDefaultDataType("\"pg_catalog\".\"money\"")
CREATE TABLE app.numbers (
  a smallint, b int, c bigint, d real, e double precision, f float(10), g decimal, h numeric(10), i numeric(18), j numeric(3, 5), k numeric(5, -2), l numeric(12, 4), m money, n oid, o bool
);
-- live app/tables/Characters.java: DSL.name("b"), SQLDataType.VARCHAR,
-- live app/tables/Characters.java: DSL.name("c"), SQLDataType.VARCHAR(7)
-- live app/tables/Characters.java: DSL.name("f"), SQLDataType.CHAR,
-- live app/tables/Characters.java: DSL.name("g"), SQLDataType.CHAR,
-- live app/tables/Characters.java: DSL.name("j"), SQLDataType.CHAR(3)
-- live app/tables/Characters.java: DSL.name("l"), SQLDataType.VARCHAR(8)
CREATE TABLE app.characters (
  a text, b varchar, c varchar(7), d char, e char(5), f bpchar, g "char", h name, i bit, j bit(3), k bit varying, l bit varying(8), m bytea
);
-- live app/tables/Times.java: DSL.name("b"), SQLDataType.LOCALTIME(6)
-- live app/tables/Times.java: DSL.name("c"), SQLDataType.LOCALTIME(3)
-- live app/tables/Times.java: DSL.name("k"), SQLDataType.INTERVAL,
-- live app/tables/Times.java: DSL.name("m"), SQLDataType.INTERVALYEARTOMONTH
-- live app/tables/Times.java: DSL.name("q"), SQLDataType.INTERVALDAYTOSECOND
CREATE TABLE app.times (
  a date, b time, c time(3), d timetz, e timetz(2), f timestamp, g timestamp(0), h timestamptz, i timestamptz(6),
  j interval, k interval(3), l interval year, m interval year to month, n interval month, o interval day, p interval hour, q interval day to second(3), r interval minute to second(2)
);
-- live app/tables/Others.java: DSL.name("a"), SQLDataType.UUID
-- live app/tables/Others.java: DSL.name("d"), SQLDataType.JSONB
-- live app/tables/Others.java: DSL.name("s"), DefaultDataType.getDefaultDataType("\"pg_catalog\".\"int4range\"")
-- live app/tables/Others.java: DSL.name("ac"), DefaultDataType.getDefaultDataType("\"pg_catalog\".\"nt2vector\"").array()
CREATE TABLE app.others (
  a uuid, b xml, c json, d jsonb, e jsonpath, f inet, g cidr, h macaddr, i macaddr8, j point, k box, l path, m polygon, n line, o lseg, p circle, q tsvector, r tsquery,
  s int4range, t numrange, u tstzrange, v daterange, w int4multirange, x regclass, y xid8, z pg_lsn, aa regtype, ab txid_snapshot, ac int2vector, ad oidvector
);
-- live app/tables/Arrays.java: DSL.name("b"), SQLDataType.INTEGER.array().array().array()
-- live app/tables/Arrays.java: DSL.name("d"), SQLDataType.VARCHAR(5).array()
-- live app/tables/Arrays.java: DSL.name("i"), SQLDataType.CHAR.array()
-- live app/tables/Arrays.java: DSL.name("l"), SQLDataType.NUMERIC(6, 2).array()
-- live app/tables/Arrays.java: DSL.name("m"), SQLDataType.NUMERIC(7, 2047).array()
-- live app/tables/Arrays.java: DSL.name("q"), SQLDataType.LOCALDATETIME(2).array()
-- live app/tables/Arrays.java: DSL.name("t"), SQLDataType.INTERVAL.array()
CREATE TABLE app.arrays (
  a int[], b int[][][], c text[], d varchar(5)[], e char(3)[], f bpchar[], g "char"[], h name[], i bit(4)[], j bit varying(9)[], k numeric[], l numeric(6, 2)[], m numeric(7, -1)[],
  n date[], o time(1)[], p timetz[], q timestamp(2)[], r timestamptz[][], s interval[], t interval year[], u uuid[], v jsonb[], w int4range[], x datemultirange[], y bool[], z bytea[]
);

-- Columns of a type that has the name of a table.
-- live app/tables/Date.java: DSL.name("date"), SQLDataType.LOCALDATE
CREATE TABLE app.date (id int PRIMARY KEY, date date);
-- live app/tables/Uuid.java: DSL.name("name"), SQLDataType.VARCHAR
CREATE TABLE app.uuid (id uuid PRIMARY KEY, json json, name name);
CREATE TABLE app.json (id int PRIMARY KEY);
CREATE TABLE app.name (id int PRIMARY KEY, uuids uuid[]);
CREATE TABLE app.int4 (id int PRIMARY KEY);

-- live app/tables/Defaults.java: DSL.raw("'several\nlines; and -- more'::text")
-- live app/tables/Defaults.java: DSL.raw("concat('a', ', ', 'b)')")
-- live app/tables/Defaults.java: DSL.raw("'),('::text")
-- live app/tables/Defaults.java: DSL.raw("\nCASE
CREATE TABLE app.defaults (
  a int DEFAULT 1,
  b text DEFAULT 'it''s "q" \n',
  c timestamptz DEFAULT now(),
  d uuid DEFAULT gen_random_uuid(),
  e jsonb DEFAULT '{"a": 1, "b": [1, 2]}',
  f bool DEFAULT true NOT NULL,
  g numeric(5, 2) DEFAULT 1.5,
  h text[] DEFAULT '{}',
  i date DEFAULT current_date,
  j int DEFAULT (1 + 2),
  k text DEFAULT NULL,
  l timestamptz DEFAULT current_timestamp(3),
  m text DEFAULT E'several\nlines; and -- more',
  n text DEFAULT E'back\\slash ''quote''',
  o text DEFAULT current_user,
  p bytea DEFAULT '\x00',
  q text DEFAULT ' DEFAULT NOT NULL ',
  r text DEFAULT '),(' NOT NULL,
  s text DEFAULT concat('a', ', ', 'b)'),
  t char(3) DEFAULT 'x' NOT NULL,
  u text DEFAULT 'nextval(''x_seq''::regclass)',
  v int[] DEFAULT ARRAY[1, 2],
  -- PostgreSQL prints a CASE with a line break before it.
  w int DEFAULT CASE WHEN current_user = 'x' THEN 1 ELSE 2 END
);

-- live app/tables/Generated.java: DSL.name("c"), SQLDataType.CLOB.nullable(false)
CREATE TABLE app.generated (
  a int,
  b int GENERATED ALWAYS AS (a * 2) STORED,
  c text GENERATED ALWAYS AS (CASE WHEN a > 0 THEN 'a, b)' ELSE ('x' || a::text) END) STORED NOT NULL
);

CREATE TABLE app.collated (a text COLLATE "C", b varchar(3) COLLATE "C" NOT NULL DEFAULT 'x');

-- live app/Tables.java: WITHOUT_COLUMNS
CREATE TABLE app.without_columns ();
-- live not app/tables/DroppedColumn.java: DSL.name("b")
-- live app/tables/DroppedColumn.java: DSL.name("d"), SQLDataType.INTEGER.nullable(false).defaultValue
CREATE TABLE app.dropped_column (a int, b int, c int);
ALTER TABLE app.dropped_column DROP COLUMN b;
ALTER TABLE app.dropped_column ADD COLUMN d int NOT NULL DEFAULT 3;

CREATE UNLOGGED TABLE app.unlogged (a int);
CREATE FOREIGN DATA WRAPPER dummy;
CREATE SERVER "Dummy Server" FOREIGN DATA WRAPPER dummy;
-- live app_reporting/tables/ForeignTable.java: DSL.comment("a foreign table")
-- live app_reporting/tables/ForeignTable.java: "a column of a foreign table"
CREATE FOREIGN TABLE app_reporting.foreign_table (a int NOT NULL, b text) SERVER "Dummy Server";
COMMENT ON FOREIGN TABLE app_reporting.foreign_table IS 'a foreign table';
COMMENT ON COLUMN app_reporting.foreign_table.b IS 'a column of a foreign table';

-- What jOOQ does not read and the dump leaves out.
CREATE FUNCTION app.touch() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';
CREATE TRIGGER touch BEFORE INSERT ON app.collated FOR EACH ROW EXECUTE FUNCTION app.touch();
CREATE RULE ignore AS ON INSERT TO app.unlogged DO INSTEAD NOTHING;
ALTER TABLE app.collated ENABLE ROW LEVEL SECURITY;
CREATE POLICY everything ON app.collated USING (true);

-- The same types in views, and in materialized views, whose columns jOOQ reads differently.
-- live app_reporting/tables/Times.java: DSL.name("c"), SQLDataType.LOCALTIME(3)
-- live app_reporting/tables/Arrays.java: DSL.name("b"), SQLDataType.INTEGER.array(),
CREATE VIEW app_reporting.numbers AS SELECT * FROM app.numbers;
CREATE VIEW app_reporting.characters AS SELECT * FROM app.characters;
CREATE VIEW app_reporting.times AS SELECT * FROM app.times;
CREATE VIEW app_reporting.others AS SELECT * FROM app.others;
CREATE VIEW app_reporting.arrays AS SELECT * FROM app.arrays;
CREATE VIEW app_reporting.defaults AS SELECT * FROM app.defaults;
CREATE VIEW app_reporting.generated AS SELECT * FROM app.generated;
-- live app_reporting/tables/StoredTimes.java: DSL.name("c"), SQLDataType.LOCALTIME,
-- live app_reporting/tables/StoredTimes.java: DSL.name("m"), SQLDataType.INTERVAL,
-- live app_reporting/tables/StoredArrays.java: DSL.name("d"), SQLDataType.VARCHAR.array()
CREATE MATERIALIZED VIEW app_reporting.stored_numbers AS SELECT * FROM app.numbers;
CREATE MATERIALIZED VIEW app_reporting.stored_characters AS SELECT * FROM app.characters;
CREATE MATERIALIZED VIEW app_reporting.stored_times AS SELECT * FROM app.times;
CREATE MATERIALIZED VIEW app_reporting.stored_others AS SELECT * FROM app.others;
CREATE MATERIALIZED VIEW app_reporting.stored_arrays AS SELECT * FROM app.arrays;
CREATE MATERIALIZED VIEW app_reporting.stored_generated AS SELECT * FROM app.generated;
