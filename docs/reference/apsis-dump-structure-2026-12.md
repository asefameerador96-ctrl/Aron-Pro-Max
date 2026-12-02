# Apsis dump: structure profile (2026-12-02)

Produced on the owner's laptop by `tools/apsis-structure/extract-structure.mjs` and `render-profile.mjs` (decision D-OWNER-APSIS-DUMP-02).
**Structure only.** The reader streams each `.sql` file through a lexer and keeps the `CREATE TABLE` statements and counts; it never keeps,
prints or writes a value of an `INSERT`. This file holds table names, column names, types, keys, defaults declared in the schema, and counts. No row data.
Columns marked **PII** hold personal or sensitive data in the source (the mark is from the column NAME; no value was read).

## Files

| File | Bytes | Table | INSERT statements | Rows (tuples counted) | Largest statement (bytes) | Non-ASCII bytes inside strings | Anomalies |
|---|---:|---|---:|---:|---:|---:|---|
| live_geo_data_by_outlets.sql | 31,046,481,108 | live_geo_data_by_outlets | 29,757 | 89,451,038 | 1,044,077 | 18,572 | none |
| master_category.sql | 8,997 | master_category | 1 | 75 | 6,601 | 0 | none |
| master_clusters.sql | 13,883,490 | master_clusters | 14 | 130,868 | 1,037,557 | 4,516 | none |
| master_dep.sql | 257,015 | master_dep | 1 | 1,056 | 253,995 | 3 | none |
| master_dep_location_mapping.sql | 106,116 | master_dep_location_mapping | 1 | 4,216 | 103,945 | 0 | none |
| master_ff_attendance_records.sql | 400,845,822 | master_ff_attendance_records | 387 | 3,264,185 | 1,038,085 | 0 | none |
| master_ff_route_mapping.sql | 2,200,271 | master_ff_route_mapping | 3 | 23,850 | 1,035,361 | 0 | none |
| master_field_forces.sql | 1,430,423 | master_field_forces | 2 | 8,078 | 1,040,508 | 54 | none |
| master_geo_config.sql | 104,358,829 | master_geo_config | 101 | 747,816 | 1,039,149 | 226 | none |
| master_locations.sql | 69,931 | master_locations | 1 | 654 | 67,476 | 0 | none |
| master_outlet_classifications.sql | 148,775,333 | master_outlet_classifications | 144 | 1,783,319 | 1,034,347 | 0 | none |
| master_outlet_section_mapping.sql | 95,849,180 | master_outlet_section_mapping | 93 | 979,981 | 1,036,255 | 226 | none |
| master_outlets.sql | 147,323,685 | master_outlets | 142 | 980,274 | 1,039,915 | 20,243 | none |
| master_price_group.sql | 3,035 | master_price_group | 1 | 5 | 715 | 0 | none |
| master_price_list.sql | 29,114 | master_price_list | 1 | 308 | 26,971 | 0 | none |
| master_product_classifications.sql | 8,948 | master_product_classifications | 1 | 60 | 6,262 | 0 | none |
| master_promotion.sql | 536,610 | master_promotion | 1 | 1,154 | 533,159 | 263,589 | none |
| master_routes.sql | 1,463,466 | master_routes | 2 | 14,524 | 1,036,112 | 2 | none |
| master_section_configuration.sql | 4,215 | master_section_configuration | 1 | 11 | 1,612 | 0 | none |
| master_sections.sql | 1,830,788 | master_sections | 2 | 14,524 | 1,038,176 | 0 | none |
| master_sku.sql | 8,760 | master_sku | 1 | 42 | 5,601 | 0 | none |
| master_sr_targe_configuration.sql | 502,248 | master_sr_targe_configuration | 1 | 2,923 | 499,252 | 0 | none |
| master_sr_target_scope.sql | 76,244,953 | master_sr_target_scope | 74 | 1,043,265 | 1,032,661 | 0 | none |
| trans_by_outlet_promotion_data.sql | 3,794,410,171 | trans_by_outlet_promotion_data | 3,663 | 38,476,448 | 1,036,298 | 9,398 | none |
| trans_sales_by_outlet.sql | 16,389,497,991 | trans_sales_by_outlet | 15,779 | 122,210,777 | 1,039,080 | 26,178 | none |
| trans_section_summary.sql | 266,016,608 | trans_section_summary | 256 | 1,844,255 | 1,039,379 | 0 | none |
| **26 files** | **52,492,147,107** (52.49 GB, 48.89 GiB) | | | **260,983,706** | | | |

