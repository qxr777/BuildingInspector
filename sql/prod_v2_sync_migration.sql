-- ================================================================================
-- 生产环境 V2 离线同步精简迁移脚本（幂等，MySQL 8.0）
-- 脚本名：sql/prod_v2_sync_migration.sql
-- 唯一权威 DDL 迁移脚本（对比生产 sql/bi_schema.sql 与当前 bi-api/bi-biz 代码）
--
-- 包含内容（仅当前代码实际读写的部分）：
--   [1] 新增表 17 张（同步基础 4 + 新规范结构/构件 5 + 字典关联 5 + 人工判定 3）
--   [2] 存量表加字段 11 张（共 52 列；除 bi_disease_type.scale_type 外均 NULL、无 DEFAULT、无 AFTER，走 INSTANT）
--   [3] 存量表索引变更 4 处 + offline_uuid 查询索引 7 处（普通非唯一索引）
--
-- 已剥离（当前代码零引用 / 测试环境历史收敛逻辑）：
--   - 零引用新表 5 张：bi_span_evaluation（及覆盖留痕 5 列/unit_id/uk_task_span）、
--     bi_building_package、bi_assess_element_result、bi_assess_unit_result、bi_assess_bridge_result
--   - 测试环境遗留 DROP 语句：bi_v2_*、bi_bridge_evaluation、bi_disease_position、bi_span_component_part
--   - 测试环境固定 id 种子清理 DELETE（900001~900021、910001~910015）
--
-- 无需修改：
--   - bi_file_map（newname 为 varchar(255)，直接兼容 V2 OSS 直传的 oss:// 前缀）
--
-- ⚠ 执行前注意：
--   1. 请先备份生产库，并在低峰期执行；
--   2. bi_disease_type 删除旧单列唯一索引 bi_disease_type_code_uindex，改为联合唯一 (code, std_version)，
--      执行前确认旧 V1/Web 端没有依赖 code 单独唯一的查重或 ON DUPLICATE KEY UPDATE；
--   3. 上线后请另行执行存量 bi_building.offline_uuid 回填（见文末注释），以及按需导入
--      sql/20261014_std5230_seed.sql（5230 新规范字典与模板种子）。
-- ================================================================================

SET NAMES utf8mb4;

-- ================================================================================
-- 第一部分：幂等工具存储过程
-- ================================================================================
DROP PROCEDURE IF EXISTS `P_AddColumnIfNotExists`;
DROP PROCEDURE IF EXISTS `P_DropIndexIfExists`;
DROP PROCEDURE IF EXISTS `P_AddKeyIfNotExists`;

DELIMITER $$

CREATE PROCEDURE `P_AddColumnIfNotExists`(
    IN p_db   VARCHAR(64),
    IN p_tbl  VARCHAR(64),
    IN p_col  VARCHAR(64),
    IN p_def  TEXT
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
        WHERE TABLE_SCHEMA = p_db AND TABLE_NAME = p_tbl AND COLUMN_NAME = p_col
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_tbl, '` ADD COLUMN `', p_col, '` ', p_def);
        PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
END $$

CREATE PROCEDURE `P_DropIndexIfExists`(
    IN p_db   VARCHAR(64),
    IN p_tbl  VARCHAR(64),
    IN p_idx  VARCHAR(64)
)
BEGIN
    IF EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
        WHERE TABLE_SCHEMA = p_db AND TABLE_NAME = p_tbl AND INDEX_NAME = p_idx
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_tbl, '` DROP INDEX `', p_idx, '`');
        PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
END $$

CREATE PROCEDURE `P_AddKeyIfNotExists`(
    IN p_db      VARCHAR(64),
    IN p_tbl     VARCHAR(64),
    IN p_idx     VARCHAR(64),
    IN p_cols    VARCHAR(255),
    IN p_unique  VARCHAR(8)
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
        WHERE TABLE_SCHEMA = p_db AND TABLE_NAME = p_tbl AND INDEX_NAME = p_idx
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_tbl, '` ADD ', p_unique,
                          ' KEY `', p_idx, '` (', p_cols, ')');
        PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
END $$

DELIMITER ;

SET @db = DATABASE();

-- ================================================================================
-- 第二部分：新增表（17 张，当前代码实际引用）
-- ================================================================================

