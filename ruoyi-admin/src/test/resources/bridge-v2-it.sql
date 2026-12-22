-- 只在一次性 MySQL 测试库中创建接口用到的表，不加载应用连接配置。
create table sys_dict_data (
    dict_code bigint auto_increment primary key, dict_sort int default 1, dict_label varchar(64), dict_value varchar(64) character set utf8mb4 collate utf8mb4_general_ci,
    dict_type varchar(64), status char(1) default '0', css_class varchar(64), list_class varchar(64),
    is_default char(1), create_by varchar(64), create_time datetime, remark varchar(128)
);
insert into sys_dict_data (dict_label,dict_value,dict_type) values
 ('国道234','G234','bi_buildeing_line'), ('未使用线路','unused','bi_buildeing_line');

create table bi_building (
    id bigint auto_increment primary key, name varchar(100), line varchar(64) character set utf8mb4 collate utf8mb4_0900_ai_ci, is_leaf char(1), status char(1) default '0',
    del_flag char(1) default '0', longitude decimal, latitude decimal, altitude decimal, address varchar(200), area varchar(100),
    admin_dept varchar(100), weight decimal, video_feed varchar(255), root_object_id bigint, root_property_id bigint,
    remark varchar(500), create_by varchar(64), create_time datetime, update_by varchar(64), update_time datetime,
    index(line,name), index(root_object_id)
);
create table bi_object (
    id bigint auto_increment primary key, parent_id bigint, ancestors varchar(500), order_num int, name varchar(100),
    status char(1), del_flag char(1) default '0', create_by varchar(64), create_time datetime,
    update_by varchar(64), update_time datetime, index(parent_id)
);
create table bi_property (
    id bigint auto_increment primary key, parent_id bigint, ancestors varchar(500), order_num int, name varchar(100),
    value varchar(500), create_by varchar(64), create_time datetime, update_by varchar(64), update_time datetime, index(parent_id)
);
create table bi_task (
    id bigint auto_increment primary key, building_id bigint, del_flag char(1) default '0', index(building_id)
);
create table bi_attachment (
    id bigint auto_increment primary key, name varchar(100), subject_id bigint, type int, minio_id bigint, thumb_minio_id bigint,
    remark varchar(500), create_by varchar(64), create_time datetime, update_by varchar(64), update_time datetime
);
create table bi_file_map (
    id int auto_increment primary key, oldName varchar(255), newName varchar(255), createBy varchar(64), createTime datetime,
    updateTime datetime, fileType varchar(50)
);