Dump tool and server (from the file header comments): MySQL dump 10.13 Distrib 8.0.46, for Linux (x86_64); Server version 8.0.28.
Statement kinds outside INSERT, all files: DROP TABLE 26, CREATE TABLE 26. Byte-order marks: none.
INSERT statements carry no column list (`INSERT INTO t VALUES (...)`, extended form), so the column order of the `CREATE TABLE` is the load order.

## Tables

### live_geo_data_by_outlets

Rows 89,451,038; 45 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=233736907 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | yes | NULL |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | section_id | int | no |  |  |  |
| 5 | outlet_id | int | no |  |  |  |
| 6 | outlet_code | varchar(16) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | ff_id | int | yes | NULL |  |  |
| 8 | date | date | no |  |  |  |
| 9 | latitude | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 10 | longitude | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 11 | allowable_distance | decimal(10,0) | yes | NULL |  |  |
| 12 | distance | decimal(10,2) | yes | NULL |  |  |
| 13 | accuracy | decimal(20,0) | yes | NULL |  |  |
| 14 | geo_validation | int | yes | NULL |  |  |
| 15 | photo_validation | int | yes | NULL |  |  |
| 16 | reasoning | int | yes | NULL |  | 1=Internet Issue, 2 = Location change |
| 17 | image_url | varchar(255) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 18 | status | tinyint | yes | '3' |  | 3 = Sale position, 4= Outlet Position without sale |
| 19 | altitude | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 20 | altitudeAccuracy | decimal(10,0) | yes | NULL |  |  |
| 21 | heading | decimal(10,0) | yes | NULL |  |  |
| 22 | speed | decimal(10,0) | yes | NULL |  |  |
| 23 | internet_speed | decimal(10,4) | yes | NULL |  |  |
| 24 | connection_type | varchar(10) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 25 | capture_time | datetime | yes | NULL |  |  |
| 26 | others_plugin_info | json | yes | NULL |  |  |
| 27 | location_remark | text | yes |  | utf8mb4/utf8mb4_general_ci | **PII** |
| 28 | print_time_lat | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 29 | print_time_long | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 30 | print_time_location_remark | text | yes |  | utf8mb4/utf8mb4_general_ci | **PII** |
| 31 | is_zero_sale | tinyint | yes | NULL |  |  |
| 32 | sale_status | varchar(255) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 33 | is_mock | tinyint | yes | NULL |  |  |
| 34 | provider | varchar(255) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 35 | base_lat | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 36 | base_long | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci | **PII** |
| 37 | zero_sale_reason_id | int | yes | NULL |  |  |
| 38 | zero_sale_reason | varchar(255) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 39 | net_bar_count | int | yes | NULL |  |  |
| 40 | data_connection | tinyint | yes | NULL |  |  |
| 41 | printer_connected | tinyint | yes | '0' |  |  |
| 42 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 43 | created_by | int | yes | '999' |  |  |
| 44 | updated_by | int | yes | NULL |  |  |
| 45 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `date` (`date`,`dep_id`)`

### master_category

Rows 75; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=143 DEFAULT CHARSET=utf8mb3`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | yes | NULL |  |  |
| 3 | parent | int | no | '0' |  |  |
| 4 | type | int | no | '0' |  |  |
| 5 | slug | varchar(200) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | display_label | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | sort | decimal(4,2) | yes | NULL |  |  |
| 8 | status | int | no | '1' |  |  |
| 9 | created_by | int | yes | NULL |  |  |
| 10 | updated_by | int | yes | NULL |  |  |
| 11 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 12 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`

### master_clusters

Rows 130,868; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1002182 DEFAULT CHARSET=utf8mb3`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | cluster_type_id | int | yes | NULL |  |  |
| 3 | sbu_id | json | no |  |  |  |
| 4 | dep_id | int | no |  |  |  |
| 5 | section_id | int | yes | NULL |  |  |
| 6 | slug | varchar(200) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | display_label | varchar(200) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 8 | status | int | no | '1' |  |  |
| 9 | created_by | int | yes | NULL |  |  |
| 10 | updated_by | int | yes | NULL |  |  |
| 11 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 12 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `dep_id` (`dep_id`)`

### master_dep

Rows 1,056; 20 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=6807 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | code | int | yes | NULL |  |  |
| 3 | sbu_id | json | yes | NULL |  |  |
| 4 | parent_location_id | int | no |  |  |  |
| 5 | name | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 6 | display_name | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | tin | varchar(30) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 8 | address | text | yes |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 9 | email | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 10 | contact_no | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 11 | trade_license_no | varchar(20) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 12 | sales_date | date | yes | NULL |  |  |
| 13 | stock_start_date | date | no | '2019-12-28' |  |  |
| 14 | skus | json | yes | NULL |  |  |
| 15 | sort | int | yes | NULL |  |  |
| 16 | status | int | no | '1' |  |  |
| 17 | created_by | int | no | '999' |  | 999=>Manual Entry |
| 18 | updated_by | int | yes | NULL |  |  |
| 19 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 20 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `dep_parent_location_id` (`parent_location_id`)`

