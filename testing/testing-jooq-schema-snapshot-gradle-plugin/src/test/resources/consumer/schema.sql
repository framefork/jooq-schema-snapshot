CREATE TABLE `app`.`customers` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `email` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `customers_email` (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE `app`.`orders` (
  `id` bigint unsigned NOT NULL AUTO_INCREMENT,
  `customer_id` bigint unsigned NOT NULL,
  `status` enum('NEW','PAID','SHIPPED') NOT NULL DEFAULT 'NEW',
  `express` tinyint(1) NOT NULL DEFAULT '0',
  `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`id`),
  KEY `orders_status` (`status`),
  KEY `orders_customer` (`customer_id`),
  CONSTRAINT `orders_customer` FOREIGN KEY (`customer_id`) REFERENCES `customers` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='one row per order';

-- @column `customer_id` bigint unsigned NOT NULL DEFAULT '0'
-- @column `orders` bigint NOT NULL DEFAULT '0'
CREATE VIEW `app`.`customer_totals` AS select NULL AS `customer_id`, NULL AS `orders` from DUAL where false;

-- @column `id` bigint unsigned NOT NULL DEFAULT '0'
-- @column `customer_id` bigint unsigned NOT NULL
CREATE VIEW `app`.`paid_orders` AS select NULL AS `id`, NULL AS `customer_id` from DUAL where false;
