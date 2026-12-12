-- Enums, domains and composite types.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;
CREATE SCHEMA elsewhere;

-- live app/enums/State.java: draft("draft"),
-- live app_reporting/enums/State.java: other("other");
CREATE TYPE app.state AS ENUM ('new', 'paid');
CREATE TYPE app_reporting.state AS ENUM ('other');
-- live app/enums/HostileLabels.java: ("two\r\nlines")
CREATE TYPE app.hostile_labels AS ENUM ('a;b', 'it''s', '--x', E'back\\slash', '(', 'c,d', '', 'A b', 'a-B', '1x', 'ENUM', E'two\r\nlines');
CREATE TYPE app.no_labels AS ENUM ();
CREATE TYPE app."Mixed Enum" AS ENUM ('x');
ALTER TYPE app.state ADD VALUE 'draft' BEFORE 'new';

CREATE DOMAIN app.amount AS numeric(12, 2) CHECK (VALUE > 0);
-- The checks in another order than their texts'. jOOQ reads them in no order.
-- live app/Domains.java: SQLDataType.NUMERIC(8, 3).nullable(false).defaultValue(DSL.field(DSL.raw("5")
-- live app/Domains.java: "CHECK ((VALUE < (9)::numeric))"
-- live app/Domains.java: "CHECK (((VALUE)::numeric <> (4)::numeric)) NOT VALID"
CREATE DOMAIN app.checked AS numeric(8, 3) CONSTRAINT a CHECK (VALUE > 1) CONSTRAINT b CHECK (VALUE < 9) NOT NULL DEFAULT 5;
CREATE DOMAIN app.over_checked AS app.checked CONSTRAINT z CHECK (VALUE > 2) CONSTRAINT y CHECK (VALUE < 8);
CREATE DOMAIN app.over_over_checked AS app.over_checked CONSTRAINT x CHECK (VALUE <> 3) DEFAULT 4;
ALTER DOMAIN app.over_over_checked ADD CONSTRAINT w CHECK (VALUE <> 4) NOT VALID;
CREATE DOMAIN app.code AS varchar(20) COLLATE "C" DEFAULT 'q' NOT NULL;
-- live app/Domains.java: Domain<String[]> TEXTS
-- live app/Domains.java: DefaultDataType.getDefaultDataType("\"app\".\"_amount\"")
CREATE DOMAIN app.texts AS text[];
CREATE DOMAIN app.short_texts AS varchar(4)[] CHECK (array_length(VALUE, 1) < 3);
CREATE DOMAIN app.numbers AS numeric(6, 2)[];
CREATE DOMAIN app.l AS int[];
-- live app/Domains.java: Domain<State> OVER_ENUM
-- live app/Domains.java: Domain<MixedEnum> MIXED_DOMAIN
CREATE DOMAIN app.over_enum AS app.state DEFAULT 'new';
CREATE DOMAIN app.over_enums AS app.state[];
CREATE DOMAIN app.amounts AS app.amount[];
CREATE DOMAIN app.moment AS timestamptz(3);
CREATE DOMAIN app.day AS date;
CREATE DOMAIN app.duration AS interval hour to minute;
CREATE DOMAIN app.long_duration AS interval year to month;
CREATE DOMAIN app.bits AS bit(5);
CREATE DOMAIN app.whole AS int DEFAULT CASE WHEN current_user = 'x' THEN 1 ELSE 2 END;
CREATE DOMAIN app."Mixed Domain" AS app."Mixed Enum";
-- live app_reporting/Domains.java: "CHECK ((VALUE > 1))"
CREATE DOMAIN app.same_check AS int CONSTRAINT same CHECK (VALUE > 0);
CREATE DOMAIN app_reporting.same_check AS int CONSTRAINT same CHECK (VALUE > 1);

-- jOOQ generates nothing for these, but a column of the domains has their base type.
CREATE TYPE elsewhere.state AS ENUM ('x');
CREATE DOMAIN elsewhere.number AS numeric(5, 1) NOT NULL;
CREATE DOMAIN elsewhere.over_number AS elsewhere.number;
CREATE TYPE elsewhere.address AS (street text);
CREATE TABLE elsewhere.place (id int, number elsewhere.number);

CREATE TYPE app.address AS (street text, state app.state, amount app.amount);
CREATE TYPE app_reporting.place AS (
  address app.address, addresses app.address[], state app.state, states app.state[], amount app.amount, amounts app.amount[], own app_reporting.state,
  hidden elsewhere.state, hidden_number elsewhere.number, checked app.checked, over_checked app.over_checked, texts app.texts, texts_array app.texts[], day app.day, duration app.duration, whole app.whole,
  a interval minute to second(2), b time(2), c timestamp(1)[], d numeric(7, -1), e char(4)[], f date, g varchar(9), h int[][], i int2vector, j text COLLATE "C", k double precision, l uuid, "m;,(" int
);
-- live app/UDTs.java: NO_ATTRIBUTES
CREATE TYPE app.no_attributes AS ();
CREATE TYPE app."Mixed Type" AS ("A" app."Mixed Enum", "B c" app."Mixed Domain"[]);
-- live app/udt/DroppedAttribute.java: DSL.name("d"), SQLDataType.BOOLEAN
-- live not app/udt/DroppedAttribute.java: DSL.name("b")
CREATE TYPE app.dropped_attribute AS (a int, b text, c date);
ALTER TYPE app.dropped_attribute DROP ATTRIBUTE b;
ALTER TYPE app.dropped_attribute ADD ATTRIBUTE d bool;

CREATE TABLE app.customer (id int PRIMARY KEY, state app.state NOT NULL DEFAULT 'new', amount app.amount);
-- live app_reporting/tables/Summary.java: DSL.name("state"), SQLDataType.VARCHAR.defaultValue(DSL.field(DSL.raw("'new'::app.state"), SQLDataType.VARCHAR)).asEnumDataType(State.class)
-- live app_reporting/tables/Summary.java: DSL.name("own"), SQLDataType.VARCHAR.asEnumDataType(com.example.jooq.app_reporting.enums.State.class)
-- live app_reporting/tables/Summary.java: DSL.name("states_2"), SQLDataType.VARCHAR.asEnumDataType(State.class).array().array()
-- live app_reporting/tables/Summary.java: DSL.name("addresses"), Address.ADDRESS.getDataType().array()
-- live app_reporting/tables/Summary.java: DSL.name("customers"), Customer.CUSTOMER.getDataType().array()
-- live app_reporting/tables/Summary.java: DSL.name("amounts"), Domains.AMOUNT.getDataType().array()
-- live app_reporting/tables/Summary.java: DSL.name("amount_array"), Domains.AMOUNTS.getDataType().array()
-- live app_reporting/tables/Summary.java: DSL.name("code"), Domains.CODE.getDataType().nullable(false)
-- live app_reporting/tables/Summary.java: DSL.name("hidden_state"), DefaultDataType.getDefaultDataType("\"elsewhere\".\"state\"")
-- live app_reporting/tables/Summary.java: DSL.name("hidden_number"), SQLDataType.NUMERIC(5, 1).nullable(false)
-- live app_reporting/tables/Summary.java: DSL.name("hidden_numbers"), DefaultDataType.getDefaultDataType("\"elsewhere\".\"number\"").array()
-- live app_reporting/tables/Summary.java: DSL.name("no_labels"), DefaultDataType.getDefaultDataType("\"app\".\"no_labels\"")
-- live app_reporting/tables/Summary.java: DSL.name("catalog_name"), SQLDataType.VARCHAR
CREATE TABLE app_reporting.summary (
  id int PRIMARY KEY, state app.state DEFAULT 'new', own app_reporting.state, states app.state[] DEFAULT '{new,paid}', own_states app_reporting.state[], states_2 app.state[][],
  address app.address, addresses app.address[], place app_reporting.place, customer app.customer, customers app.customer[],
  amount app.amount, amounts app.amount[], amount_array app.amounts, code app.code, codes app.code[], code_2 app.code DEFAULT 'r',
  checked app.checked, over_checked app.over_checked, over_over_checked app.over_over_checked NOT NULL, texts app.texts, texts_array app.texts[], short_texts app.short_texts, numbers app.numbers, l app.l,
  over_enum app.over_enum, over_enums app.over_enums, moment app.moment, moments app.moment[], day app.day, duration app.duration, long_duration app.long_duration, bits app.bits, whole app.whole,
  mixed app."Mixed Enum" DEFAULT 'x', mixed_domain app."Mixed Domain", mixed_type app."Mixed Type", no_labels app.no_labels, no_attributes app.no_attributes, hostile app.hostile_labels DEFAULT 'a;b',
  hidden_state elsewhere.state, hidden_states elsewhere.state[], hidden_number elsewhere.number, hidden_numbers elsewhere.number[], hidden_over_number elsewhere.over_number, hidden_address elsewhere.address,
  hidden_place elsewhere.place, catalog_name information_schema.sql_identifier, catalog_number information_schema.cardinal_number
);
-- live app/tables/Typed.java: DSL.name("amount"), Domains.AMOUNT.getDataType()
CREATE TABLE app.typed OF app.address (PRIMARY KEY (street));
CREATE TABLE app.parted (code app.code, amount app.amount) PARTITION BY LIST (code);
CREATE TABLE app.parted_rest PARTITION OF app.parted DEFAULT;
CREATE INDEX summary_states ON app_reporting.summary USING gin (states);

-- A column of a type that has the name of a type in the table's schema.
-- live app/tables/States.java: DSL.name("there"), SQLDataType.VARCHAR.asEnumDataType(com.example.jooq.app_reporting.enums.State.class)
-- live app/tables/States.java: DSL.name("hidden"), DefaultDataType.getDefaultDataType("\"elsewhere\".\"state\"")
CREATE TABLE app.states (here app.state, there app_reporting.state, hidden elsewhere.state);

-- PostgreSQL gives the array type of the first a name that would be the second one's.
-- live app/tables/OddArrays.java: DefaultDataType.getDefaultDataType("\"app\".\"odd_1\"").array()
-- live app/tables/OddArrays.java: DefaultDataType.getDefaultDataType("\"app\".\"odd_domain_1\"").array()
-- live app/tables/OddArrays.java: DefaultDataType.getDefaultDataType("\"app\".\"odd_table_1\"").array()
-- live app/Domains.java: DefaultDataType.getDefaultDataType("\"app\".\"_odd_1\"")
CREATE TYPE app._odd AS ENUM ('x');
CREATE TYPE app.odd AS ENUM ('y');
CREATE TYPE app.a_name_of_sixty_three_characters_which_is_as_long_as_one_can_be AS ENUM ('z');
CREATE DOMAIN app._odd_domain AS int;
CREATE DOMAIN app.odd_domain AS int;
CREATE TABLE app._odd_table (id int);
CREATE TABLE app.odd_table (id int);
CREATE DOMAIN app.odds AS app.odd[];
CREATE TABLE app.odd_arrays (odd app.odd[], _odd app._odd[], long app.a_name_of_sixty_three_characters_which_is_as_long_as_one_can_be[], odd_domain app.odd_domain[], odd_table app.odd_table[], odds app.odds);

-- An index, a check of a domain and one of a table of the same name.
-- live app/tables/Same.java: DSL.name("same")
-- live not app_reporting/Indexes.java: SAME =
CREATE TABLE app.same (id int CONSTRAINT same CHECK (id > 2));
CREATE INDEX same ON app_reporting.summary (id);

-- live app/enums/State.java: it's; the state
-- live app/udt/Address.java: the address
-- live app/udt/Address.java: the street
-- live app/Domains.java: DSL.comment("the amount")
COMMENT ON TYPE app.state IS 'it''s; the state';
COMMENT ON TYPE app.address IS 'the address';
COMMENT ON COLUMN app.address.street IS 'the street';
COMMENT ON DOMAIN app.amount IS 'the amount';
COMMENT ON TYPE app.no_labels IS 'no class has this comment';
COMMENT ON TYPE elsewhere.state IS 'not generated';

-- jOOQ finds a comment's object by its name, and the enum is none of the kinds of object it looks for.
-- live app/Sequences.java: DSL.comment("the enum, on the sequence")
CREATE SEQUENCE app.counter;
CREATE TYPE app.counter AS ENUM ('one');
COMMENT ON TYPE app.counter IS 'the enum, on the sequence';

-- The same types in views, and in materialized views, whose columns jOOQ reads differently.
-- live app_reporting/tables/SummaryView.java: DSL.name("amount_array"), Domains.AMOUNTS.getDataType().array()
CREATE VIEW app_reporting.summary_view AS SELECT * FROM app_reporting.summary;
CREATE VIEW app.odd_arrays_view AS SELECT * FROM app.odd_arrays;
CREATE VIEW app.states_view AS SELECT * FROM app.states;
-- live app_reporting/tables/StoredSummary.java: DSL.name("amount"), SQLDataType.NUMERIC(12, 2)
-- live app_reporting/tables/StoredSummary.java: DSL.name("over_checked"), Domains.CHECKED.getDataType()
-- live app_reporting/tables/StoredSummary.java: DSL.name("over_enum"), SQLDataType.VARCHAR.asEnumDataType(State.class)
CREATE MATERIALIZED VIEW app_reporting.stored_summary AS SELECT * FROM app_reporting.summary;
CREATE MATERIALIZED VIEW app.stored_odd_arrays AS SELECT * FROM app.odd_arrays;
CREATE MATERIALIZED VIEW app.stored_states AS SELECT * FROM app.states;
