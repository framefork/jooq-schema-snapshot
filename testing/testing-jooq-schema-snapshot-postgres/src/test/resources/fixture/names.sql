-- Names that need quotes, and comments that a careless reader would take for SQL.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
-- live app/App.java: it's the schema; -- really
COMMENT ON SCHEMA app IS 'it''s the schema; -- really';

-- live app/tables/MixedTable.java: QUO_22TE = createField(DSL.name("quo\"te")
-- live app/tables/MixedTable.java: and a carriage return
-- live app/tables/MixedTable.java: "C:\\path"
CREATE TABLE app."Mixed Table" ("Mixed Column" int PRIMARY KEY, "with space" text, "quo""te" int, "class" int, "ünïcode" int);
COMMENT ON TABLE app."Mixed Table" IS E'mixed "comment" with \\ and */ and ž\nand a second line;\n\n-- @constraint and a third\r\nand a carriage return';
COMMENT ON COLUMN app."Mixed Table"."Mixed Column" IS 'a column; with -- $$dollars$$ '' and "quotes"';
COMMENT ON COLUMN app."Mixed Table"."quo""te" IS E'C:\\path';

-- live app/tables/Hostile.java: A_3bB = createField(DSL.name("a;b"), SQLDataType.INTEGER.defaultValue(
-- live app/tables/Hostile.java: DSL.raw("'x;y--z'::text")
-- live app/Keys.java: DSL.name("references x("), new TableField[] { Hostile.HOSTILE.ORDER, Hostile.HOSTILE.A_22Q }
-- live app/tables/Hostile.java: "line1\nline2; -- x"
CREATE TABLE app.hostile (
  id int PRIMARY KEY,
  "a;b" int DEFAULT 3,
  "a""q" text DEFAULT 'x;y--z',
  "c,d" text,
  "(" int,
  "default" int,
  "not" int NOT NULL,
  "constraint" int,
  "generated" int,
  "collate" text,
  defaulted text DEFAULT 'x',
  period int,
  time time,
  "primary" int,
  type text,
  "order" int REFERENCES app."Mixed Table",
  "it's" int,
  CONSTRAINT "a;b" CHECK ("a;b" > 0),
  CONSTRAINT "check ( me" UNIQUE (period, "c,d"),
  CONSTRAINT "references x(" UNIQUE ("order", "a""q")
);
-- live app/Keys.java: TABLE__TO_HOSTILE =
CREATE TABLE app."table" (a text, b text, c text, d int, CONSTRAINT "to hostile" FOREIGN KEY (d, a) REFERENCES app.hostile (period, "c,d"));
-- live app/Indexes.java: { Hostile.HOSTILE.A_3bB.desc(), Hostile.HOSTILE.C_2cD }
CREATE INDEX "select" ON app.hostile ("a;b" DESC, "c,d");
CREATE TABLE app."schema.with.dots" (id int);
CREATE TABLE app."UPPER" (id int);
CREATE TABLE app.upper (id int, x1 int);
CREATE TABLE app."$dollar$" ("$1" int, a$b int);
COMMENT ON TABLE app.hostile IS 'has; semi -- dash ''quote'' "dq" \ back';
COMMENT ON COLUMN app.hostile."a;b" IS E'line1\nline2; -- x';

-- live app/tables/MixedView.java: FROM app."Mixed Table"
-- live app/tables/HostileView.java: DSL.name("a\"q")
-- live app/tables/HostileView.java: <> '";'
-- live app/Indexes.java: DSL.name("stored; index"), Mixed_3bStored.
CREATE VIEW app."Mixed View" AS SELECT * FROM app."Mixed Table";
CREATE VIEW app.hostile_view AS SELECT * FROM app.hostile WHERE "a""q" <> '";' AND "it's" > 0;
CREATE MATERIALIZED VIEW app."Mixed; Stored" AS SELECT * FROM app.hostile;
CREATE INDEX "stored; index" ON app."Mixed; Stored" ("a;b", "it's");
