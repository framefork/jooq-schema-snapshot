-- Indexes, and the ones jOOQ leaves out.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;

CREATE TABLE app.indexed (a int, b text, c int, "Mixed C" int, "order" int, lower text, d timestamp, tags text[]);
-- live app/Indexes.java: PARTIAL =
CREATE INDEX partial ON app.indexed (a) WHERE c > 0;
-- live not app/Indexes.java: INCLUDED =
CREATE INDEX included ON app.indexed (a) INCLUDE (b);
CREATE UNIQUE INDEX unique_pair ON app.indexed (a, c);
CREATE UNIQUE INDEX unique_null ON app.indexed (c) NULLS NOT DISTINCT;
-- live app/Indexes.java: { Indexed.INDEXED.A.desc(), Indexed.INDEXED.C, Indexed.INDEXED.B.desc() }
CREATE INDEX ordered ON app.indexed (a DESC NULLS LAST, c ASC NULLS FIRST, b DESC);
-- live app/Indexes.java: COLLATED =
CREATE INDEX collated ON app.indexed (b COLLATE "C" DESC NULLS LAST, c);
-- live app/Indexes.java: OPERATOR_CLASS =
CREATE INDEX operator_class ON app.indexed (b text_pattern_ops, a);
CREATE INDEX operator_class_parameters ON app.indexed USING gist (to_tsvector('simple', b) tsvector_ops (siglen = 100));
CREATE INDEX gin ON app.indexed USING gin (tags);
-- live app/Indexes.java: { Indexed.INDEXED.MIXED_C, Indexed.INDEXED.ORDER }
CREATE INDEX mixed_names ON app.indexed ("Mixed C", "order");
CREATE INDEX hashed ON app.indexed USING hash (a);
CREATE INDEX block_range ON app.indexed USING brin (a);
-- live app/Indexes.java: QUOTED_INDEX =
CREATE INDEX "Quoted Index" ON app.indexed (a, b);
COMMENT ON INDEX app.partial IS 'jOOQ reads no comment of an index';

-- Over an expression. jOOQ takes a column's name for the name that its parser gives the expression.
-- live not app/Indexes.java: EXPRESSION =
CREATE INDEX expression ON app.indexed ((a + 1), b);
CREATE UNIQUE INDEX unique_expression ON app.indexed ((a + c));
CREATE INDEX expression_upper ON app.indexed (upper(b));
CREATE INDEX expression_truncated ON app.indexed (date_trunc('day', d) DESC, a);
-- live app/Indexes.java: EXPRESSION_NAMED_LIKE_COLUMN = Internal.createIndex(DSL.name("expression_named_like_column"), Indexed.INDEXED, new OrderField[] { Indexed.INDEXED.LOWER.desc(), Indexed.INDEXED.A }
CREATE INDEX expression_named_like_column ON app.indexed (lower(b) text_pattern_ops DESC, a);
-- Live jOOQ takes none of these for a column.
-- live not app/Indexes.java: EXPRESSION_CAST
-- live not app/Indexes.java: EXPRESSION_CASE
-- live not app/Indexes.java: EXPRESSION_COALESCE
CREATE INDEX expression_cast ON app.indexed ((a::text));
CREATE INDEX expression_coalesce ON app.indexed (coalesce(a, c));
CREATE INDEX expression_case ON app.indexed ((CASE WHEN a > 0 THEN b END) COLLATE "C");

-- An index with the name of a constraint of another table in the schema.
CREATE TABLE app.one (id int PRIMARY KEY, x int CONSTRAINT same_name CHECK (x > 0), y int CONSTRAINT same_unique UNIQUE, z int CONSTRAINT same_foreign REFERENCES app.one, r int4range, CONSTRAINT same_exclude EXCLUDE USING gist (r WITH &&));
CREATE TABLE app.two (id int);
-- live not app/Indexes.java: SAME_NAME
-- live not app/Indexes.java: SAME_FOREIGN
-- live app/Indexes.java: OTHER_NAME =
-- live app_reporting/Indexes.java: SAME_NAME =
-- live app_reporting/Indexes.java: SAME_UNIQUE =
-- live app_reporting/Indexes.java: SAME_EXCLUDE =
CREATE INDEX same_name ON app.two (id);
CREATE INDEX same_foreign ON app.two (id);
CREATE INDEX other_name ON app.two (id);
CREATE TABLE app_reporting.two (id int);
CREATE INDEX same_name ON app_reporting.two (id);
CREATE INDEX same_unique ON app_reporting.two (id);
CREATE INDEX same_exclude ON app_reporting.two (id DESC);
