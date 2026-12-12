-- Names of an extension's objects that do not read alike in every mode of the dump.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE EXTENSION tiny SCHEMA app;

-- live app/routines/TinyView.java: class TinyView
CREATE FUNCTION app.tiny_view(a int) RETURNS int LANGUAGE sql AS 'SELECT 1';
-- live app/tables/TinyNote.java: ENTRY
-- live not app/tables/TinyNote.java: of the extension
CREATE TABLE app.tiny_note (entry int PRIMARY KEY);
