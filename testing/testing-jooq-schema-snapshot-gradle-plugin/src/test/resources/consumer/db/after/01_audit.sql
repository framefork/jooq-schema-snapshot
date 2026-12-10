CREATE TABLE audit_log (
  id bigint unsigned NOT NULL AUTO_INCREMENT,
  message varchar(500) NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE audit_archive (
  id bigint unsigned NOT NULL,
  PRIMARY KEY (id)
);