### master_dep_location_mapping

Rows 4,216; 6 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=4820 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | location_type | int | no |  |  |  |
| 5 | location_id | int | no |  |  |  |
| 6 | status | tinyint(1) | no | '1' |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `location_type` (`location_type`,`dep_id`)`

### master_ff_attendance_records

Rows 3,264,185; 11 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=5945258 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | ff_id | int | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | lat | decimal(10,8) | yes | NULL |  | **PII** |
| 5 | lon | decimal(11,8) | yes | NULL |  | **PII** |
| 6 | sales_date | date | no |  |  |  |
| 7 | action_type | enum('check_in','check_out') | no |  | utf8mb4/utf8mb4_general_ci |  |
| 8 | created_by | int | yes | NULL |  |  |
| 9 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 10 | updated_by | int | yes | NULL |  |  |
| 11 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `idx_ff_id_sales_date` (`ff_id`,`sales_date`)`; `KEY `idx_ff_id` (`ff_id`)`; `KEY `idx_sales_date` (`sales_date`)`; `KEY `idx_action_type` (`action_type`)`

### master_ff_route_mapping

Rows 23,850; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=23871 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | yes | NULL |  |  |
| 3 | field_force_id | int | no |  |  |  |
| 4 | field_force_type | int | yes | NULL |  |  |
| 5 | route_id | int | no |  |  |  |
| 6 | start_date | date | no |  |  |  |
| 7 | end_date | date | no |  |  |  |
| 8 | status | tinyint(1) | no | '1' |  |  |
| 9 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 10 | created_by | int | no | '999' |  | 999 = manual Entry |
| 11 | updated_at | timestamp | yes | NULL |  | on update now |
| 12 | updated_by | int | yes | NULL |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `route_id` (`route_id`)`; `KEY `field_force_type` (`field_force_type`)`

### master_field_forces

Rows 8,078; 24 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=14100 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | code | int | yes | NULL |  |  |
| 3 | sbu_id | json | yes | NULL |  |  |
| 4 | dep_id | int | yes | NULL |  |  |
| 5 | fullname | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 6 | email | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 7 | password | varchar(100) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 8 | web_password | varchar(100) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 9 | username | varchar(12) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 10 | contact_no | varchar(31) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 11 | nid | bigint | yes | NULL |  | **PII** |
| 12 | visiting_frequency | enum('1','2') | no | '1' | utf8mb4/utf8mb4_0900_ai_ci | 1= Fixed Frequency, 2=Dynamic by calendar frequency |
| 13 | user_type | int | no | '41' |  |  |
| 14 | sync_enable | tinyint | no | '0' |  |  |
| 15 | otp_enable | tinyint | no | '0' |  |  |
| 16 | data_backup_enable | tinyint | no | '0' |  |  |
| 17 | can_fetch_apps | tinyint | no | '0' |  |  |
| 18 | sim_binding_enable | tinyint | no | '0' |  |  |
| 19 | status | tinyint | no | '1' |  |  |
| 20 | created_by | int | no | '999' |  | 999 = Manual Entry |
| 21 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 22 | updated_by | int | yes | NULL |  |  |
| 23 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |
| 24 | deleted_at | timestamp | yes | NULL |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `user_type` (`user_type`)`

