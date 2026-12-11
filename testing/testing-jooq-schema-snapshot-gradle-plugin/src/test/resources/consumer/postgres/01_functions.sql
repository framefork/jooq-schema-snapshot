CREATE EXTENSION pg_trgm;

CREATE FUNCTION discount(rate numeric, days int DEFAULT 1) RETURNS numeric LANGUAGE plpgsql AS $$
BEGIN
  -- it's one statement; with a semicolon
  RETURN rate * days;
END
$$;

CREATE PROCEDURE close_order(order_id bigint) LANGUAGE sql BEGIN ATOMIC
  UPDATE orders SET status = 'SHIPPED' WHERE id = order_id;
  UPDATE orders SET total = 0 WHERE id = order_id;
END;

CREATE FUNCTION orders_of(customer bigint) RETURNS SETOF orders LANGUAGE sql AS $body$ SELECT * FROM orders WHERE customer_id = customer; $body$;
