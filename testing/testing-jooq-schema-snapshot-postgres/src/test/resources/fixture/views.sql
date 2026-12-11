-- Views and materialized views.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA elsewhere;

CREATE TYPE app.state AS ENUM ('new', 'paid');
CREATE DOMAIN app.code AS varchar(9) NOT NULL;
CREATE DOMAIN elsewhere.amount AS numeric(7, 3) NOT NULL;
CREATE TABLE elsewhere.hidden (id int, amount elsewhere.amount);
CREATE TABLE app.customer (
  id int PRIMARY KEY, name varchar(20) NOT NULL DEFAULT 'x', total numeric(8, 2), at timestamptz(3), tags text[][], state app.state DEFAULT 'new', code app.code, wait interval day to second(2)
);

-- live app/tables/Plain.java: CREATE VIEW "plain" AS  SELECT id,
-- live app/tables/Plain.java: DSL.name("wait"), SQLDataType.INTERVALDAYTOSECOND
-- live app/tables/Plain.java: DSL.name("code"), Domains.CODE.getDataType().nullable(false)
CREATE VIEW app.plain AS SELECT * FROM app.customer;
-- live app/tables/Renamed.java: DSL.name("it's; -- x")
CREATE VIEW app.renamed (a, "B c", "quo""te", "it's; -- x") AS SELECT id, name, total, state FROM app.customer;
-- live app/tables/Literals.java: 'back\\slash ''quote''
-- live app/tables/Literals.java: '/* body not dumped */'::text AS c
CREATE VIEW app.literals AS SELECT 'it''s; -- "x" $$ /* y */'::text AS a, E'back\\slash ''quote''\nline'::text AS b, '/* body not dumped */' AS c, 'AS
' AS "AS", NULL AS d, 1 AS e, 2.5 AS f, array[array[1]] AS g, '{"a": [1, 2]}'::jsonb -> 'a' AS h, "quoted'name".x AS i FROM (SELECT 1 AS x) AS "quoted'name";
-- live app/tables/Computed.java: DSL.name("average"), SQLDataType.NUMERIC(8, 3)
CREATE VIEW app.computed AS SELECT state, count(*) AS many, sum(total) AS total, avg(total)::numeric(8, 3) AS average, max(at) AS latest, array_agg(name) AS names, count(*) OVER () AS windowed FROM app.customer GROUP BY state;
-- live app/tables/Recursive.java: WITH RECURSIVE r(n)
CREATE VIEW app.recursive AS WITH RECURSIVE r(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM r WHERE n < 5) SELECT n, (n > 2) AS large FROM r;
-- live app/tables/United.java: CREATE VIEW "united" AS ( SELECT
CREATE VIEW app.united AS (SELECT id FROM app.customer ORDER BY id LIMIT 1) UNION ALL SELECT 2;
-- live app/tables/Valued.java: VALUES (1
CREATE VIEW app.valued (x, y) AS VALUES (1, 'a'), (2, 'b');
CREATE VIEW app.options WITH (security_invoker, security_barrier) AS SELECT id FROM app.customer WHERE id > 1 WITH LOCAL CHECK OPTION;
-- live app/Tables.java: WITHOUT_COLUMNS
CREATE VIEW app.without_columns AS SELECT FROM app.customer;
CREATE VIEW app.a_view_over_a_view AS SELECT * FROM app.plain;
-- live app_reporting/tables/OverOtherSchema.java: DSL.name("amount"), SQLDataType.NUMERIC(7, 3).nullable(false)
CREATE VIEW app_reporting.over_other_schema AS SELECT p.*, h.amount FROM app.plain p JOIN elsewhere.hidden h USING (id);
CREATE VIEW app_reporting.plain AS SELECT 1::smallint AS other;
-- live app/tables/View_3b_27x_27_22y_22.java: CREATE VIEW "View; 'x' "y"" AS
CREATE VIEW app."View; 'x' ""y""" AS SELECT id AS "select", name AS "with space" FROM app.customer;
-- What a careless reader would take for a comment, a statement or the mark of a merge.
-- live app/tables/Operators.java: @-@
CREATE VIEW app.operators AS SELECT @-@ '[(0,0),(1,1)]'::lseg AS a, '((0,0),(1,1))'::box <<| '((2,2),(3,3))'::box AS b, |/ 25.0 AS c, - (- id) AS d, id - -1 AS e, name !~~* 'x' AS f, '{}'::jsonb #>> '{a}' AS g,
  1 / id AS h, 'CREATE VIEW
CREATE VIEW x AS
COMMENT ON y
=======
' AS i, id <> - id AS j, 2 * - 3 * id AS k FROM app.customer;
CREATE VIEW app.united_more AS SELECT id AS create_, name AS comment FROM app.customer EXCEPT SELECT 1, 'x' INTERSECT (SELECT 2, 'y' UNION SELECT 3, 'z') ORDER BY 1;
CREATE VIEW app.aliases AS SELECT alter.id AS alter, comment.name AS comment FROM app.customer alter JOIN app.customer comment ON comment.id = alter.id JOIN app.customer view ON view.id = comment.id;
CREATE VIEW app.nested AS WITH a AS MATERIALIZED (SELECT id FROM app.customer), b AS (VALUES (1), (2)) SELECT CASE WHEN id > 1 THEN CASE WHEN id > 2 THEN CASE WHEN id > 3 THEN CASE WHEN id > 4 THEN
  CASE WHEN id > 5 THEN CASE WHEN EXISTS (SELECT 1 FROM (SELECT id FROM (SELECT id FROM (SELECT id FROM b x(id) UNION SELECT 3) c UNION ALL SELECT 4) d) e) THEN 1 ELSE 2 END END END END END END AS deep FROM a;

-- A default of a view's column. The last one hides a sequence, as one of a table does.
-- live app/tables/Defaults.java: DSL.raw("\nCASE\n    WHEN
-- live app/tables/Defaults.java: SQLDataType.INTEGER.generatedByDefaultAsIdentity()
-- live app/tables/Defaults.java: DSL.raw("'paid'::app.state")
-- live not app/App.java: DEFAULTS_ID_SEQ
CREATE VIEW app.defaults AS SELECT id, name, total, state FROM app.customer;
ALTER VIEW app.defaults ALTER COLUMN name SET DEFAULT CASE WHEN current_user = 'x' THEN 'a' ELSE 'it''s; b' END;
ALTER VIEW app.defaults ALTER COLUMN state SET DEFAULT 'paid';
CREATE SEQUENCE app.defaults_id_seq;
ALTER VIEW app.defaults ALTER COLUMN id SET DEFAULT nextval('app.defaults_id_seq');

-- A view's row as a type, also of arrays, for which PostgreSQL has no _<type> left.
CREATE TYPE app._rows AS ENUM ('x');
-- live app_reporting/tables/OfRows.java: DSL.name("one"), Rows.ROWS.getDataType()
-- live app_reporting/tables/OfRows.java: DefaultDataType.getDefaultDataType("\"app\".\"rows_1\"").array()
CREATE VIEW app.rows AS SELECT id, name FROM app.customer;
CREATE DOMAIN app.over_rows AS app.rows;
CREATE TYPE app.of_rows AS (one app.rows, several app.rows[], domain app.over_rows);
CREATE TABLE app_reporting.of_rows (one app.rows, several app.rows[], domain app.over_rows, composite app.of_rows, plain app.plain);
CREATE VIEW app_reporting.over_rows AS SELECT * FROM app_reporting.of_rows;
CREATE MATERIALIZED VIEW app_reporting.stored_rows AS SELECT * FROM app_reporting.of_rows;
CREATE TABLE app_reporting.of_stored_rows (one app_reporting.stored_rows);

-- live app/tables/Stored.java: TableOptions.materializedView()
-- live app/tables/Stored.java: DSL.name("wait"), SQLDataType.INTERVAL,
-- live app/tables/Stored.java: DSL.name("code"), SQLDataType.VARCHAR(9).nullable(false)
-- live app/tables/Stored.java: DSL.name("at"), SQLDataType.TIMESTAMPWITHTIMEZONE,
CREATE MATERIALIZED VIEW app.stored AS SELECT * FROM app.customer;
-- live app/Indexes.java: { Stored.STORED.NAME.desc(), Stored.STORED.ID }
-- live app/Indexes.java: STORED_ID = Internal.createIndex(DSL.name("stored_id"), Stored.STORED, new OrderField[] { Stored.STORED.ID }, true)
-- live not app/Indexes.java: STORED_EXPRESSION
CREATE INDEX stored_name ON app.stored (name DESC, id);
CREATE UNIQUE INDEX stored_id ON app.stored (id);
CREATE INDEX stored_expression ON app.stored (upper(name));
CREATE MATERIALIZED VIEW app_reporting.stored_twice AS SELECT s.id, s.at, p.state FROM app.stored s JOIN app.plain p USING (id) WITH NO DATA;
CREATE VIEW app.over_stored AS SELECT * FROM app.stored;

-- live app/tables/Plain.java: DSL.comment("it's; a view")
-- live app/tables/Plain.java: "a column of a view"
-- live app/tables/Stored.java: DSL.comment("a materialized view")
-- live app/tables/Stored.java: "a column of a materialized view"
COMMENT ON VIEW app.plain IS 'it''s; a view';
COMMENT ON COLUMN app.plain.name IS 'a column of a view';
COMMENT ON MATERIALIZED VIEW app.stored IS 'a materialized view';
COMMENT ON COLUMN app.stored.state IS 'a column of a materialized view';
