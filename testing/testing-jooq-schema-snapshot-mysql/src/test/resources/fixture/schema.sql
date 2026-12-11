-- The fixture schema of the MySQL drift suite: one of each construct the reader has a rule for. It runs as root, one statement at a time,
-- into the databases app (the container's database) and app_reporting.

CREATE TABLE `app`.`customers` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `email` varchar(255) COLLATE utf8mb4_bin NOT NULL COMMENT 'the login',
  `credit` decimal(10,2) unsigned NOT NULL DEFAULT '0.00' COMMENT 'no AUTO_INCREMENT=5 here',
  `rating` double DEFAULT NULL,
  `flags` bit(3) NOT NULL DEFAULT b'0',
  `preferences` json DEFAULT (json_object(_utf8mb4'newsletter',false)),
  `born_on` date DEFAULT NULL,
  `bio` mediumtext,
  PRIMARY KEY (`id`),
  UNIQUE KEY `customers_email` (`email`),
  UNIQUE KEY `customers_email_lower` ((lower(`email`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `app`.`orders` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `customer_id` bigint unsigned NOT NULL,
  `status` enum('NEW','PAID','SHIPPED','CANCELLED') NOT NULL DEFAULT 'NEW' COMMENT 'how far the order''s delivery is ',
  `express` tinyint(1) NOT NULL DEFAULT '0',
  `note` varchar(200) DEFAULT NULL COMMENT ' free text, it''s optional',
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` timestamp(3) NULL DEFAULT NULL ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `orders_status_created` (`status`,`created_at` DESC),
  KEY `orders_note_lower` ((lower(`note`))),
  KEY `orders_note_prefix` (`note`(20)) COMMENT 'for prefix searches',
  CONSTRAINT `orders_customer` FOREIGN KEY (`customer_id`) REFERENCES `app`.`customers` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='one row per order';

CREATE TABLE `app`.`order_items` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `order_id` bigint unsigned NOT NULL,
  `sku` char(12) NOT NULL COMMENT 'stock keeping unit ',
  `quantity` int unsigned NOT NULL,
  `unit_price` decimal(12,2) NOT NULL,
  `total` decimal(14,2) GENERATED ALWAYS AS ((`quantity` * `unit_price`)) STORED,
  PRIMARY KEY (`id`),
  CONSTRAINT `order_items_order` FOREIGN KEY (`order_id`) REFERENCES `app`.`orders` (`id`),
  CONSTRAINT `order_items_quantity_positive` CHECK ((`quantity` > 0))
) ENGINE=InnoDB COMMENT=' one row per order line ';

CREATE TABLE `app`.`flyway_schema_history` (
  `installed_rank` int NOT NULL AUTO_INCREMENT NOT SECONDARY,
  `version` varchar(50) DEFAULT NULL,
  PRIMARY KEY (`installed_rank`)
) ENGINE=InnoDB;

CREATE TABLE `app`.`events` (
  `seq` bigint unsigned NOT NULL AUTO_INCREMENT INVISIBLE,
  `name` varchar(50) NOT NULL DEFAULT '/*!80000 x */' COMMENT 'it''s /*!80023 INVISIBLE */ or \\'' not',
  `marks` bit(3) DEFAULT b'101',
  `open` bit(1) NOT NULL DEFAULT b'1',
  `name_length` int GENERATED ALWAYS AS (char_length(`name`)) STORED INVISIBLE,
  `name_lower` varchar(50) GENERATED ALWAYS AS (lower(`name`)) VIRTUAL INVISIBLE,
  `name_digits` int GENERATED ALWAYS AS (regexp_like(`name`, '^\\d+''$')) VIRTUAL,
  `path` varchar(20) DEFAULT (replace('a\\b', 'b', '\n')),
  PRIMARY KEY (`seq`),
  CONSTRAINT `events_name_digits` CHECK (regexp_like(`name`, '^\\D*''?$'))
) ENGINE=InnoDB;

CREATE TABLE `app`.`sites` (
  `id` int NOT NULL,
  `kind` enum('WAREHOUSE','it''s','a,b') DEFAULT NULL,
  `features` set('PARKING','it''s','24/7') NOT NULL DEFAULT 'PARKING,24/7' COMMENT 'what it has',
  `memo` text CHARACTER SET utf16,
  `essay` longtext CHARACTER SET utf32,
  `label` tinytext CHARACTER SET ucs2 COLLATE ucs2_bin,
  `opened` year NOT NULL DEFAULT '2020',
  `closed` year DEFAULT NULL,
  `code` tinytext CHARACTER SET latin1,
  `icon` tinyblob,
  `photo` blob DEFAULT (_utf8mb4'x'),
  `plan` mediumblob NOT NULL,
  `scan` longblob,
  `anywhere` geometry DEFAULT NULL,
  `position` point NOT NULL /*!80003 SRID 4326 */,
  `fence` linestring DEFAULT NULL COMMENT 'around\t\r\nit\r',
  `area` polygon DEFAULT NULL,
  `gates` multipoint DEFAULT NULL,
  `roads` multilinestring DEFAULT NULL,
  `areas` multipolygon DEFAULT NULL,
  `everything` geomcollection DEFAULT NULL,
  `width` float(7,4) DEFAULT NULL,
  `height` double(10,2) unsigned DEFAULT NULL,
  `depth` float unsigned DEFAULT NULL,
  `digest` binary(4) NOT NULL DEFAULT 'ab',
  `token` varbinary(9) DEFAULT 0x00ff27,
  `mark` varbinary(9) DEFAULT 'ž\\''\n',
  `signature` varbinary(9) DEFAULT 0xff41,
  `nothing` varbinary(3) DEFAULT '',
  `drawers` int STORAGE DISK COLUMN_FORMAT FIXED NOT NULL DEFAULT '3' SECONDARY_ENGINE_ATTRIBUTE '{"a": "it''s"}',
  `drawer_pairs` int GENERATED ALWAYS AS (`drawers` * 2) VIRTUAL NOT SECONDARY,
  `owner` bigint unsigned DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `u_b` (`id`,`opened`),
  UNIQUE KEY `U_c` (`opened`,`id`),
  UNIQUE KEY `ua` (`id`,`closed`),
  UNIQUE KEY `ža` (`id`,`width`),
  KEY `i_b` (`opened`),
  KEY `I_c` (`closed`),
  KEY `ia` (`width`),
  KEY `ža2` (`height`),
  KEY `z` (`height`),
  CONSTRAINT `f_b` FOREIGN KEY (`owner`) REFERENCES `app`.`customers` (`id`),
  CONSTRAINT `F_c` FOREIGN KEY (`owner`) REFERENCES `app`.`customers` (`id`),
  CONSTRAINT `fa` FOREIGN KEY (`owner`) REFERENCES `app`.`customers` (`id`),
  CONSTRAINT `c_b` CHECK ((`width` > 0)),
  CONSTRAINT `C_c` CHECK ((`width` > 1)),
  CONSTRAINT `ca` CHECK ((`width` > 2)),
  SPATIAL KEY `sites_position` (`position`)
) ENGINE=InnoDB COMMENT='a\tsite\r\nin  two lines\n\n';

CREATE VIEW `app`.`site_list` AS SELECT * FROM `app`.`sites`;

CREATE VIEW `app`.`measures` AS SELECT sum(`depth`) AS `depth`, avg(`height`) AS `height`, max(`width`) AS `width`, ifnull(max(`depth`), 1) AS `deepest`, 1e3 AS `thousand` FROM `app`.`sites`;

CREATE VIEW `app`.`site_extremes` AS SELECT max(`features`) AS `features`, `opened`, any_value(`code`) AS `code`, any_value(`photo`) AS `photo`, any_value(`position`) AS `position`,
any_value(`area`) AS `area`, st_union(any_value(`area`), any_value(`areas`)) AS `areas`, any_value(`kind`) AS `kind`, any_value(`memo`) AS `memo`,
any_value(`essay`) AS `essay` FROM `app`.`sites` GROUP BY `opened`;

CREATE VIEW `app`.`big_orders` AS WITH RECURSIVE `steps` (`n`) AS (SELECT 1 UNION ALL SELECT `n` + 1 FROM `steps` WHERE `n` < 3), `big` AS (SELECT `id` FROM `app`.`orders` WHERE `note` <> ')')
SELECT `big`.`id`, `steps`.`n` FROM `big` JOIN `steps`;

CREATE VIEW `app`.`first_ids` (`first`) AS (SELECT `id` FROM `app`.`orders` LIMIT 1) UNION ALL (SELECT `id` FROM `app`.`order_items` LIMIT 1);

CREATE VIEW `app`.`value_rows` AS VALUES ROW(1, concat('a, ', 'b')), ROW(2, 'c');

CREATE VIEW `app`.`numbers` AS SELECT 1 AS `one`, 'from' AS `text` UNION SELECT 2, 'x' LIMIT 1;

CREATE VIEW `app`.`counts` AS SELECT `app`.`orders`.`id` AS `id` FROM `app`.`orders` UNION SELECT count(0) FROM `app`.`customers`;

CREATE VIEW `app`.`odd_names` AS SELECT `app`.`events`.`name` AS `we``ird, name`, `app`.`events`.`seq` AS `AS` FROM `app`.`events`;

CREATE VIEW `app`.`event_marks` AS SELECT `app`.`events`.`marks` AS `marks`, `app`.`events`.`open` AS `open` FROM `app`.`events`;

CREATE VIEW `app`.`event_names` AS SELECT `app`.`events`.`seq` AS `seq`, `app`.`events`.`name` AS `name`, `app`.`events`.`name_length` AS `name_length` FROM `app`.`events`;

CREATE VIEW `app`.`active_orders` AS SELECT `app`.`orders`.`id` AS `id`, `app`.`orders`.`status` AS `status`, `app`.`orders`.`express` AS `express`, `app`.`orders`.`note` AS `note` FROM `app`.`orders`;

CREATE VIEW `app`.`item_lines` AS SELECT `app`.`order_items`.`id` AS `id`, `app`.`order_items`.`sku` AS `sku`, `app`.`order_items`.`total` AS `total` FROM `app`.`order_items`;

CREATE VIEW `app`.`item_prices` (`item`, `price`) AS SELECT `app`.`order_items`.`id`, `app`.`order_items`.`unit_price` FROM `app`.`order_items`;

CREATE VIEW `app`.`order_totals` AS SELECT `o`.`id` AS `order_id`, count(`i`.`id`) AS `items`, sum(`i`.`total`) AS `total`, cast(`o`.`created_at` AS date) AS `ordered_on`
FROM `app`.`orders` `o` LEFT JOIN `app`.`order_items` `i` ON `i`.`order_id` = `o`.`id` GROUP BY `o`.`id`;

CREATE TABLE `app_reporting`.`daily_sales` (
  `day` date NOT NULL,
  `amount` decimal(14,2) NOT NULL DEFAULT '0.00',
  `orders` smallint unsigned NOT NULL DEFAULT '0',
  PRIMARY KEY (`day`)
) ENGINE=InnoDB;

CREATE VIEW `app_reporting`.`busy_days` AS SELECT `app_reporting`.`daily_sales`.`day` AS `day`, `app_reporting`.`daily_sales`.`orders` AS `orders` FROM `app_reporting`.`daily_sales`;

CREATE VIEW `app_reporting`.`monthly_sales` AS SELECT extract(YEAR_MONTH FROM `day`) AS `month`, sum(`amount`) AS `amount` FROM `app_reporting`.`daily_sales` GROUP BY extract(YEAR_MONTH FROM `day`);

CREATE VIEW `app_reporting`.`sales_totals` (`days`, `amount`) AS SELECT count(0), sum(`amount`) FROM `app_reporting`.`daily_sales`;

-- Foreign keys across schemas, in both directions.
ALTER TABLE `app`.`order_items` ADD COLUMN `sold_on` date DEFAULT NULL, ADD CONSTRAINT `order_items_day` FOREIGN KEY (`sold_on`) REFERENCES `app_reporting`.`daily_sales` (`day`);

ALTER TABLE `app_reporting`.`daily_sales` ADD COLUMN `best_customer` bigint unsigned DEFAULT NULL, ADD CONSTRAINT `daily_sales_customer` FOREIGN KEY (`best_customer`) REFERENCES `app`.`customers` (`id`);

-- MySQL gives a table without a primary key the invisible AUTO_INCREMENT column my_row_id.
SET SESSION sql_generate_invisible_primary_key = ON;

CREATE TABLE `app_reporting`.`notes` (
  `note` varchar(100) NOT NULL,
  `text` mediumtext,
  `plain` text CHARACTER SET latin1
) ENGINE=InnoDB DEFAULT CHARSET=utf16;

SET SESSION sql_generate_invisible_primary_key = OFF;
