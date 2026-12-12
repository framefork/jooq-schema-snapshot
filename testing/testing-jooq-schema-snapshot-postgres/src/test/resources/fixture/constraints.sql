-- Primary keys, unique constraints, foreign keys and checks, with the names that PostgreSQL lets several tables share.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA elsewhere;

CREATE TABLE app.customer (
  id int PRIMARY KEY,
  region int,
  code int,
  CONSTRAINT customer_region_code UNIQUE (region, code)
);

-- Two tables of one schema and one of another with a foreign key and a check of the same names.
-- live app/Keys.java: ORDERS__FK_CUSTOMER =
-- live app/tables/Orders.java: Internal.createCheck(this, DSL.name("positive"), "((total > 1))"
CREATE TABLE app.orders (
  id int PRIMARY KEY,
  customer_id int CONSTRAINT fk_customer REFERENCES app.customer ON DELETE CASCADE,
  total int CONSTRAINT positive CHECK (total > 1)
);
-- live app/Keys.java: INVOICE__FK_CUSTOMER =
-- live app/Keys.java: new TableField[] { Invoice.INVOICE.CUSTOMER_CODE, Invoice.INVOICE.CUSTOMER_REGION }, Keys.CUSTOMER_REGION_CODE, new TableField[] { Customer.CUSTOMER.CODE, Customer.CUSTOMER.REGION }, true, ForeignKeyRule.NO_ACTION, ForeignKeyRule.NO_ACTION
-- live app/tables/Invoice.java: Internal.createCheck(this, DSL.name("positive"), "((total > 2))"
CREATE TABLE app.invoice (
  id int PRIMARY KEY,
  customer_id int CONSTRAINT fk_customer REFERENCES app.customer ON UPDATE SET NULL,
  customer_code int,
  customer_region int,
  total int CONSTRAINT positive CHECK (total > 2),
  -- The columns in another order than in the key.
  CONSTRAINT fk_code_region FOREIGN KEY (customer_code, customer_region) REFERENCES app.customer (code, region)
);
-- live app_reporting/Keys.java: VISIT__FK_CUSTOMER =
-- live app_reporting/Keys.java: VISIT__VISIT_PREVIOUS_FKEY =
-- live app_reporting/tables/Visit.java: Internal.createCheck(this, DSL.name("positive"), "((total > 3))"
-- The name of the table and of the key that the foreign key below references in the other schema.
CREATE TABLE app_reporting.customer (id int PRIMARY KEY);
CREATE TABLE app_reporting.visit (
  id int PRIMARY KEY,
  customer_id int CONSTRAINT fk_customer REFERENCES app.customer,
  previous int REFERENCES app_reporting.visit,
  total int CONSTRAINT positive CHECK (total > 3)
);

-- Three columns in an order that is not its own inverse.
-- live app/Keys.java: new TableField[] { CycleUser.CYCLE_USER.X, CycleUser.CYCLE_USER.Y, CycleUser.CYCLE_USER.Z }, Keys.CYCLE_KEY, new TableField[] { Cycle.CYCLE.B, Cycle.CYCLE.C, Cycle.CYCLE.A }
CREATE TABLE app.cycle (a int, b int, c int, CONSTRAINT cycle_key UNIQUE (a, b, c));
CREATE TABLE app.cycle_user (x int, y int, z int, CONSTRAINT cycle_user_fk FOREIGN KEY (x, y, z) REFERENCES app.cycle (b, c, a));

-- A column that is there twice.
-- live app/Keys.java: new TableField[] { RepeatedUser.REPEATED_USER.A, RepeatedUser.REPEATED_USER.A }, Keys.REPEATED_KEY
CREATE TABLE app.repeated (x int, y int, CONSTRAINT repeated_key UNIQUE (x, y) INCLUDE (y, y));
CREATE TABLE app.repeated_user (a int, CONSTRAINT repeated_user_fk FOREIGN KEY (a, a) REFERENCES app.repeated (x, y));

-- A unique constraint and a check of the same names as a primary key and a foreign key of other tables.
-- live app/Keys.java: UniqueKey<NoteRecord> FK_CODE_REGION
-- live app/tables/Note.java: "((body <> 'me'::text))"
-- live app/tables/Note.java: "((id < 10)) NOT VALID"
CREATE TABLE app.note (
  id int CONSTRAINT fk_code_region UNIQUE,
  body text CONSTRAINT orders_pkey_check CHECK (body <> 'CHECK me'),
  CONSTRAINT note_pair CHECK (id > 0 AND body <> ')' OR id IS NULL)
);
ALTER TABLE app.note ADD CONSTRAINT note_not_valid CHECK (id < 10) NOT VALID;

-- jOOQ reads no foreign key to a unique index, nor to a table in a schema that is not generated.
CREATE TABLE app.slug (slug text NOT NULL);
CREATE UNIQUE INDEX slug_unique ON app.slug (slug);
CREATE TABLE elsewhere.customer (id int PRIMARY KEY);
-- live app/tables/Unread.java: CUSTOMER_ID
-- live not app/Keys.java: FK_UNIQUE_INDEX
-- live not app/Keys.java: FK_ELSEWHERE
CREATE TABLE app.unread (
  slug text CONSTRAINT fk_unique_index REFERENCES app.slug (slug),
  customer_id int CONSTRAINT fk_elsewhere REFERENCES elsewhere.customer
);

-- live app/Keys.java: OPTIONS_DEFERRED =
-- live app/Keys.java: OPTIONS_NULLS =
-- live app/Keys.java: DSL.name("options_included"), new TableField[] { Options.OPTIONS.SEVERAL }
-- live app/tables/Options.java: "((several > 0)) NO INHERIT"
-- live app/tables/Options.java: DSL.name("Options Mixed, (Case)")
CREATE TABLE app.options (
  id int PRIMARY KEY DEFERRABLE,
  deferred int,
  one_null int,
  several int,
  more int,
  ranges int4range,
  CONSTRAINT options_deferred UNIQUE (deferred) DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT options_nulls UNIQUE NULLS NOT DISTINCT (one_null),
  CONSTRAINT options_included UNIQUE (several) INCLUDE (more),
  CONSTRAINT options_exclude EXCLUDE USING gist (ranges WITH &&),
  CONSTRAINT options_no_inherit CHECK (several > 0) NO INHERIT,
  CONSTRAINT "Options Mixed, (Case)" CHECK (more > 0)
);
-- live app/Keys.java: OPTIONS_USER__FK_NOT_VALID =
-- live app/Keys.java: ForeignKeyRule.SET_NULL, ForeignKeyRule.CASCADE
-- live app/Keys.java: ForeignKeyRule.SET_DEFAULT, ForeignKeyRule.RESTRICT
CREATE TABLE app.options_user (
  customer_region int,
  customer_code int,
  CONSTRAINT fk_options FOREIGN KEY (customer_region, customer_code) REFERENCES app.customer (region, code) ON DELETE SET NULL (customer_code) ON UPDATE CASCADE DEFERRABLE INITIALLY DEFERRED,
  CONSTRAINT fk_set_default FOREIGN KEY (customer_code) REFERENCES app.customer ON DELETE SET DEFAULT ON UPDATE RESTRICT
);
ALTER TABLE app.options_user ADD CONSTRAINT fk_not_valid FOREIGN KEY (customer_region) REFERENCES app.customer NOT VALID;

-- Several unique constraints and indexes over the columns of a foreign key.
CREATE TABLE app.ambiguous (
  id int PRIMARY KEY,
  a int NOT NULL,
  b int NOT NULL,
  CONSTRAINT ambiguous_ba UNIQUE (b, a),
  CONSTRAINT ambiguous_ab UNIQUE (a, b)
);
-- Not in the CREATE TABLE, where PostgreSQL drops it.
ALTER TABLE app.ambiguous ADD CONSTRAINT ambiguous_id UNIQUE (id);
CREATE UNIQUE INDEX ambiguous_index ON app.ambiguous (a, b);
-- live app/Keys.java: Keys.AMBIGUOUS_BA, new TableField[] { Ambiguous.AMBIGUOUS.A, Ambiguous.AMBIGUOUS.B }, true, ForeignKeyRule.CASCADE
-- live app/Keys.java: Keys.AMBIGUOUS_BA, new TableField[] { Ambiguous.AMBIGUOUS.B, Ambiguous.AMBIGUOUS.A }
-- live app/Keys.java: UniqueKey<AmbiguousRecord> AMBIGUOUS_ID =
CREATE TABLE app.ambiguous_user (
  x int REFERENCES app.ambiguous (id),
  w int REFERENCES app.ambiguous,
  y int,
  z int,
  CONSTRAINT fk_ba FOREIGN KEY (y, z) REFERENCES app.ambiguous (b, a),
  CONSTRAINT fk_ab FOREIGN KEY (y, z) REFERENCES app.ambiguous (a, b) ON DELETE CASCADE
);

-- A foreign key that uses a unique index although a unique constraint has the same columns, since the constraint came later. jOOQ then has every column of
-- it but the first one twice.
CREATE TABLE app.index_first (a int NOT NULL, b int NOT NULL);
CREATE UNIQUE INDEX index_first_index ON app.index_first (a, b);
ALTER TABLE app.index_first ADD CONSTRAINT index_first_key UNIQUE (a, b);
-- live app/Keys.java: Keys.INDEX_FIRST_KEY, new TableField[] { IndexFirst.INDEX_FIRST.B, IndexFirst.INDEX_FIRST.A, IndexFirst.INDEX_FIRST.A }, true, null, null
CREATE TABLE app.index_first_user (
  a int,
  b int,
  CONSTRAINT fk_index_first FOREIGN KEY (b, a) REFERENCES app.index_first (b, a) ON DELETE CASCADE ON UPDATE SET NULL
);

COMMENT ON CONSTRAINT positive ON app.orders IS 'jOOQ reads no comment of a constraint';