### master_geo_config

Rows 747,816; 15 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=4288778 DEFAULT CHARSET=latin1`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | outlet_id | int | yes | NULL |  |  |
| 3 | outlet_code | varchar(15) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 4 | dep_id | int | yes | NULL |  |  |
| 5 | section_id | int | yes | NULL |  |  |
| 6 | latitude | double(16,9) | yes | NULL |  | **PII** |
| 7 | longitude | double(16,9) | yes | NULL |  | **PII** |
| 8 | allowable_distance | float | yes | '100' |  |  |
| 9 | override_allowed_distance | float(16,9) | yes | '1000.000000000' |  |  |
| 10 | reasoning_check | int | yes | '1' |  | 1 = Check Manual Override; 0= No Check |
| 11 | status | int | yes | '1' |  | 1= Active; 0= Disable |
| 12 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 13 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |
| 14 | created_by | int | yes | NULL |  |  |
| 15 | updated_by | int | yes | NULL |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `dpid` (`dep_id`)`

### master_locations

Rows 654; 13 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1426 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | code | int | no |  |  |  |
| 3 | sbu_id | json | yes | NULL |  |  |
| 4 | location_type | int | no |  |  |  |
| 5 | parent_id | int | yes | NULL |  |  |
| 6 | slug | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | sort | float(5,2) | yes | '1.00' |  |  |
| 8 | status | tinyint | yes | NULL |  |  |
| 9 | oneview_enable | tinyint | yes | '1' |  |  |
| 10 | created_by | int | yes | '999' |  |  |
| 11 | updated_by | int | yes | NULL |  |  |
| 12 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 13 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `master_location_type_fk` (`location_type`)`

### master_outlet_classifications

Rows 1,783,319; 10 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1788336 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | yes | NULL |  |  |
| 3 | outlet_id | int | yes | NULL |  |  |
| 4 | category_type | int | yes | NULL |  |  |
| 5 | category_id | int | yes | NULL |  |  |
| 6 | status | int | yes | '1' |  |  |
| 7 | created_by | int | yes | '999' |  |  |
| 8 | updated_by | int | yes | NULL |  |  |
| 9 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 10 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `category_type` (`category_type`)`; `KEY `outlet_id` (`outlet_id`)`

### master_outlet_section_mapping

Rows 979,981; 11 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=985061 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | yes | NULL |  |  |
| 3 | outlet_id | int | yes | NULL |  |  |
| 4 | outlet_code | varchar(16) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 5 | section_id | int | yes | NULL |  |  |
| 6 | dep_id | int | yes | NULL |  |  |
| 7 | status | int | yes | NULL |  |  |
| 8 | created_by | int | yes | '999' |  |  |
| 9 | updated_by | int | yes | NULL |  |  |
| 10 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 11 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `dep_id` (`dep_id`)`

### master_outlets

Rows 980,274; 20 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=986257 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | name | varchar(70) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 3 | owner_name | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 4 | contact_number | varchar(30) | no |  | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 5 | address | varchar(255) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 6 | nid | varchar(25) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 7 | tin | varchar(25) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 8 | trade_license | varchar(25) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | **PII** |
| 9 | outlet_code | varchar(20) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 10 | platform_code | varchar(20) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 11 | platform_type | varchar(20) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 12 | cluster_type | int | yes | NULL |  |  |
| 13 | cluster_id | int | yes | NULL |  |  |
| 14 | price_group | int | yes | NULL |  |  |
| 15 | manufacturer_id | int | no | '1' |  |  |
| 16 | status | tinyint(1) | no | '1' |  |  |
| 17 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 18 | created_by | int | no | '999' |  | 999 => Manual Input |
| 19 | updated_at | datetime | yes | NULL |  | on update now |
| 20 | updated_by | int | yes | NULL |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `contact_number` (`contact_number`)`

