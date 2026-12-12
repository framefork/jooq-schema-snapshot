-- schemas: public, app
-- Routines whose types are on the search path, which PostgreSQL prints without their schema.
CREATE SCHEMA app;
CREATE TYPE public.mood AS ENUM ('a');
CREATE TYPE public.pair AS (a int, m public.mood);
CREATE TABLE public.thing (id serial PRIMARY KEY, m public.mood);
-- live public_/routines/Atomic.java: DSL.raw("'a'::mood")
CREATE FUNCTION public.atomic(a int, m public.mood DEFAULT 'a') RETURNS int LANGUAGE sql BEGIN ATOMIC SELECT 1; SELECT CASE WHEN a > 1 THEN 2 ELSE 3 END; END;
-- live app/routines/Body.java: public_.enums.Mood
CREATE FUNCTION app.body(a public.mood, b public.pair, e public.thing) RETURNS public.mood LANGUAGE plpgsql AS 'BEGIN RETURN a; END';
CREATE FUNCTION app.things() RETURNS SETOF public.thing LANGUAGE sql SECURITY DEFINER ROWS 7 AS 'SELECT * FROM thing';
CREATE FUNCTION app.tab(a public.mood) RETURNS TABLE (m public.mood) LANGUAGE sql AS 'SELECT a';
CREATE FUNCTION public."quote"("we""ird" int DEFAULT 1, b text DEFAULT $$x;'y$$) RETURNS text LANGUAGE sql AS $function$ SELECT 'q'; $function$;
CREATE FUNCTION public.over_rows(b public.mood) RETURNS SETOF int LANGUAGE sql AS 'SELECT 1';
CREATE FUNCTION public.over_rows(a public.pair) RETURNS SETOF text LANGUAGE sql AS 'SELECT 1::text';
