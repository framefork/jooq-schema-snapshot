-- The functions and procedures of the drift suite's fixture, and a view that calls one. It runs after schema.sql. A line // ends each statement.

-- Every type of a parameter that MySQL 8.4 has.
CREATE PROCEDURE `app`.`all_types`(a_tiny tinyint, a_tinyu tinyint unsigned, a_tiny1 tinyint(1), a_bool bool, a_small smallint, a_smallu smallint unsigned,
  a_med mediumint, a_medu mediumint unsigned, a_int integer, a_intu int unsigned, a_int5 int(5) zerofill, a_big bigint, a_bigu bigint unsigned,
  a_dec dec, a_dec12 decimal(12,4), a_decu decimal(10,2) unsigned zerofill, a_float float, a_float7 float(7,4), a_dbl double, a_dbl10 double(10,2), a_real real,
  a_bit bit, a_bit8 bit(8), a_char char(3), a_nchar nchar(3), a_vc varchar(50), a_vcl varchar(20) charset latin1 collate latin1_bin, a_bin binary(16), a_vb varbinary(30),
  a_tt tinytext, a_text text, a_mt mediumtext, a_lt longtext, a_text16 text charset utf16, a_lt32 longtext charset utf32, a_tb tinyblob, a_blob blob, a_mb mediumblob, a_lb longblob, a_json json,
  a_enum enum('a','b,c','it''s;
)','č'), a_set set('x','yz\\'), a_date date, a_dt datetime, a_dt6 datetime(6), a_ts timestamp, a_ts3 timestamp(3), a_time time, a_time2 time(2), a_year year,
  a_geometry geometry, a_point point, a_line linestring, a_polygon polygon, a_mpoint multipoint, a_mline multilinestring, a_mpolygon multipolygon, a_geoms geometrycollection)
SELECT 1
//
CREATE PROCEDURE `app`.`close_orders`(IN older_than datetime(6), OUT closed int unsigned, INOUT note varchar(200), OUT state enum('DONE','FAILED'))
COMMENT ' closes the customer''s "old" orders; */ with \\ and ünïcode
in two lines '
MODIFIES SQL DATA
SQL SECURITY INVOKER
BEGIN
  -- a comment; with a quote ' and
  -- DELIMITER ;
  DECLARE marker varchar(50) DEFAULT 'x;;';
  IF note IS NULL THEN
    SET note = 'it\'s $$ // \\ ;', marker = _utf8mb4'a''b;
DELIMITER ;
';
  END IF;
  /* a block; comment */
  SET closed = 0, state = 'DONE';
END
//
CREATE PROCEDURE `app`.`close_order`(a int /* ) the order's ' */, -- ) id
  b int) SELECT a
//
-- A function and a procedure of one name, in both schemas.
CREATE FUNCTION `app`.`recalculate`(a int) RETURNS int DETERMINISTIC COMMENT 'the\tfunction\r\n in  lines\n' RETURN a
//
CREATE PROCEDURE `app`.`recalculate`(a int, b int) COMMENT 'the procedure' SELECT a
//
CREATE FUNCTION `app`.`Order_Label`(`order` bigint unsigned) RETURNS varchar(20) CHARSET latin1 COLLATE latin1_bin NO SQL RETURN concat('#', `order`)
//
CREATE FUNCTION `app`.`orderLabels`() RETURNS set('a;
b','c') READS SQL DATA DETERMINISTIC RETURN 'c'
//
CREATE FUNCTION `app`.`discount`(rate decimal(5,2), days int unsigned) RETURNS decimal(12,4) DETERMINISTIC RETURN rate * days
//
CREATE FUNCTION `app`.`is_open`() RETURNS tinyint(1) NO SQL RETURN TRUE
//
CREATE FUNCTION `app`.`total_items`() RETURNS bigint unsigned READS SQL DATA BEGIN RETURN (SELECT count(*) FROM `app`.`order_items`); END
//
CREATE FUNCTION `app`.`origin`() RETURNS point NO SQL RETURN NULL
//
CREATE FUNCTION `app`.`seen_at`() RETURNS datetime(6) NO SQL RETURN NULL
//
CREATE FUNCTION `app`.`settings`() RETURNS json NO SQL RETURN '{}'
//
-- Named like a table.
CREATE FUNCTION `app`.`orders`() RETURNS int NO SQL RETURN 1
//
CREATE PROCEDURE `app`.`it's a ``proc``; žluť`(IN `a-b` int, IN `from` int, IN `it``s` int, IN `at@sign` int) SELECT 1
//
SET SESSION sql_mode = 'ANSI_QUOTES,NO_BACKSLASH_ESCAPES'
//
CREATE PROCEDURE "app"."ansi"("x\" int) COMMENT 'back\slash' SELECT "x\", '\'
//
SET SESSION sql_mode = DEFAULT
//
CREATE PROCEDURE `app_reporting`.`recalculate`(day date) SELECT day
//
CREATE FUNCTION `app_reporting`.`day_label`(day date) RETURNS char(10) NO SQL RETURN day
//
CREATE FUNCTION `app_reporting`.`day_labels`() RETURNS int NO SQL RETURN 1
//
CREATE VIEW `app`.`order_labels` AS SELECT `id`, `app`.`Order_Label`(`id`) AS `label`, `discount`(1.5, 2) AS `discount` FROM `app`.`orders`
//
CREATE VIEW `app_reporting`.`labelled_days` AS SELECT `day_label`(`day`) AS `label` FROM `app_reporting`.`daily_sales`
//