### master_price_group

Rows 5; 10 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=6 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | json | yes | NULL |  |  |
| 3 | price_group_name | varchar(20) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 4 | description | varchar(100) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 5 | status | tinyint(1) | no | '1' |  |  |
| 6 | created_by | int | yes | '999' |  |  |
| 7 | updated_by | int | yes | NULL |  |  |
| 8 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 9 | updated_at | timestamp | yes | NULL |  | on update now |
| 10 | deleted_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`

### master_price_list

Rows 308; 8 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=373 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | price_group_id | int | no |  |  |  |
| 4 | sku_id | int | no |  |  |  |
| 5 | price | decimal(10,3) | no |  |  |  |
| 6 | start_datetime | datetime | no |  |  |  |
| 7 | end_datetime | datetime | no |  |  |  |
| 8 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |

Keys: `PRIMARY KEY (`id`)`

### master_product_classifications

Rows 60; 13 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=62 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | yes | NULL |  |  |
| 3 | parent | int | no | '0' |  |  |
| 4 | type | int | no | '0' |  |  |
| 5 | slug | varchar(200) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | display_label | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | sales_enable | tinyint | no | '1' |  |  |
| 8 | status | int | no | '1' |  |  |
| 9 | sort | float(6,2) | yes | NULL |  |  |
| 10 | created_by | int | yes | NULL |  |  |
| 11 | updated_by | int | yes | NULL |  |  |
| 12 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 13 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `project_id` (`sbu_id`)`; `KEY `master_product_classifications_product_type` (`type`)`

### master_promotion

Rows 1,154; 26 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1955 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | title | text | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 4 | description | text | yes |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 5 | category | enum('Cigarette','Bidi','Lighter','Match') | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | start_date | date | no |  |  |  |
| 7 | end_date | date | no |  |  |  |
| 8 | group_id | int | yes | NULL |  |  |
| 9 | type | enum('Combo','Normal','Entire Memo','Multi Buy','Qps','Pack Redemption','Campaign') | no | 'Normal' | utf8mb4/utf8mb4_0900_ai_ci |  |
| 10 | modality | text | yes |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 11 | is_dependency | tinyint | yes | '0' |  |  |
| 12 | enable_cap | int | yes | NULL |  |  |
| 13 | global_capping | int | yes | '0' |  |  |
| 14 | global_capping_type | varchar(20) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 15 | global_capping_value | double(20,4) | yes | '0.0000' |  |  |
| 16 | print_cap | int | yes | NULL |  |  |
| 17 | cap_reset | varchar(10) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | Ex: Daily/Weekly/Monthly |
| 18 | onetime_discount | int | yes | NULL |  |  |
| 19 | is_memo_preview | int | yes | '0' |  |  |
| 20 | memo_preview_title | varchar(255) | yes | NULL |  |  |
| 21 | status | int | no | '1' |  |  |
| 22 | created_by | int | yes | NULL |  |  |
| 23 | updated_by | int | yes | NULL |  |  |
| 24 | created_at | datetime | yes | CURRENT_TIMESTAMP |  |  |
| 25 | updated_at | datetime | yes | NULL |  | on update now |
| 26 | deleted_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `idx_master_promotion_dates` (`start_date`,`end_date`)`; `KEY `status` (`status`)`

### master_routes

Rows 14,524; 14 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=502188 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | code | int | no |  |  |  |
| 3 | sbu_id | json | no |  |  |  |
| 4 | dep_id | int | no |  |  |  |
| 5 | type | int | yes | '41' |  |  |
| 6 | slug | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | status | int | no | '0' |  |  |
| 8 | is_multi_route_active | int | yes | NULL |  |  |
| 9 | strike | tinyint(1) | yes | '1' |  |  |
| 10 | sort | float | yes | NULL |  |  |
| 11 | created_by | int | no | '999' |  | 999=>Manual Entry |
| 12 | updated_by | int | yes | NULL |  |  |
| 13 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 14 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `parent_id` (`dep_id`)`

### master_section_configuration

