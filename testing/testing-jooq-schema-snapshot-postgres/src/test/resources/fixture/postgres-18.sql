-- What PostgreSQL 17 does not have.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA extensions;
CREATE EXTENSION btree_gist SCHEMA extensions;

CREATE TABLE app.customer (id int PRIMARY KEY);
-- live app/tables/NotEnforced.java: "((total < 11)) NOT ENFORCED", true
-- live app/Keys.java: NOT_ENFORCED__NOT_ENFORCED_CUSTOMER =
CREATE TABLE app.not_enforced (
  total int CONSTRAINT not_enforced_total CHECK (total < 11) NOT ENFORCED,
  customer_id int CONSTRAINT not_enforced_customer REFERENCES app.customer NOT ENFORCED
);
-- live app/tables/Virtual.java: DSL.name("c"), SQLDataType.CLOB
CREATE TABLE app.virtual (
  a int,
  b int GENERATED ALWAYS AS (a + 1) VIRTUAL,
  c text GENERATED ALWAYS AS ('x' || a::text) VIRTUAL,
  d int GENERATED ALWAYS AS (a + 2)
);
-- live app/tables/Uuids.java: DSL.raw("uuidv7()")
CREATE TABLE app.uuids (id uuid PRIMARY KEY DEFAULT uuidv7());

-- live app/Keys.java: TEMPORAL_PK = Internal.createUniqueKey(Temporal.TEMPORAL, DSL.name("temporal_pk"), new TableField[] { Temporal.TEMPORAL.ID, Temporal.TEMPORAL.VALID }
-- live app/Keys.java: TEMPORAL_USER__TEMPORAL_FK =
CREATE TABLE app.temporal (
  id int,
  valid tstzrange,
  name text,
  CONSTRAINT temporal_pk PRIMARY KEY (id, valid WITHOUT OVERLAPS),
  CONSTRAINT temporal_name UNIQUE (name, valid WITHOUT OVERLAPS)
);
CREATE TABLE app.temporal_user (
  id int,
  valid tstzrange,
  temporal_id int,
  CONSTRAINT temporal_fk FOREIGN KEY (temporal_id, PERIOD valid) REFERENCES app.temporal (id, PERIOD valid)
);

-- The word of the syntax as a column's name.
-- live app/Keys.java: DSL.name("period_key_pk"), new TableField[] { PeriodKey.PERIOD_KEY.ID, PeriodKey.PERIOD_KEY.PERIOD }
-- live app/Keys.java: new TableField[] { PeriodUser.PERIOD_USER.KEY_ID, PeriodUser.PERIOD_USER.PERIOD }, Keys.PERIOD_KEY_PK, new TableField[] { PeriodKey.PERIOD_KEY.ID, PeriodKey.PERIOD_KEY.PERIOD }
CREATE TABLE app.period_key (id int, period tstzrange, CONSTRAINT period_key_pk PRIMARY KEY (id, period WITHOUT OVERLAPS));
CREATE TABLE app.period_user (key_id int, period tstzrange, CONSTRAINT period_user_fk FOREIGN KEY (key_id, PERIOD period) REFERENCES app.period_key (id, PERIOD period));

-- live app/tables/NotNullConstraints.java: DSL.name("d"), SQLDataType.INTEGER.nullable(false)
CREATE TABLE app.not_null_constraints (a int CONSTRAINT a_not_null NOT NULL, b int CONSTRAINT b_not_null NOT NULL NO INHERIT, c int, d int, CONSTRAINT c_not_null NOT NULL c);
ALTER TABLE app.not_null_constraints ADD CONSTRAINT d_not_null NOT NULL d NOT VALID;
