-- What extensions own, and what has the name of it or uses it.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA elsewhere;
CREATE EXTENSION tiny SCHEMA app;
CREATE EXTENSION pg_trgm SCHEMA app;
-- It comments its base type, and has functions of that name.
CREATE EXTENSION cube SCHEMA app;
CREATE EXTENSION hstore SCHEMA app;
CREATE EXTENSION citext SCHEMA elsewhere;

-- Names that an extension has too. The overloads of the extension count.
-- live app/routines/Similarity2.java: class Similarity2
-- live not app/Routines.java: Similarity1
-- live not app/Routines.java: showTrgm
CREATE FUNCTION app.similarity(a int, b int) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/routines/TinyCall2.java: class TinyCall2
-- live not app/routines/TinyCall2.java: of the extension
CREATE FUNCTION app.tiny_call(a text) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- A trigger function is no overload.
-- live app/routines/TinyTouch.java: class TinyTouch
CREATE FUNCTION app.tiny_touch(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- The extension's function is first.
-- live app/tables/TinyRows.java: LocalDate
-- live app/routines/TinyRows3.java: class TinyRows3
CREATE FUNCTION app.tiny_rows(z date) RETURNS SETOF date LANGUAGE sql AS 'SELECT z';
CREATE FUNCTION app.tiny_rows(zz text) RETURNS SETOF text LANGUAGE sql AS 'SELECT zz';
-- live app/tables/Each.java: DSL.name("each")
CREATE FUNCTION app.each(z int) RETURNS SETOF int LANGUAGE sql AS 'SELECT 1';
-- live app/tables/TinyAsTable.java: ENTRY
CREATE TABLE app.tiny_as_table (entry int PRIMARY KEY);
-- live app/tables/Svals.java: ENTRY
CREATE TABLE app.svals (entry int PRIMARY KEY);
CREATE TABLE app_reporting.tiny_table (id int PRIMARY KEY);
CREATE TYPE app_reporting.tiny_state AS ENUM ('x');

-- Uses. A column of an enum that jOOQ does not generate has a type it does not know, one of a domain has its base type.
-- live not app/Tables.java: TINY_TABLE
-- live app/tables/Uses.java: SQLDataType.NUMERIC(7, 2).nullable(false)
-- live app/tables/Uses.java: DefaultDataType.getDefaultDataType("\"app\".\"tiny_state\"")
-- live not app/Keys.java: USES_OWNER_FKEY
CREATE TABLE app.uses (
  id int PRIMARY KEY, owner int REFERENCES app.tiny_table (id), state app.tiny_state DEFAULT 'a', states app.tiny_state[], amount app.tiny_amount, over app.tiny_over, list app.tiny_list,
  amounts app.tiny_amount[], pair app.tiny_pair, pairs app.tiny_pair[], span app.tiny_span, attrs app.hstore, email elsewhere.citext NOT NULL UNIQUE, emails elsewhere.citext[],
  entry app.tiny_table, n int DEFAULT nextval('app.tiny_seq'), name text
);
CREATE INDEX uses_name ON app.uses USING gin (name app.gin_trgm_ops);
CREATE TABLE app.child (more int) INHERITS (app.tiny_table);
CREATE DOMAIN app.own AS app.tiny_amount CHECK (VALUE < 9);
CREATE TYPE app.pair AS (a app.tiny_state, b app.tiny_amount, c app.tiny_pair, d app.hstore);
CREATE VIEW app.of_uses AS SELECT *, app.similarity(name, 'x') AS s FROM app.uses;
CREATE MATERIALIZED VIEW app.stored_uses AS SELECT * FROM app.uses;
CREATE FUNCTION app.takes(a app.tiny_state, b app.tiny_amount, c app.tiny_pair, d app.tiny_table, e app.hstore, f app.tiny_view) RETURNS app.tiny_amount LANGUAGE sql AS 'SELECT b';
CREATE FUNCTION app.row_types() RETURNS SETOF app.tiny_rowtype LANGUAGE sql AS 'SELECT * FROM app.tiny_rowtype';
CREATE FUNCTION app.row_views() RETURNS SETOF app.tiny_view LANGUAGE sql AS 'SELECT * FROM app.tiny_view';
CREATE FUNCTION app.row_pairs() RETURNS SETOF app.tiny_pair LANGUAGE sql AS 'SELECT NULL::app.tiny_pair';
CREATE FUNCTION app.row_states() RETURNS SETOF app.tiny_state LANGUAGE sql AS $$SELECT 'a'::app.tiny_state$$;
