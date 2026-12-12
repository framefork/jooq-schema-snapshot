-- Partitioned tables and table inheritance.
CREATE SCHEMA app;
CREATE SCHEMA app_reporting;

CREATE TABLE app.customer (id int PRIMARY KEY);

CREATE TABLE app.event (
  id int NOT NULL,
  day date NOT NULL,
  customer_id int CONSTRAINT event_customer REFERENCES app.customer,
  size int CONSTRAINT event_size CHECK (size > 0),
  PRIMARY KEY (id, day),
  UNIQUE (day, size, id)
) PARTITION BY RANGE (day);
-- live app/Keys.java: EVENT_2024__EVENT_CUSTOMER =
-- live app/Keys.java: EVENT_2024_PKEY =
-- live app/tables/Event_2024.java: DSL.name("event_size")
CREATE TABLE app.event_2024 PARTITION OF app.event FOR VALUES FROM ('2024-01-01') TO ('2025-01-01');
CREATE TABLE app.event_2025 PARTITION OF app.event FOR VALUES FROM ('2025-01-01') TO ('2026-01-01') PARTITION BY LIST (id);
CREATE TABLE app.event_2025_1 PARTITION OF app.event_2025 FOR VALUES IN (1);
-- live app_reporting/Keys.java: EVENT_REST__EVENT_CUSTOMER =
-- live app_reporting/Keys.java: EVENT_REST_DAY_SIZE_ID_KEY =
CREATE TABLE app_reporting.event_rest PARTITION OF app.event DEFAULT;
-- live app/Indexes.java: EVENT_SIZE_INDEX =
-- live app/Indexes.java: EVENT_2025_1_SIZE_IDX =
-- live app_reporting/Indexes.java: EVENT_REST_SIZE_IDX =
CREATE INDEX event_size_index ON app.event (size);
-- live app/tables/Event_2024.java: DSL.comment("one partition")
COMMENT ON TABLE app.event_2024 IS 'one partition';
COMMENT ON INDEX app.event_size_index IS 'jOOQ reads no comment of an index';

-- A foreign key to a partitioned table becomes one more per partition. Their names depend on the version of PostgreSQL.
-- live app/Keys.java: EVENT_NOTE__EVENT_NOTE_EVENT =
-- live app/Keys.java: ForeignKey<EventNoteRecord, Event_2024Record>
-- live app/Keys.java: ForeignKey<EventNoteRecord, EventRestRecord>
CREATE TABLE app.event_note (
  id int PRIMARY KEY,
  event_id int,
  event_day date,
  CONSTRAINT event_note_event FOREIGN KEY (event_id, event_day) REFERENCES app.event (id, day) ON DELETE CASCADE
);

-- A partitioned table that references a partitioned table.
-- live app/Keys.java: ForeignKey<EventPartRecord, EventRestRecord>
-- live app/Keys.java: EVENT_PART_1__EVENT_PART_EVENT =
CREATE TABLE app.event_part (id int, event_id int, event_day date, CONSTRAINT event_part_event FOREIGN KEY (event_id, event_day) REFERENCES app.event (id, day)) PARTITION BY HASH (id);
CREATE TABLE app.event_part_0 PARTITION OF app.event_part FOR VALUES WITH (modulus 2, remainder 0);
CREATE TABLE app.event_part_1 PARTITION OF app.event_part FOR VALUES WITH (modulus 2, remainder 1);

-- A partition with the columns in another order.
CREATE TABLE app.hashed (a int, b text) PARTITION BY HASH (a);
-- live app/tables/Hashed_0.java: TableField<Hashed_0Record, String> B
CREATE TABLE app.hashed_0 (b text, a int);
ALTER TABLE app.hashed ATTACH PARTITION app.hashed_0 FOR VALUES WITH (modulus 2, remainder 0);

CREATE TABLE app.parent (
  id int PRIMARY KEY,
  name text CONSTRAINT parent_name CHECK (name <> ''),
  customer_id int REFERENCES app.customer
);
-- live app/tables/Child.java: TableField<ChildRecord, String> NAME
-- live app/tables/Child.java: DSL.name("parent_name")
-- live not app/Keys.java: CHILD
CREATE TABLE app.child (extra int) INHERITS (app.parent);
CREATE TABLE app.other_parent (z int);
-- live app/tables/ChildOfTwo.java: TableField<ChildOfTwoRecord, Integer> Z
CREATE TABLE app.child_of_two () INHERITS (app.parent, app.other_parent);
-- live app_reporting/tables/Child.java: TableField<ChildRecord, String> NAME
CREATE TABLE app_reporting.child () INHERITS (app.parent);
