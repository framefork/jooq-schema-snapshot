CREATE TYPE order_status AS ENUM ('NEW', 'PAID', 'SHIPPED');

CREATE TABLE customers (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  email varchar(255) NOT NULL UNIQUE,
  tags text[] NOT NULL DEFAULT '{}'
);

CREATE TABLE orders (
  id bigserial PRIMARY KEY,
  customer_id bigint NOT NULL REFERENCES customers (id),
  status order_status NOT NULL DEFAULT 'NEW',
  total numeric(12, 2) NOT NULL CHECK (total >= 0)
);
COMMENT ON TABLE orders IS 'one row per order';

CREATE VIEW paid_orders AS SELECT id, customer_id, total FROM orders WHERE status = 'PAID';