CREATE TABLE IF NOT EXISTS `bi_id_mapping` (
  `table_name` varchar(64) NOT NULL COMMENT '数据流经实体映射的基础表名',
  `offline_uuid` varchar(64) NOT NULL COMMENT '移动端或中间层分配的离线主键UUID',
  `server_id` bigint(20) NOT NULL COMMENT '服务端入库后的真实物理主键ID',
  `sync_uuid` varchar(64) DEFAULT NULL COMMENT '同步批次UUID(bi_sync_log.sync_uuid)',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '该映射关系的绑定时间',
  PRIMARY KEY (`table_name`, `offline_uuid`),
  KEY `idx_server_id` (`server_id`),
  KEY `idx_idm_sync_uuid` (`sync_uuid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='离线数据上行树状拓扑重解 ID 映射图';

CREATE TABLE IF NOT EXISTS `bi_sync_log` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '审计账本ID',
  `sync_uuid` varchar(64) DEFAULT NULL COMMENT '同步批次UUID',
  `user_id` bigint(20) DEFAULT NULL COMMENT '操作人ID',
  `status` int(11) DEFAULT '0' COMMENT '状态: 0=进行中, 1=成功, 2=失败',
  `client_info` varchar(255) DEFAULT NULL COMMENT '客户端信息(App版本,设备号等)',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '同步日志记录时间',
  `finish_time` datetime DEFAULT NULL COMMENT '同步完成时间',
  `remark` text COMMENT '同步详细结果/错误备注',
  PRIMARY KEY (`id`),
  KEY `idx_sync_uuid` (`sync_uuid`),
  KEY `idx_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='离线数据同步审计日志表';

CREATE TABLE IF NOT EXISTS `bi_user_sqlite` (
  `id`            BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id`       BIGINT NULL COMMENT '用户ID',
  `minio_id`      BIGINT NULL COMMENT 'SQLite文件MinIO ID',
  `package_time`  DATETIME NULL COMMENT '打包时间',
  `update_time`   DATETIME NULL COMMENT '更新时间',
  `package_size`  VARCHAR(32) NULL COMMENT '包大小(展示文本,如128 KB)',
  `del_flag`      CHAR(1) NOT NULL DEFAULT '0' COMMENT '删除标志(0存在 2删除)',
  `create_time`   DATETIME NULL COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_sqlite_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户SQLite文件引用';

CREATE TABLE IF NOT EXISTS `bi_file_upload_registry` (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `upload_uuid` VARCHAR(64) NOT NULL COMMENT '客户端为每次文件产出生成的幂等键(UUID,去横线32位)',
  `file_map_id` BIGINT NOT NULL COMMENT '原图 bi_file_map.id',
  `thumb_file_map_id` BIGINT DEFAULT NULL COMMENT '缩略图 bi_file_map.id(生成失败为NULL)',
  `original_name` VARCHAR(255) DEFAULT NULL COMMENT '客户端原始文件名',
  `file_size` BIGINT DEFAULT NULL COMMENT '原图字节数',
  `content_type` VARCHAR(100) DEFAULT NULL COMMENT 'MIME 类型',
  `user_id` BIGINT DEFAULT NULL COMMENT '上传用户ID',
  `create_by` VARCHAR(64) DEFAULT NULL COMMENT '上传账号',
  `create_time` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '登记时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_upload_registry_upload_uuid` (`upload_uuid`),
  KEY `idx_file_upload_registry_file_map_id` (`file_map_id`),
  KEY `idx_file_upload_registry_create_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通道A预上传幂等登记表(uploadUuid→minioId)';

CREATE TABLE IF NOT EXISTS `bi_span_element_part` (
  `id`            BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `element_id`  BIGINT NOT NULL COMMENT '构件ID(bi_element.id)',
  `span_id`       BIGINT NOT NULL COMMENT '桥跨节点ID(bi_object.id, node_type=SPAN)',
  `part_id`       BIGINT NOT NULL COMMENT '该构件在此跨内所属部件节点ID(bi_object.id, node_type=PART)',
  `element_uuid` VARCHAR(64) NULL COMMENT '构件离线UUID(bi_element.offline_uuid)',
  `span_uuid`      VARCHAR(64) NULL COMMENT '桥跨离线UUID(bi_object.offline_uuid, node_type=SPAN)',
  `part_uuid`      VARCHAR(64) NULL COMMENT '部件离线UUID(bi_object.offline_uuid, node_type=PART)',
  `is_shared`     TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否共用构件(相邻跨均计入,1=共用)',
  `offline_uuid`  VARCHAR(64) NULL COMMENT '离线记录唯一标识(UUID)',
  `is_offline_data` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=云端,1=离线生成',
  `offline_deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=正常,1=已删除',
  `create_by`     VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`   DATETIME NULL COMMENT '创建时间',
  `update_by`     VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`   DATETIME NULL COMMENT '更新时间',
  `remark`        VARCHAR(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_element_span_part` (`element_id`, `span_id`, `part_id`),
  KEY `idx_span` (`span_id`),
  KEY `idx_element` (`element_id`),
  KEY `idx_span_element_part_offline_uuid` (`offline_uuid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='构件-桥跨-部件映射(共用构件跨级部件锚定,服务BSCI评定)';

CREATE TABLE IF NOT EXISTS `bi_element` (
  `id`                      BIGINT NOT NULL AUTO_INCREMENT COMMENT '构件ID',
  `code`                    VARCHAR(100) NOT NULL COMMENT '构件编号',
  `name`                    VARCHAR(200) NOT NULL COMMENT '构件名称',
  `bi_object_id`            BIGINT DEFAULT NULL COMMENT '关联部件对象ID(bi_object.id,node_type=PART)',
  `material_durability_id`  BIGINT DEFAULT NULL COMMENT '材料耐久性分类ID(bi_material_durability.id;标准第4章EDDI按配筋混凝土/钢/圬工分类评定)',
  `status`                  CHAR(1) DEFAULT '0' COMMENT '构件状态(0正常 1停用)',
  `del_flag`                CHAR(1) DEFAULT '0' COMMENT '删除标志(0存在 2删除)',
  `remark`                  VARCHAR(500) DEFAULT NULL COMMENT '备注',
  `create_by`               VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`             DATETIME NULL COMMENT '创建时间',
  `update_by`               VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`             DATETIME NULL COMMENT '更新时间',
  `offline_uuid`            VARCHAR(64) DEFAULT NULL COMMENT '离线记录唯一标识(UUID)',
  `object_uuid`             VARCHAR(64) DEFAULT NULL COMMENT '关联结构物(部件)的offline_uuid',
  `is_offline_data`         TINYINT(1) DEFAULT NULL COMMENT '0=云端,1=离线生成',
  `offline_deleted`         TINYINT(1) DEFAULT NULL COMMENT '0=正常,1=已删除',
  PRIMARY KEY (`id`),
  KEY `idx_bi_object_id` (`bi_object_id`),
  KEY `idx_material_durability_id` (`material_durability_id`),
  KEY `idx_name` (`name`),
  KEY `idx_element_offline_uuid` (`offline_uuid`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='构件表(JTG/T 5230 桥梁构件element;与旧bi_component并存,旧表冻结)';

CREATE TABLE IF NOT EXISTS `bi_leaf_object` (
  `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code`            VARCHAR(100) NOT NULL COMMENT '叶子部件编码(对齐种子parts键,如slab/bearing/pierAbutment)',
  `name`            VARCHAR(200) NOT NULL COMMENT '叶子部件名称(如:支座/桥墩或桥台/墩台基础)',
  `structure_layer` VARCHAR(32) DEFAULT NULL COMMENT '所属结构层:deck桥面系/superstructure上部结构/substructure下部结构/ancillary附属构造(附录B结构列)',
  `order_num`       INT DEFAULT 0 COMMENT '显示顺序',
  `std_version`     VARCHAR(32) NOT NULL DEFAULT '5230-2026' COMMENT '所属标准版本',
  `status`          CHAR(1) DEFAULT '0' COMMENT '状态(0正常 1停用)',
  `del_flag`        CHAR(1) DEFAULT '0' COMMENT '删除标志(0存在 2删除)',
  `remark`          VARCHAR(500) DEFAULT NULL COMMENT '备注',
  `create_by`       VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`     DATETIME NULL COMMENT '创建时间',
  `update_by`       VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`     DATETIME NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_leaf_object_code_ver` (`code`, `std_version`),
  KEY `idx_structure_layer` (`structure_layer`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='叶子部件字典(附录B末端部件,跨桥型;桥型模板PART节点经5.5.9多对多表引用,旧bi_object.leaf_object_id单值列冻结)';

CREATE TABLE IF NOT EXISTS `bi_repair_strengthening_structure` (
  `id`          BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code`        VARCHAR(100) NOT NULL COMMENT '加固结构编码',
  `name`        VARCHAR(200) NOT NULL COMMENT '加固构造名称(标准13.2~13.5四类)',
  `order_num`   INT DEFAULT 0 COMMENT '显示顺序',
  `std_version` VARCHAR(32) NOT NULL DEFAULT '5230-2026' COMMENT '所属标准版本',
  `status`      CHAR(1) DEFAULT '0' COMMENT '状态(0正常 1停用)',
  `del_flag`    CHAR(1) DEFAULT '0' COMMENT '删除标志(0存在 2删除)',
  `remark`      VARCHAR(500) DEFAULT NULL COMMENT '备注',
  `create_by`   VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time` DATETIME NULL COMMENT '创建时间',
  `update_by`   VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time` DATETIME NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rss_code_ver` (`code`, `std_version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修加固结构字典(标准第13章)';

CREATE TABLE IF NOT EXISTS `bi_material_durability` (
  `id`          BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code`        VARCHAR(100) NOT NULL COMMENT '材料分类编码',
  `name`        VARCHAR(200) NOT NULL COMMENT '材料耐久性分类名称(配筋混凝土构件/钢构件/圬工构件,标准第4章)',
  `order_num`   INT DEFAULT 0 COMMENT '显示顺序',
  `std_version` VARCHAR(32) NOT NULL DEFAULT '5230-2026' COMMENT '所属标准版本',
  `status`      CHAR(1) DEFAULT '0' COMMENT '状态(0正常 1停用)',
  `del_flag`    CHAR(1) DEFAULT '0' COMMENT '删除标志(0存在 2删除)',
  `remark`      VARCHAR(500) DEFAULT NULL COMMENT '备注',
  `create_by`   VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time` DATETIME NULL COMMENT '创建时间',
  `update_by`   VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time` DATETIME NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_md_code_ver` (`code`, `std_version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='材料耐久性分类字典(标准第4章)';

CREATE TABLE IF NOT EXISTS `bi_lo_disease_type` (
  `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `leaf_object_id`  BIGINT NOT NULL COMMENT '叶子部件ID(bi_leaf_object.id)',
  `disease_type_id` BIGINT NOT NULL COMMENT '病害类型ID(bi_disease_type.id)',
  `create_time`     DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_lo_disease_type` (`leaf_object_id`, `disease_type_id`),
  KEY `idx_disease_type_id` (`disease_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='叶子部件-病害类型关联表';

CREATE TABLE IF NOT EXISTS `bi_lo_disease_position` (
  `id`             BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `leaf_object_id` BIGINT NOT NULL COMMENT '叶子部件ID(bi_leaf_object.id)',
  `position`       VARCHAR(200) NOT NULL COMMENT '病害位置字符串(如:腹板/顶板支点附近;不再引用位置字典)',
  `ref1`           VARCHAR(500) DEFAULT NULL COMMENT '参考面1候选字符串(多个候选以逗号分隔;如:顶面,底面,腹板)',
  `ref2`           VARCHAR(500) DEFAULT NULL COMMENT '参考面2候选字符串(多个候选以逗号分隔;如:上游侧,下游侧)',
  `create_time`    DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_lo_position` (`leaf_object_id`, `position`),
  KEY `idx_position` (`position`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='叶子部件-病害位置表(position位置字符串+参考面1/2候选)';

CREATE TABLE IF NOT EXISTS `bi_rss_disease_type` (
  `id`                                BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `repair_strengthening_structure_id` BIGINT NOT NULL COMMENT '维修加固结构ID(bi_repair_strengthening_structure.id)',
  `disease_type_id`                   BIGINT NOT NULL COMMENT '病害类型ID(bi_disease_type.id)',
  `create_time`                       DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rss_disease_type` (`repair_strengthening_structure_id`, `disease_type_id`),
  KEY `idx_disease_type_id` (`disease_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修加固结构-病害类型关联表';

CREATE TABLE IF NOT EXISTS `bi_md_disease_type` (
  `id`                     BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `material_durability_id` BIGINT NOT NULL COMMENT '材料耐久性分类ID(bi_material_durability.id)',
  `disease_type_id`        BIGINT NOT NULL COMMENT '病害类型ID(bi_disease_type.id)',
  `create_time`            DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_md_disease_type` (`material_durability_id`, `disease_type_id`),
  KEY `idx_disease_type_id` (`disease_type_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='材料耐久性-病害类型关联表';

CREATE TABLE IF NOT EXISTS `bi_template_object_leaf_object` (
  `id`                 BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `template_object_id` BIGINT NOT NULL COMMENT '模板PART节点ID(bi_template_object.id,node_type=PART)',
  `leaf_object_id`     BIGINT NOT NULL COMMENT '叶子部件ID(bi_leaf_object.id)',
  `create_time`        DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_template_leaf` (`template_object_id`, `leaf_object_id`),
  KEY `idx_leaf_object_id` (`leaf_object_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='桥型模板PART节点-叶子部件多对多绑定(随common.db下发)';

CREATE TABLE IF NOT EXISTS `bi_assess_manual_input` (
  `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `task_id`         BIGINT NOT NULL COMMENT '检测任务ID(bi_task.id)',
  `element_id`      BIGINT DEFAULT NULL COMMENT '构件ID(bi_element.id;服务端按element_uuid解析回填)',
  `element_uuid`    VARCHAR(64) NOT NULL COMMENT '构件离线UUID(bi_element.offline_uuid)',
  `eddi`            TINYINT DEFAULT NULL COMMENT '人工EDDI耐久性标度0/1/2(3.2.2,第4章;未提供按0)',
  `esdi_override`   TINYINT DEFAULT NULL COMMENT '人工ESDI结构性标度0~3(3.2.3;有值覆盖病害自动max)',
  `efi`             TINYINT DEFAULT NULL COMMENT '人工EFI功能标度0/1/2(3.2.4,第14章;未提供按0)',
  `eai`             TINYINT DEFAULT NULL COMMENT '人工EAI影响标度-1/0/1(3.2.5,第15章;仅主要构件可取非0)',
  `safety_affected` CHAR(1) DEFAULT NULL COMMENT '缺损是否影响桥梁安全(3.3.3;1=是,仅主要构件ECL4/5时触发覆盖)',
  `evidence`        VARCHAR(500) DEFAULT NULL COMMENT '判定依据/备注',
  `offline_uuid`    VARCHAR(64) DEFAULT NULL COMMENT '离线记录唯一标识(UUID)',
  `is_offline_data` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=云端,1=离线生成',
  `offline_deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=正常,1=已删除(同步物理删)',
  `create_by`       VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`     DATETIME DEFAULT NULL COMMENT '创建时间',
  `update_by`       VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`     DATETIME DEFAULT NULL COMMENT '更新时间',
  `remark`          VARCHAR(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_assess_manual_offline_uuid` (`offline_uuid`),
  UNIQUE KEY `uk_assess_manual_task_element` (`task_id`, `element_uuid`),
  KEY `idx_assess_manual_task` (`task_id`),
  KEY `idx_assess_manual_element_id` (`element_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='5230构件级人工判定录入(EDDI/ESDI/EFI/EAI/安全影响)';

CREATE TABLE IF NOT EXISTS `bi_assess_absent_mark` (
  `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `task_id`         BIGINT NOT NULL COMMENT '检测任务ID(bi_task.id)',
  `unit_id`         BIGINT DEFAULT NULL COMMENT '评定单元节点ID(bi_object.id,node_type=UNIT;NULL=全桥各单元)',
  `unit_uuid`       VARCHAR(64) DEFAULT NULL COMMENT '评定单元离线UUID(同步锚定,服务端解析回填unit_id)',
  `span_id`         BIGINT DEFAULT NULL COMMENT '桥跨节点ID(bi_object.id,node_type=SPAN;NULL=该单元各跨)',
  `span_uuid`       VARCHAR(64) DEFAULT NULL COMMENT '桥跨离线UUID(同步锚定,服务端解析回填span_id)',
  `part_key`        VARCHAR(64) NOT NULL COMMENT '应设未设部件键(模板partKey,如bearing/expansionJoint)',
  `layer_key`       VARCHAR(32) DEFAULT NULL COMMENT '所属结构层键(deck/superstructure/substructure/ancillary)',
  `evidence`        VARCHAR(500) DEFAULT NULL COMMENT '判定依据/备注',
  `offline_uuid`    VARCHAR(64) DEFAULT NULL COMMENT '离线记录唯一标识(UUID)',
  `is_offline_data` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=云端,1=离线生成',
  `offline_deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=正常,1=已删除(同步物理删)',
  `create_by`       VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`     DATETIME DEFAULT NULL COMMENT '创建时间',
  `update_by`       VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`     DATETIME DEFAULT NULL COMMENT '更新时间',
  `remark`          VARCHAR(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_assess_absent_offline_uuid` (`offline_uuid`),
  KEY `idx_assess_absent_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='5230应设未设部件标记(3.2.2-5,幻影件EDI=3)';

CREATE TABLE IF NOT EXISTS `bi_assess_single_control_mark` (
  `id`              BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `task_id`         BIGINT NOT NULL COMMENT '检测任务ID(bi_task.id)',
  `indicator_no`    TINYINT NOT NULL COMMENT '单项控制指标编号(1~16,对应3.4.5)',
  `hit`             CHAR(1) NOT NULL DEFAULT '1' COMMENT '是否命中(1=命中;未命中行可不录)',
  `span_id`         BIGINT DEFAULT NULL COMMENT '证据桥跨节点ID(可空)',
  `span_uuid`       VARCHAR(64) DEFAULT NULL COMMENT '证据桥跨离线UUID(同步锚定)',
  `element_id`      BIGINT DEFAULT NULL COMMENT '证据构件ID(可空)',
  `element_uuid`    VARCHAR(64) DEFAULT NULL COMMENT '证据构件离线UUID(同步锚定)',
  `evidence`        VARCHAR(500) DEFAULT NULL COMMENT '命中依据/描述',
  `offline_uuid`    VARCHAR(64) DEFAULT NULL COMMENT '离线记录唯一标识(UUID)',
  `is_offline_data` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=云端,1=离线生成',
  `offline_deleted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '0=正常,1=已删除(同步物理删)',
  `create_by`       VARCHAR(64) DEFAULT '' COMMENT '创建者',
  `create_time`     DATETIME DEFAULT NULL COMMENT '创建时间',
  `update_by`       VARCHAR(64) DEFAULT '' COMMENT '更新者',
  `update_time`     DATETIME DEFAULT NULL COMMENT '更新时间',
  `remark`          VARCHAR(500) DEFAULT NULL COMMENT '备注',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_assess_sc_offline_uuid` (`offline_uuid`),
  UNIQUE KEY `uk_assess_sc_task_indicator` (`task_id`, `indicator_no`),
  KEY `idx_assess_sc_task` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='5230单项控制指标命中标记(3.4.5十六项)';

-- ================================================================================
-- 第三部分：存量表加字段（11 张表，共 52 列）
-- ================================================================================

-- bi_object（12 列）
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'node_type',
    'VARCHAR(16) NULL COMMENT ''节点类型:ROOT/UNIT/SPAN/LAYER/PART/LEAF(结构对象末端)/LEGACY(旧数据占位,由代码层兜底)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'span_no',
    'INT NULL COMMENT ''跨号,从1起;仅SPAN及跨下节点有效,其余NULL''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'bridge_type',
    'VARCHAR(16) NULL COMMENT ''桥型代码(附录B B01~B21),UNIT级绑定,SPAN继承''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'gamma',
    'DECIMAL(6,4) NULL COMMENT ''结构层影响系数γ(附录B,含0.42/0.38非整值)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'omega',
    'INT NULL COMMENT ''部件权重ω(附录B,0~100整数,与旧weight隔离)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'props_json',
    'TEXT NULL COMMENT ''扩展属性JSON(共用墩/全桥性构件/待确认等标记);独立于旧props(附件属性)列''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'leaf_object_id',
    'BIGINT NULL COMMENT ''叶子部件字典ID(bi_leaf_object.id);仅node_type=PART节点绑定''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'is_main_component',
    'TINYINT(1) NULL COMMENT ''是否主要构件(1=主要,0=次要;仅node_type=PART有效;默认值由代码层按桥型规则main-parts.yml兜底)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'offline_uuid', 'VARCHAR(64) NULL COMMENT ''离线UUID-4,同步唯一标识''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'parent_uuid', 'VARCHAR(64) NULL COMMENT ''父节点offline_uuid(离线树父子引用统一用UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'is_offline_data', 'TINYINT(1) NULL COMMENT ''0=云端/下发,1=离线生成(可空走INSTANT,默认值由代码层兜底)''');
CALL P_AddColumnIfNotExists(@db, 'bi_object', 'offline_deleted', 'TINYINT(1) NULL COMMENT ''0=正常,1=已删除(可空走INSTANT)''');

-- bi_component（4 列）
CALL P_AddColumnIfNotExists(@db, 'bi_component', 'offline_uuid', 'VARCHAR(64) NULL COMMENT ''离线记录唯一标识(UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_component', 'object_uuid', 'VARCHAR(64) NULL COMMENT ''关联结构物(部件)的offline_uuid''');
CALL P_AddColumnIfNotExists(@db, 'bi_component', 'is_offline_data', 'TINYINT(1) NULL COMMENT ''0=云端,1=离线生成''');
CALL P_AddColumnIfNotExists(@db, 'bi_component', 'offline_deleted', 'TINYINT(1) NULL COMMENT ''0=正常,1=已删除''');

-- bi_disease（7 列）
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'offline_uuid', 'VARCHAR(64) NULL COMMENT ''离线记录唯一标识(UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'building_uuid', 'VARCHAR(64) NULL COMMENT ''关联桥梁的offline_uuid(离线包出包链使用)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'object_uuid', 'VARCHAR(64) NULL COMMENT ''关联结构物(部件)的offline_uuid''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'element_uuid', 'VARCHAR(64) NULL COMMENT ''关联构件的offline_uuid''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'leaf_object_id', 'BIGINT NULL COMMENT ''病害归属叶子部件ID(bi_leaf_object.id;PART多叶子时显式指定,旧链可空)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'is_offline_data', 'TINYINT(1) NULL COMMENT ''0=云端,1=离线生成''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease', 'offline_deleted', 'TINYINT(1) NULL COMMENT ''0=正常,1=已删除''');

-- bi_disease_detail（4 列）
CALL P_AddColumnIfNotExists(@db, 'bi_disease_detail', 'offline_uuid', 'VARCHAR(64) NULL COMMENT ''离线记录唯一标识(UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_detail', 'disease_uuid', 'VARCHAR(64) NULL COMMENT ''关联病害的offline_uuid''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_detail', 'is_offline_data', 'TINYINT(1) NULL COMMENT ''0=云端,1=离线生成''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_detail', 'offline_deleted', 'TINYINT(1) NULL COMMENT ''0=正常,1=已删除''');

-- bi_attachment（4 列）
CALL P_AddColumnIfNotExists(@db, 'bi_attachment', 'offline_uuid', 'VARCHAR(64) NULL COMMENT ''离线多媒体记录外标(UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_attachment', 'offline_subject_uuid', 'VARCHAR(64) NULL COMMENT ''被挂载主体(病害等)的offline_uuid''');
CALL P_AddColumnIfNotExists(@db, 'bi_attachment', 'is_offline_data', 'TINYINT(1) NULL COMMENT ''0=云端,1=离线生成''');
CALL P_AddColumnIfNotExists(@db, 'bi_attachment', 'offline_deleted', 'TINYINT(1) NULL COMMENT ''0=正常,1=已删除''');

-- bi_template_object（10 列）
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'weight',
    'DECIMAL(10,4) NULL COMMENT ''旧标准部件权重(历史兼容)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'impact_factor',
    'DECIMAL(10,4) NULL COMMENT ''旧标准影响系数Ƴ(历史兼容)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'category_i',
    'VARCHAR(50) NULL COMMENT ''类别(i)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'props',
    'VARCHAR(500) NULL COMMENT ''附加属性(JSON,存stdVersion/bridgeType)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'gamma',
    'DECIMAL(6,4) NULL COMMENT ''结构层影响系数γ(附录B按桥型,与bi_object.gamma对齐)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'omega',
    'INT NULL COMMENT ''部件权重ω(附录B,0~100整数,与bi_object.omega对齐)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'node_type',
    'VARCHAR(16) NULL COMMENT ''节点类型:ROOT(桥型模板根)/LAYER(结构层)/PART(部件);与bi_object.node_type同词汇''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'is_main_component',
    'TINYINT(1) NULL COMMENT ''是否主要构件(标准3.3.3,1=主要,0=次要;仅PART有效,按桥型区分)''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'std_version',
    'VARCHAR(32) NULL COMMENT ''所属标准版本;NULL视同旧标准H21-2011''');
CALL P_AddColumnIfNotExists(@db, 'bi_template_object', 'node_code',
    'VARCHAR(64) NULL COMMENT ''版本内自然键(版本内唯一)''');

-- bi_building（2 列）
CALL P_AddColumnIfNotExists(@db, 'bi_building', 'offline_uuid',
    'VARCHAR(64) NULL COMMENT ''离线记录唯一标识(UUID)''');
CALL P_AddColumnIfNotExists(@db, 'bi_building', 'new_root_object_id',
    'BIGINT NULL COMMENT ''新规范object树根节点ID(桥跨评定单元,node_type=UNIT),旧规范建筑为NULL''');

-- bi_project（1 列）
CALL P_AddColumnIfNotExists(@db, 'bi_project', 'std_version',
    'VARCHAR(32) NULL COMMENT ''规范版本:5230-2026(新)/H21-2011(旧),NULL视同旧规范''');

-- bi_task（1 列）
CALL P_AddColumnIfNotExists(@db, 'bi_task', 'std_version',
    'VARCHAR(32) NULL COMMENT ''规范版本:5230-2026(新)/H21-2011(旧),NULL视同旧规范''');

-- bi_disease_type（2 列）
CALL P_AddColumnIfNotExists(@db, 'bi_disease_type', 'std_version',
    'VARCHAR(32) NULL COMMENT ''所属标准版本:5230-2026/H21-2011;NULL视同旧标准H21-2011''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_type', 'scale_type',
    'VARCHAR(16) NOT NULL DEFAULT ''EDI'' COMMENT ''标度归属指数:EDI缺损状况/EFI功能状况/EAI影响状况;缺省EDI''');

-- bi_disease_scale（5 列）
CALL P_AddColumnIfNotExists(@db, 'bi_disease_scale', 'std_version',
    'VARCHAR(32) NULL COMMENT ''所属标准版本;NULL视同旧标准H21-2011''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_scale', 'metric_key',
    'VARCHAR(32) NULL COMMENT ''阈值度量键(如crack_width/depth/area_ratio)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_scale', 'value_lower',
    'DECIMAL(12,3) NULL COMMENT ''结构化区间下界(含)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_scale', 'value_upper',
    'DECIMAL(12,3) NULL COMMENT ''结构化区间上界(含)''');
CALL P_AddColumnIfNotExists(@db, 'bi_disease_scale', 'unit',
    'VARCHAR(16) NULL COMMENT ''度量单位(如mm)''');

-- ================================================================================
-- 第四部分：存量表索引变更（4 处 + 7 处 offline_uuid 普通索引）
-- ================================================================================

-- 4.1 bi_building：new_root_object_id 普通索引
CALL P_AddKeyIfNotExists(@db, 'bi_building', 'idx_new_root_object_id',
    '`new_root_object_id`', '');

-- 4.2 bi_attachment：offline_uuid 唯一索引（存量全 NULL，允许多个 NULL；先做幂等去重兜底）
DELETE t1 FROM `bi_attachment` t1
JOIN `bi_attachment` t2
  ON t1.`offline_uuid` = t2.`offline_uuid`
 AND t1.`offline_uuid` IS NOT NULL
 AND t1.`id` > t2.`id`;

CALL P_AddKeyIfNotExists(@db, 'bi_attachment', 'uk_attachment_offline_uuid',
    '`offline_uuid`', 'UNIQUE');

-- 4.3 bi_disease_type：替换单列 code 唯一索引为 (code, std_version) 联合唯一索引
CALL P_DropIndexIfExists(@db, 'bi_disease_type', 'bi_disease_type_code_uindex');
CALL P_AddKeyIfNotExists(@db, 'bi_disease_type', 'uk_disease_type_code_ver',
    '`code`, `std_version`', 'UNIQUE');

-- 4.4 bi_template_object：新增 (node_code, std_version) 联合唯一索引
CALL P_AddKeyIfNotExists(@db, 'bi_template_object', 'uk_template_nodecode_ver',
    '`node_code`, `std_version`', 'UNIQUE');

-- 4.5 V2 离线同步 offline_uuid 普通查询索引（解决按 offline_uuid 查重/反查全表扫描；
--     采用非唯一 KEY，确保对存量 NULL 或历史重复行 100% 安全，大表建议低峰期执行）
CALL P_AddKeyIfNotExists(@db, 'bi_object', 'idx_object_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_disease', 'idx_disease_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_disease_detail', 'idx_disease_detail_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_building', 'idx_building_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_component', 'idx_component_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_element', 'idx_element_offline_uuid',
    '`offline_uuid`', '');
CALL P_AddKeyIfNotExists(@db, 'bi_span_element_part', 'idx_span_element_part_offline_uuid',
    '`offline_uuid`', '');

-- ================================================================================
-- 第五部分：清理临时存储过程
-- ================================================================================
DROP PROCEDURE IF EXISTS `P_AddColumnIfNotExists`;
DROP PROCEDURE IF EXISTS `P_DropIndexIfExists`;
DROP PROCEDURE IF EXISTS `P_AddKeyIfNotExists`;

-- ================================================================================
-- 上线后人工操作参考（默认注释，确认后再执行）
-- ================================================================================
-- 1) 回填存量 bi_building.offline_uuid（否则 type=6 桥梁附件和 Disease.buildingUuid 反查会失败）：
-- UPDATE `bi_building`
--    SET `offline_uuid` = REPLACE(UUID(), '-', '')
--  WHERE `offline_uuid` IS NULL OR `offline_uuid` = '';
--
-- 2) 执行后校验：17 张新表应全部存在（返回 17）：
-- SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
--  WHERE TABLE_SCHEMA = DATABASE()
--    AND TABLE_NAME IN (
--      'bi_id_mapping','bi_sync_log','bi_user_sqlite','bi_file_upload_registry',
--      'bi_span_element_part','bi_element','bi_leaf_object',
--      'bi_repair_strengthening_structure','bi_material_durability',
--      'bi_lo_disease_type','bi_lo_disease_position',
--      'bi_rss_disease_type','bi_md_disease_type','bi_template_object_leaf_object',
--      'bi_assess_manual_input','bi_assess_absent_mark','bi_assess_single_control_mark'
--    );
--
-- 3) 执行后校验：存量表 4 处索引及 7 处 offline_uuid 普通索引应已生效：
-- SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) AS cols
--   FROM INFORMATION_SCHEMA.STATISTICS
--  WHERE TABLE_SCHEMA = DATABASE()
--    AND ((TABLE_NAME = 'bi_building' AND INDEX_NAME IN ('idx_new_root_object_id', 'idx_building_offline_uuid'))
--      OR (TABLE_NAME = 'bi_attachment' AND INDEX_NAME = 'uk_attachment_offline_uuid')
--      OR (TABLE_NAME = 'bi_disease_type' AND INDEX_NAME IN ('bi_disease_type_code_uindex', 'uk_disease_type_code_ver'))
--      OR (TABLE_NAME = 'bi_template_object' AND INDEX_NAME = 'uk_template_nodecode_ver')
--      OR (TABLE_NAME = 'bi_object' AND INDEX_NAME = 'idx_object_offline_uuid')
--      OR (TABLE_NAME = 'bi_disease' AND INDEX_NAME = 'idx_disease_offline_uuid')
--      OR (TABLE_NAME = 'bi_disease_detail' AND INDEX_NAME = 'idx_disease_detail_offline_uuid')
--      OR (TABLE_NAME = 'bi_component' AND INDEX_NAME = 'idx_component_offline_uuid')
--      OR (TABLE_NAME = 'bi_element' AND INDEX_NAME = 'idx_element_offline_uuid')
--      OR (TABLE_NAME = 'bi_span_element_part' AND INDEX_NAME = 'idx_span_element_part_offline_uuid'))
--  GROUP BY TABLE_NAME, INDEX_NAME, NON_UNIQUE;
--
-- 4) 若需启用 5230 新规范字典与模板种子，请另行执行剔除演示数据（第 11–12 节）后的
--    sql/20261014_std5230_seed.sql。
-- ============================== 精简生产迁移脚本结束 ==============================