Rows 11; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=562 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | slug | varchar(20) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 4 | frequency | int | yes | NULL |  |  |
| 5 | frequency_type | enum('Fixed','Calendar') | no | 'Fixed' | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | active_days | json | no |  |  |  |
| 7 | total_working_days | int | yes | NULL |  |  |
| 8 | status | int | no | '1' |  |  |
| 9 | created_by | int | no | '999' |  | 999=> Manual Entry |
| 10 | updated_by | int | yes | NULL |  |  |
| 11 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 12 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `project_id` (`sbu_id`)`

### master_sections

Rows 14,524; 17 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=14535 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | code | int | yes | NULL |  |  |
| 3 | sbu_id | json | yes | NULL |  |  |
| 4 | dep_id | int | no |  |  |  |
| 5 | section_code | varchar(15) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | depid-routeid-sectionid |
| 6 | section_config_id | int | no |  |  |  |
| 7 | route_id | int | no |  |  |  |
| 8 | strike | int | yes | '1' |  |  |
| 9 | effective_startdate | date | no |  |  |  |
| 10 | effective_enddate | date | no |  |  |  |
| 11 | is_pda | tinyint(1) | yes | '1' |  |  |
| 12 | sort | int | yes | NULL |  |  |
| 13 | status | int | no | '0' |  |  |
| 14 | created_by | int | no | '999' |  | 999=>Manual Entry |
| 15 | updated_by | int | yes | NULL |  |  |
| 16 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 17 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `dep_id` (`dep_id`)`

### master_sku

Rows 42; 21 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=44 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='product_type = > id from category table\r\n1=sku\r\n2=brand\r\n3=family\r\n4=segment'`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | type | int | no |  |  |  |
| 4 | parent_id | int | no |  |  |  |
| 5 | name | varchar(50) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | short_name | varchar(30) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | description | varchar(50) | yes | NULL | utf8mb4/utf8mb4_general_ci |  |
| 8 | color_code | varchar(20) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 9 | material_code | varchar(15) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 10 | sort | float(6,2) | no |  |  |  |
| 11 | pack_type | int | no |  |  |  |
| 12 | pack_size | int | no |  |  |  |
| 13 | sales_enable | tinyint | no | '1' |  |  |
| 14 | report_enable | tinyint | no | '1' |  |  |
| 15 | shipment_enable | tinyint | no | '1' |  |  |
| 16 | oneview_enable | tinyint | no |  |  |  |
| 17 | status | tinyint | no | '1' |  |  |
| 18 | created_by | int | yes | NULL |  |  |
| 19 | updated_by | int | yes | NULL |  |  |
| 20 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 21 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `project_id` (`sbu_id`)`; `KEY `product_parent_id` (`parent_id`)`; `KEY `pack_size_id` (`pack_type`)`; `KEY `pack_type_id` (`pack_size`)`

### master_sr_targe_configuration

Rows 2,923; 16 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=4128 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | config_name | varchar(255) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 3 | description | text | yes |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 4 | sbu_id | int | no |  |  |  |
| 5 | ff_type | enum('sr','ss','sm') | no | 'sr' | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | product_type | enum('segment','variant','brand','sku') | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | target_type | enum('stt','total','memo','bcp','strike_rate','geo','placement','repeat_memo') | yes | 'stt' | utf8mb4/utf8mb4_0900_ai_ci |  |
| 8 | territory_id | int | yes | NULL |  |  |
| 9 | start_date | date | no |  |  |  |
| 10 | end_date | date | no |  |  |  |
| 11 | target_method | enum('daily','weekly','monthly','custom') | yes | 'monthly' | utf8mb4/utf8mb4_0900_ai_ci |  |
| 12 | status | int | no | '2' |  |  |
| 13 | created_by | int | no | '999' |  |  |
| 14 | approval_user_type | int | yes | '4' |  |  |
| 15 | created_at | datetime | yes | CURRENT_TIMESTAMP |  |  |
| 16 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`

### master_sr_target_scope

Rows 1,043,265; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1367175 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | configuration_id | int | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | section_id | int | no |  |  |  |
| 5 | ff_id | int | yes | NULL |  |  |
| 6 | category_id | int | yes | NULL |  |  |
| 7 | product_id | int | yes | NULL |  |  |
| 8 | target | int | no |  |  |  |
| 9 | status | int | no | '1' |  |  |
| 10 | created_by | int | yes | '999' |  |  |
| 11 | created_at | datetime | yes | CURRENT_TIMESTAMP |  |  |
| 12 | updated_at | datetime | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `configuration_id` (`configuration_id`)`; `KEY `dep_id` (`dep_id`)`

