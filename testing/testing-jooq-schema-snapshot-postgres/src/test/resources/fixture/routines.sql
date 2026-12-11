-- Functions, procedures, aggregates and range types.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA elsewhere;

CREATE TYPE app.state AS ENUM ('new', 'paid');
CREATE DOMAIN app.amount AS int CHECK (VALUE > 0);
CREATE DOMAIN app.required AS numeric(8, 3) NOT NULL;
CREATE DOMAIN app.texts AS varchar(4)[];
CREATE TYPE app.address AS (street text, zip varchar(10), state app.state, amount app.amount, tags text[], matrix int[][], required app.required, texts app.texts, at timestamptz(3), took interval minute to second(2));
CREATE TABLE app.customer (
  id serial PRIMARY KEY, name varchar(50) NOT NULL DEFAULT 'x', total numeric(12, 2), state app.state, amount app.amount, address app.address, tags text[], matrix int[][],
  states app.state[], at timestamptz(3), required app.required, texts app.texts, day date, bits bit(4), vector int2vector, twice int GENERATED ALWAYS AS (1 + 1) STORED
);
CREATE VIEW app.customer_view AS SELECT id, name, matrix, required FROM app.customer;
ALTER VIEW app.customer_view ALTER COLUMN id SET DEFAULT 7;
CREATE MATERIALIZED VIEW app.customer_stored AS SELECT id, name FROM app.customer;
CREATE TYPE elsewhere.code AS ENUM ('x');
CREATE DOMAIN elsewhere.number AS numeric(5, 1) NOT NULL;
CREATE TYPE elsewhere.pair AS (a elsewhere.number, b int[], c elsewhere.code);
CREATE TABLE elsewhere.place (id serial PRIMARY KEY, number elsewhere.number, matrix int[][], required app.required);
COMMENT ON COLUMN elsewhere.place.id IS 'not in the dump';
CREATE VIEW elsewhere.place_view AS SELECT id, number FROM elsewhere.place;

