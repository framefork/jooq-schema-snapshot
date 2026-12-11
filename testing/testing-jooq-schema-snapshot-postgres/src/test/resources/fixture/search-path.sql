-- schemas: public, app_reporting
-- Tables in a schema on the search_path, whose name PostgreSQL leaves out wherever it prints one of its objects.
CREATE SCHEMA app_reporting;

CREATE FUNCTION next_code(int) RETURNS int LANGUAGE sql IMMUTABLE AS 'SELECT $1 + 1';

-- live public_/tables/Customer.java: ID = createField(DSL.name("id"), SQLDataType.INTEGER.nullable(false).generatedByDefaultAsIdentity()
-- live public_/tables/Customer.java: DSL.raw("next_code(1)")
-- live public_/tables/Customer.java: Internal.createCheck(this, DSL.name("customer_code"), "((next_code(code) > 0))"
-- live public_/tables/Customer.java: DSL.comment("a customer")
-- live not public_/Sequences.java: CUSTOMER_ID_SEQ
-- live public_/tables/Customer.java: DSL.raw("'new'::state")
CREATE TYPE state AS ENUM ('new', 'paid');
CREATE DOMAIN coded AS int DEFAULT next_code(2) CHECK (next_code(VALUE) > 0);
CREATE TYPE place AS (state state, coded coded);
CREATE TABLE customer (
  id serial PRIMARY KEY,
  state state DEFAULT 'new',
  states state[],
  coded coded,
  place place,
  code int DEFAULT next_code(1) CONSTRAINT customer_code CHECK (next_code(code) > 0),
  next int GENERATED ALWAYS AS (next_code(code)) STORED
);
COMMENT ON TABLE customer IS 'a customer';
-- live public_/Indexes.java: CUSTOMER_NEXT =
CREATE INDEX customer_next ON customer (next DESC);
CREATE INDEX customer_expression ON customer (next_code(code));

-- live public_/tables/Counted.java: DSL.raw("nextval('counter'::regclass)")
-- live public_/Sequences.java: COUNTER =
CREATE SEQUENCE counter;
CREATE TABLE counted (id int DEFAULT nextval('counter'));

-- live public_/Sequences.java: ORDER_ID_SEQ =
-- live public_/Keys.java: ORDER__ORDER_CUSTOMER_ID_FKEY =
-- live public_/Keys.java: ORDER_LINE__ORDER_LINE_ORDER_ID_FKEY =
CREATE TABLE "Order" ("Id" serial PRIMARY KEY, customer_id int REFERENCES customer ON DELETE CASCADE);
CREATE TABLE order_line (order_id int REFERENCES "Order");

-- A table of the same name in a schema that is not on the search_path.
-- live app_reporting/Keys.java: ForeignKey<CustomerRecord, com.example.jooq.public_.tables.records.CustomerRecord> CUSTOMER__CUSTOMER_MAIN_ID_FKEY =
-- live app_reporting/Keys.java: CUSTOMER__CUSTOMER_OTHER_ID_FKEY =
CREATE TABLE app_reporting.customer (id int PRIMARY KEY, main_id int REFERENCES customer, other_id int REFERENCES app_reporting.customer);

-- live public_/tables/EventRest.java: CUSTOMER_ID
-- live public_/Keys.java: ForeignKey<EventNoteRecord, EventRestRecord>
CREATE TABLE event (day date PRIMARY KEY, customer_id int REFERENCES customer) PARTITION BY RANGE (day);
CREATE TABLE event_rest PARTITION OF event DEFAULT;
CREATE TABLE event_note (day date REFERENCES event);
-- live public_/tables/Child.java: TableField<ChildRecord, Integer> CODE
CREATE TABLE child (extra int) INHERITS (customer);

-- live public_/tables/CustomerView.java: next_code(code) AS following
-- live public_/tables/CustomerView.java: FROM customer
-- live app_reporting/tables/CustomerView.java: FROM customer_view
-- live public_/Indexes.java: STORED_CUSTOMER_CODE =
CREATE VIEW customer_view AS SELECT *, next_code(code) AS following FROM customer WHERE state = 'new';
CREATE MATERIALIZED VIEW stored_customer AS SELECT * FROM customer_view;
CREATE VIEW app_reporting.customer_view AS SELECT * FROM customer_view;
CREATE INDEX stored_customer_code ON stored_customer (code);
