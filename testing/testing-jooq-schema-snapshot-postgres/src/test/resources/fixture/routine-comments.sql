-- Comments of routines. jOOQ finds the object of a comment by its name only.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;

-- live app/routines/Plain.java: it's a
CREATE FUNCTION app.plain(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.plain(int) IS E'it''s a\ncomment; -- x';
-- live app/routines/Over1.java: the second one
CREATE FUNCTION app.over(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.over(VARIADIC a text[]) RETURNS text LANGUAGE sql AS 'SELECT ''a''';
COMMENT ON FUNCTION app.over(int) IS 'the first one';
COMMENT ON FUNCTION app.over(text[]) IS 'the second one';
-- The order of bytes is another one than Java's here.
CREATE FUNCTION app.over_text(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION app.over_text(a text) RETURNS int LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.over_text(int) IS U&'\FF5E';
COMMENT ON FUNCTION app.over_text(text) IS U&'\+01F600';
CREATE FUNCTION app.rows(a int) RETURNS TABLE (x int) LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.rows(int) IS 'the rows';
CREATE PROCEDURE app.run(a int, INOUT b text, OUT c int) LANGUAGE plpgsql AS 'BEGIN END';
COMMENT ON PROCEDURE app.run(int, text) IS 'the procedure';
CREATE AGGREGATE app.total(int) (SFUNC = int4pl, STYPE = int);
COMMENT ON AGGREGATE app.total(int) IS 'the aggregate';
CREATE AGGREGATE app.row_count(*) (SFUNC = int8inc, STYPE = bigint, INITCOND = '0');
COMMENT ON AGGREGATE app.row_count(*) IS 'the count';
-- live app/tables/SameName.java: of the table
-- live app/tables/NoComment.java: of the other function
-- live app/Sequences.java: of the trigger function
CREATE TABLE app.same_name (id int);
COMMENT ON TABLE app.same_name IS 'of the table';
CREATE FUNCTION app.same_name() RETURNS int LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.same_name() IS 'of the function';
CREATE TABLE app.no_comment (id int);
CREATE FUNCTION app.no_comment() RETURNS int LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.no_comment() IS 'of the other function';
CREATE SEQUENCE app.touch;
CREATE FUNCTION app.touch() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NEW; END';
COMMENT ON FUNCTION app.touch() IS 'of the trigger function';
-- live app/Sequences.java: of the sequence
CREATE SEQUENCE app.numbers;
COMMENT ON SEQUENCE app.numbers IS 'of the sequence';
CREATE TYPE app.numbers AS ENUM ('a');
COMMENT ON TYPE app.numbers IS 'of the enum';
-- live app/routines/Pair.java: of the type, not the function
CREATE TYPE app.pair AS (a int);
CREATE FUNCTION app.pair() RETURNS int LANGUAGE sql AS 'SELECT 1';
COMMENT ON FUNCTION app.pair() IS 'of the function, not the type';
COMMENT ON TYPE app.pair IS 'of the type, not the function';
-- live app/routines/Span1.java: the range type
CREATE TYPE app.span AS RANGE (SUBTYPE = float8);
COMMENT ON TYPE app.span IS 'the range type';