-- Scalars.
-- live app/routines/Scalar.java: extends AbstractRoutine<BigDecimal>
CREATE FUNCTION app.scalar(a int, b text) RETURNS numeric(10, 2) LANGUAGE sql AS 'SELECT 1.0';
-- live app/routines/Nothing.java: extends AbstractRoutine<java.lang.Void>
CREATE FUNCTION app.nothing() RETURNS void LANGUAGE sql AS 'SELECT 1';
-- live app/routines/Unnamed.java: Internal.createParameter("_1", SQLDataType.INTEGER, true)
CREATE FUNCTION app.unnamed(int, text, timestamp with time zone, character varying, double precision) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/routines/Double.java: "double", SQLDataType.DOUBLE
CREATE FUNCTION app.double(a double precision, "double" double precision, "time" time) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/routines/Variadic.java: String[]
CREATE FUNCTION app.variadic(a int, VARIADIC b text[]) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/routines/Defaults.java: DSL.raw("'x, y) DEFAULT'::text")
CREATE FUNCTION app.defaults(a int DEFAULT 5, b text DEFAULT 'x, y) DEFAULT', c timestamptz DEFAULT now(), d int[] DEFAULT ARRAY[1, 2], e text DEFAULT E'a\\b') RETURNS text LANGUAGE sql AS 'SELECT ''x''';
-- live app/routines/UnnamedDefaults.java: Internal.createParameter("_2", SQLDataType.CLOB.defaultValue(
CREATE FUNCTION app.unnamed_defaults(int, text DEFAULT 'x', "char" DEFAULT 'c', app.state DEFAULT 'new', double precision DEFAULT 1, timestamptz DEFAULT now(), VARIADIC int[] DEFAULT '{}') RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE PROCEDURE app.run_unnamed(int, INOUT text DEFAULT 'x', INOUT app.amount DEFAULT 3) LANGUAGE sql AS 'SELECT NULL::text, NULL::app.amount';
COMMENT ON PROCEDURE app.run_unnamed(int, text, app.amount) IS 'without names';
CREATE TYPE app."default" AS ENUM ('a');
CREATE FUNCTION app.of_default(a app."default" DEFAULT 'a', "default" app."default" DEFAULT 'a') RETURNS app."default" LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.unnamed_step(numeric, numeric, double precision DEFAULT 1) RETURNS numeric LANGUAGE sql AS 'SELECT $1';
CREATE AGGREGATE app.unnamed_total(numeric, double precision) (SFUNC = app.unnamed_step, STYPE = numeric);
CREATE TYPE app.hostile AS ENUM ('it''s');
-- live app/routines/EnumDefault.java: DSL.raw("'it''s'::app.hostile")
CREATE FUNCTION app.enum_default(a app.hostile DEFAULT 'it''s', b int DEFAULT CASE WHEN current_user = 'x' THEN 1 ELSE 2 END, c text DEFAULT E'x\n LANGUAGE y') RETURNS text LANGUAGE sql AS 'SELECT ''x''';
-- live app/routines/Out1.java: addOutParameter(B)
-- live app/routines/Out1.java: AbstractRoutine<java.lang.Void>
CREATE FUNCTION app.out1(a int, OUT b text) LANGUAGE sql AS 'SELECT ''x''';
CREATE FUNCTION app.out2(a int, OUT b text, OUT c app.state) LANGUAGE sql AS $$SELECT 'x', 'new'::app.state$$;
CREATE FUNCTION app.out_between(a int, OUT b int, c int) LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.unnamed_out(int, OUT text, OUT int) LANGUAGE sql AS 'SELECT NULL::text, 1';
-- live app/routines/Inout1.java: addInOutParameter(A)
CREATE FUNCTION app.inout1(INOUT a int) LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.inout2(INOUT a int, INOUT b text) LANGUAGE sql AS 'SELECT a, b';
-- An IN parameter and a result column of one name. PL/pgSQL refuses it.
-- live app/routines/SharedName.java: A1 = Internal.createParameter("a"
-- live app/routines/SharedName.java: A2 = Internal.createParameter("a"
CREATE FUNCTION app.shared_name(a int) RETURNS TABLE (a int) LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.shared_out(a int, OUT a int) LANGUAGE sql AS 'SELECT 1';
-- live app/routines/Event.java: class Event
CREATE FUNCTION app.event() RETURNS event_trigger LANGUAGE plpgsql AS 'BEGIN END';
-- live app/routines/Win.java: class Win
CREATE FUNCTION app.win() RETURNS bigint LANGUAGE internal WINDOW AS 'window_row_number';
CREATE FUNCTION app.any_text(VARIADIC "any") RETURNS text LANGUAGE internal AS 'text_concat_ws';
CREATE FUNCTION app.poly(a anyelement, b anyarray) RETURNS anyelement LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.undefined() RETURNS record LANGUAGE sql AS $$SELECT 1, 'x'$$;
-- live app/routines/MixedCase.java: "Mixed Case"
CREATE FUNCTION app."Mixed Case"("A b" int, "c,(" text) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app."class"("int" int, "select" text, language text) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app."odd;fn(x)"(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';

-- Types of parameters and results.
-- live app/routines/OfEnum.java: State
CREATE FUNCTION app.of_enum(a app.state) RETURNS app.state LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.of_domain(a app.amount, b app.texts) RETURNS app.amount LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.of_composite(a app.address, INOUT b app.address) LANGUAGE sql AS 'SELECT b';
CREATE FUNCTION app.returns_composite() RETURNS app.address LANGUAGE sql AS 'SELECT NULL::app.address';
CREATE FUNCTION app.returns_row() RETURNS app.customer LANGUAGE sql AS 'SELECT * FROM app.customer LIMIT 1';
CREATE FUNCTION app.of_views(a app.customer_view, b app.customer_stored, c app.customer_view[], OUT d app.customer_view) LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.returns_view() RETURNS app.customer_view LANGUAGE sql AS 'SELECT * FROM app.customer_view LIMIT 1';
CREATE FUNCTION app.rows_of_views(a app.customer_view) RETURNS TABLE (v app.customer_view, s app.customer_stored, vs app.customer_view[]) LANGUAGE sql
  AS 'SELECT NULL::app.customer_view, NULL::app.customer_stored, NULL::app.customer_view[]';
CREATE TYPE app.with_view AS (v app.customer_view);
CREATE TABLE app.has_view (v app.customer_view, vs app.customer_view[]);
CREATE FUNCTION app.of_row(a app.customer) RETURNS text LANGUAGE sql AS $$SELECT 'x'$$;
CREATE FUNCTION app.of_hidden(a elsewhere.code, b elsewhere.number, c elsewhere.place) RETURNS elsewhere.pair LANGUAGE sql AS 'SELECT NULL::elsewhere.pair';
-- live app/routines/Arrays.java: State[]
CREATE FUNCTION app.arrays(a int[], b text[], c app.state[], d app.address[], e app.amount[], f app.customer[], g int[][]) RETURNS app.state[] LANGUAGE sql AS 'SELECT c';
CREATE FUNCTION app.types(
  a timestamp(3), b timestamptz, c interval, d numeric(4, 1), e bit, g bytea, h json, i uuid, j char(3), k xml, l time, n date, o float4, p "char", q name, r oid, s regclass, u inet, v money, w point,
  x int4range, y tsvector, z timetz[], aa int2vector, bb varbit(3), cc bpchar, dd interval year
) RETURNS jsonb LANGUAGE sql AS $$SELECT '{}'::jsonb$$;
CREATE TYPE app.language AS (a int);
CREATE TYPE app._odd AS ENUM ('a');
CREATE TYPE app.odd AS ENUM ('b');
CREATE FUNCTION app.returns_language(a app.odd[], b app._odd[]) RETURNS app.language LANGUAGE sql AS 'SELECT NULL::app.language';
CREATE FUNCTION app.returns_timestamp() RETURNS timestamp LANGUAGE sql AS 'SELECT NULL::timestamp';

-- Functions that return rows are routines and tables.
-- live app/tables/Rows.java: public Rows call(
-- live app/routines/Rows.java: extends AbstractRoutine
CREATE FUNCTION app.rows(a int) RETURNS TABLE (x int, y varchar(20), z numeric(5, 1), m app.state, d app.amount, ad app.address, arr int[], ts timestamptz, i interval, l time[]) LANGUAGE sql
  AS 'SELECT NULL::int, NULL::varchar, NULL::numeric, NULL::app.state, NULL::app.amount, NULL::app.address, NULL::int[], NULL::timestamptz, NULL::interval, NULL::time[] WHERE false';
CREATE FUNCTION app.rows_of_one_column(a int) RETURNS TABLE (q app.required) LANGUAGE sql AS 'SELECT 1::app.required';
-- live app/tables/Customers.java: extends TableImpl<CustomerRecord>
CREATE FUNCTION app.customers(a app.state) RETURNS SETOF app.customer LANGUAGE sql AS 'SELECT * FROM app.customer';
CREATE FUNCTION app.customer_views() RETURNS SETOF app.customer_view LANGUAGE sql AS 'SELECT * FROM app.customer_view';
CREATE FUNCTION app.customers_stored() RETURNS SETOF app.customer_stored LANGUAGE sql AS 'SELECT * FROM app.customer_stored';
-- live app/tables/Addresses.java: extends TableImpl<AddressRecord>
CREATE FUNCTION app.addresses() RETURNS SETOF app.address LANGUAGE sql AS 'SELECT NULL::app.address WHERE false';
CREATE FUNCTION app.places() RETURNS SETOF elsewhere.place LANGUAGE sql AS 'SELECT * FROM elsewhere.place';
CREATE FUNCTION app.place_views() RETURNS SETOF elsewhere.place_view LANGUAGE sql AS 'SELECT * FROM elsewhere.place_view';
CREATE FUNCTION app.pairs() RETURNS SETOF elsewhere.pair LANGUAGE sql AS 'SELECT NULL::elsewhere.pair';
CREATE FUNCTION app_reporting.customers() RETURNS SETOF app.customer LANGUAGE sql AS 'SELECT * FROM app.customer';
CREATE FUNCTION app_reporting.addresses() RETURNS SETOF app.address LANGUAGE sql AS 'SELECT NULL::app.address';
-- live app/tables/Scalars.java: SCALARS_ = createField(DSL.name("scalars")
CREATE FUNCTION app.scalars(n int DEFAULT 3) RETURNS SETOF bigint LANGUAGE sql AS 'SELECT 1::bigint';
CREATE FUNCTION app.numerics() RETURNS SETOF numeric LANGUAGE sql AS 'SELECT 1.0';
CREATE FUNCTION app.enums() RETURNS SETOF app.state LANGUAGE sql AS $$SELECT 'new'::app.state$$;
CREATE FUNCTION app.domains() RETURNS SETOF app.amount LANGUAGE sql AS 'SELECT 1::app.amount';
CREATE FUNCTION app.int_arrays() RETURNS SETOF int[] LANGUAGE sql AS $$SELECT '{1}'::int[]$$;
CREATE FUNCTION app.enum_arrays() RETURNS SETOF app.odd[] LANGUAGE sql AS 'SELECT NULL::app.odd[]';
CREATE FUNCTION app.vectors() RETURNS SETOF int2vector LANGUAGE sql AS $$SELECT '1 2'::int2vector$$;
CREATE FUNCTION app.timestamps() RETURNS SETOF timestamp LANGUAGE sql AS 'SELECT NULL::timestamp';
CREATE FUNCTION app.records(OUT a int, OUT b text) RETURNS SETOF record LANGUAGE sql AS $$SELECT 1, 'x'$$;
CREATE FUNCTION app.undefined_records() RETURNS SETOF record LANGUAGE sql AS $$SELECT 1, 'x'$$;
CREATE FUNCTION app.out_rows(OUT a int) RETURNS SETOF int LANGUAGE sql AS 'SELECT 1';
-- live app/tables/InoutRows.java: createField(DSL.name("inout_rows")
CREATE FUNCTION app.inout_rows(INOUT a int DEFAULT 4) RETURNS SETOF int LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION app.inout_records(INOUT a int, INOUT b text) RETURNS SETOF record LANGUAGE sql AS 'SELECT a, b';
CREATE FUNCTION app.inout_customers(INOUT c app.customer) RETURNS SETOF app.customer LANGUAGE sql AS 'SELECT c';

-- Names that a function shares.
-- live app/tables/Both.java: createField(DSL.name("a")
CREATE TABLE app.both (i int, j int);
CREATE FUNCTION app.both(x int) RETURNS TABLE (a int) LANGUAGE sql AS 'SELECT 1';
CREATE TABLE app.scalar_too (i int);
CREATE FUNCTION app.scalar_too() RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/routines/F234567890123456789012345678901234567890123456789012345678901ab.java: class
CREATE FUNCTION app.f234567890123456789012345678901234567890123456789012345678901ab(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.t234567890123456789012345678901234567890123456789012345678901ab(a int) RETURNS SETOF int LANGUAGE sql AS 'SELECT 1';

-- Overloads, which jOOQ numbers in the order in which they were created.
-- live app/routines/Over1.java: "a", SQLDataType.INTEGER
-- live app/routines/Over2.java: "a", SQLDataType.CLOB
-- live app/routines/Over3.java: "b", SQLDataType.INTEGER
-- live app/routines/Over4.java: DATE
CREATE FUNCTION app.over(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.over(a text) RETURNS text LANGUAGE sql AS 'SELECT ''a''';
CREATE FUNCTION app.over(a int, b int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE PROCEDURE app.over(a date) LANGUAGE sql AS 'SELECT 1';
CREATE AGGREGATE app.over(app.required) (SFUNC = numeric_add, STYPE = numeric);
CREATE FUNCTION app_reporting.over(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- Trigger functions are none of them.
-- live app/routines/Mixed1.java: "c", SQLDataType.LOCALDATE
-- live app/routines/Mixed2.java: "a", SQLDataType.INTEGER
CREATE FUNCTION app.mixed() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';
CREATE PROCEDURE app.mixed(c date) LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.mixed(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.mixed(b text) RETURNS SETOF text LANGUAGE sql AS 'SELECT b';
-- live app/routines/WithTrigger.java: class WithTrigger
CREATE FUNCTION app.with_trigger() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';
CREATE FUNCTION app.with_trigger(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.only_trigger() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';
-- jOOQ generates one table of these, the one whose parameters sort first.
-- live app/tables/OverRows.java: DSL.name("z")
CREATE FUNCTION app.over_rows(b text) RETURNS TABLE (y text) LANGUAGE sql AS 'SELECT b';
CREATE FUNCTION app.over_rows("A" int) RETURNS TABLE (x int) LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.over_rows(a_b date, c date) RETURNS TABLE (z date) LANGUAGE sql AS 'SELECT $1';
CREATE FUNCTION app.over_rows(ab date) RETURNS date LANGUAGE sql AS 'SELECT $1';

-- live app/routines/Run.java: setSQLUsable(false)
CREATE PROCEDURE app.run() LANGUAGE sql AS 'SELECT 1';
CREATE PROCEDURE app.run_inout(a int, INOUT b text) LANGUAGE sql AS 'SELECT ''x''';
CREATE PROCEDURE app.run_out(a int, OUT b text, OUT c int) LANGUAGE plpgsql AS 'BEGIN END';
CREATE PROCEDURE app.run_default(a int DEFAULT 3, VARIADIC v int[] DEFAULT '{}') LANGUAGE sql AS 'SELECT 1';
CREATE PROCEDURE app.run_over(a int) LANGUAGE sql AS 'SELECT 1';
CREATE PROCEDURE app.run_over(a text) LANGUAGE sql AS 'SELECT 1';

-- live app/Routines.java: AggregateFunction<Integer> total(
CREATE AGGREGATE app.total(int) (SFUNC = int4pl, STYPE = int, INITCOND = '0');
CREATE FUNCTION app.state_step(s int[], a app.state, b text) RETURNS int[] LANGUAGE sql AS 'SELECT s';
CREATE AGGREGATE app.states(a app.state, b text) (SFUNC = app.state_step, STYPE = int[]);
CREATE AGGREGATE app.average(numeric) (SFUNC = numeric_avg_accum, STYPE = internal, FINALFUNC = numeric_avg);
CREATE AGGREGATE app.row_count(*) (SFUNC = int8inc, STYPE = bigint, INITCOND = '0');
CREATE AGGREGATE app.ranked(VARIADIC "any" ORDER BY VARIADIC "any") (SFUNC = ordered_set_transition_multi, STYPE = internal, FINALFUNC = rank_final, FINALFUNC_EXTRA, HYPOTHETICAL);

-- Range types, of which jOOQ reads the functions that PostgreSQL creates with them.
-- live app/routines/Span1.java: class Span1
-- live app/routines/Spans3.java: class Spans3
-- live app/routines/Span3.java: "a"
CREATE TYPE app.span AS RANGE (SUBTYPE = float8, MULTIRANGE_TYPE_NAME = app.spans);
CREATE FUNCTION app.span(a text) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE TYPE app_reporting.ids AS RANGE (SUBTYPE = int8);
CREATE TYPE app.reported AS RANGE (SUBTYPE = app.required, MULTIRANGE_TYPE_NAME = app_reporting.reported_multi);
-- The functions of a multirange type are in the schema of the range type.
-- live app/routines/ReportedMulti1.java: class ReportedMulti1
-- live not app/Routines.java: hidden
CREATE TYPE elsewhere.hidden AS RANGE (SUBTYPE = int, MULTIRANGE_TYPE_NAME = app.hidden_multi);
CREATE TABLE app.with_range (span app.span, spans app.spans, spans_array app.span[], hidden elsewhere.hidden);
CREATE FUNCTION app.of_range(a app.span, b app.spans) RETURNS app.span LANGUAGE sql AS 'SELECT a';

-- Bodies that PostgreSQL prints, for the dump mode full.
SET check_function_bodies = off;
CREATE FUNCTION app.hostile_body(a app.state) RETURNS app.state LANGUAGE plpgsql SECURITY DEFINER SET search_path TO 'public', 'pg_temp' SET work_mem TO '4MB' COST 5 PARALLEL SAFE AS $b$ BEGIN
  EXECUTE $x$ SELECT ';' -- -- "unbalanced ' $x$; /* ; */ RETURN a; -- it's
CREATE TABLE x (a int);
ALTER TABLE x;
COMMENT ON TABLE x IS 'x';
-- @overload 7
<<<<<<< HEAD
=======
>>>>>>> other
  /*$body$*/
  $function$ $functionx$ $$
END; $b$;
RESET check_function_bodies;
CREATE FUNCTION app.crlf_body() RETURNS int LANGUAGE sql AS E'SELECT 1;\r\nSELECT ''$''\r\n::text IS NULL; SELECT 2';
CREATE FUNCTION app.atomic(a int, m app.state DEFAULT 'new', t text DEFAULT E'x)\n RETURNS text\n LANGUAGE y') RETURNS int LANGUAGE sql BEGIN ATOMIC
  SELECT 'a;
CREATE TABLE x;
-- @overload 7
<<<<<<< HEAD
END;
/*$body$*/ $$ /*$body1$*/ "'::text;
  SELECT CASE WHEN a > 1 THEN 2 ELSE 3 END;
END;
CREATE FUNCTION app.atomic_return(a int) RETURNS int LANGUAGE sql IMMUTABLE RETURN a + 1;
CREATE PROCEDURE app.atomic_procedure(a int) LANGUAGE sql BEGIN ATOMIC INSERT INTO app.both VALUES (1); DELETE FROM app.both WHERE i = 2; END;
CREATE PROCEDURE app.atomic_empty() LANGUAGE sql BEGIN ATOMIC END;