### trans_by_outlet_promotion_data

Rows 38,476,448; 12 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=55070204 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | section_id | int | no |  |  |  |
| 5 | ff_id | varchar(10) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 6 | outlet_id | int | yes | NULL |  |  |
| 7 | outlet_code | varchar(50) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 8 | date | date | no |  |  |  |
| 9 | promotion_id | int | no |  |  |  |
| 10 | volume | int | yes | NULL |  |  |
| 11 | value | double(15,6) | yes | NULL |  |  |
| 12 | created_at | datetime | yes | CURRENT_TIMESTAMP |  |  |

Keys: `PRIMARY KEY (`id`)`; `KEY `dep_id` (`dep_id`)`; `KEY `date` (`date`)`; `KEY `promotion_id` (`promotion_id`)`

### trans_sales_by_outlet

Rows 122,210,777; 16 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=128269381 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | bigint unsigned | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | ff_id | int | no |  |  |  |
| 5 | section_id | int | no |  |  |  |
| 6 | section_code | varchar(5) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci |  |
| 7 | outlet_id | int | no |  |  |  |
| 8 | outlet_code | varchar(16) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 9 | sku_id | int | no |  |  |  |
| 10 | volume | int | no |  |  |  |
| 11 | unit_price | double(10,4) | no |  |  |  |
| 12 | total_price | double(16,4) | yes | '0.0000' |  |  |
| 13 | date | date | no |  |  |  |
| 14 | sales_datetime | datetime | yes | NULL |  |  |
| 15 | created_at | timestamp | no | CURRENT_TIMESTAMP |  |  |
| 16 | updated_at | timestamp | yes | NULL |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `KEY `date` (`date`)`; `KEY `dep_id` (`dep_id`)`; `KEY `section_id` (`section_id`)`; `KEY `sbu_id` (`ff_id`)`; `KEY `outlet_id` (`outlet_id`)`

### trans_section_summary

Rows 1,844,255; 19 columns; table options: `ENGINE=InnoDB AUTO_INCREMENT=1915335 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`

| # | Column | Type | Null | Default | Charset/collation | Notes |
|---:|---|---|---|---|---|---|
| 1 | id | int | no |  |  | auto_increment |
| 2 | sbu_id | int | no |  |  |  |
| 3 | dep_id | int | no |  |  |  |
| 4 | ff_id | varchar(10) | yes | NULL |  |  |
| 5 | section_id | int | no |  |  |  |
| 6 | date | date | no |  |  |  |
| 7 | target_outlet | int | no |  |  |  |
| 8 | visited | int | no |  |  |  |
| 9 | is_multi_routing | tinyint(1) | yes | NULL |  |  |
| 10 | total_volume | int | yes | NULL |  |  |
| 11 | total_value | double(20,4) | yes | NULL |  |  |
| 12 | successfull_call | int | yes | NULL |  |  |
| 13 | sales_type | varchar(20) | yes | NULL | utf8mb4/utf8mb4_0900_ai_ci | Online / Offline |
| 14 | total_geo_validation | int | yes | NULL |  |  |
| 15 | apps_version | varchar(20) | no |  | utf8mb4/utf8mb4_0900_ai_ci |  |
| 16 | created_by | int | yes | NULL |  |  |
| 17 | created_at | timestamp | yes | CURRENT_TIMESTAMP |  |  |
| 18 | updated_by | int | yes | NULL |  |  |
| 19 | updated_at | timestamp | yes | CURRENT_TIMESTAMP |  | on update now |

Keys: `PRIMARY KEY (`id`)`; `UNIQUE KEY `unique_key` (`sbu_id`,`dep_id`,`ff_id`,`section_id`,`date`)`; `KEY `index` (`sbu_id`,`dep_id`,`date`)`

