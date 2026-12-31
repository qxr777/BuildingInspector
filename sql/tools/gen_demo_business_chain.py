#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成 5230 种子第 12 节：5230 演示环境扩容业务链（零 YAML 依赖）。

规模：
  1. sys_user            1 个专用演示账号 znjc_demo（dept 105 测试部门，密码 admin123）
  2. sys_user_role       1 条普通角色授权（role_id=2）
  3. bi_project          10 个项目（P2027-DEMO-B01 + P2027-DEMO-P02 ~ P10）
  4. bi_project_user     10 条入项（znjc_demo 以 inspector 加入全部 10 个项目）
  5. bi_building         500 座桥梁（分别绑定第 11 节的 500 条 UNIT 节点）
  6. bi_project_building 500 条关联（每个项目均匀分配 50 座桥梁）
  7. bi_task             500 个未提交检测任务（type=0，status='0'，del_flag='0'）

登录口令：znjc_demo / admin123
  哈希算法与 sys_user 存量行一致：Md5Hash(loginName + password + salt)，salt=123456。

幂等：全部 INSERT...SELECT...WHERE NOT EXISTS，自然键判重，不写固定 id，可重复执行。
第 1 个项目/第 1 座桥保留原编码与 UUID，兼容已导入旧版种子的数据库。

用法：python3 -I sql/tools/gen_demo_business_chain.py
"""
import sys

STD_VERSION = "5230-2026"
LOGIN_NAME = "znjc_demo"
USER_NAME = "5230演示账号"
PASSWORD_HASH = "7c56cf067f62e24e51c41c90aa443738"
SALT = "123456"
DEPT_ID = 105
ROLE_ID = 2
PROJECT_YEAR = 2027
PROJECT_ROLE = "inspector"
TOTAL_PROJECTS = 10
TOTAL_BRIDGES = 500
BRIDGES_PER_PROJECT = TOTAL_BRIDGES // TOTAL_PROJECTS
OPERATOR = "std5230-seed"

BRIDGE_TYPE_CODES = ["B%02d" % i for i in range(1, 22)]


def q(s):
    if s is None:
        return "NULL"
    return "'" + str(s).replace("\\", "\\\\").replace("'", "''") + "'"


def project_code(p_idx):
    if p_idx == 1:
        return "P2027-DEMO-B01"
    return "P2027-DEMO-P%02d" % p_idx


def project_name(p_idx):
    if p_idx == 1:
        return "5230演示项目"
    return "5230演示项目-%02d" % p_idx


def building_uuid(b_idx):
    if b_idx == 1:
        return "std5230demo-b01-building"
    return "std5230demo-b%03d-building" % b_idx


def unit_uuid(b_idx):
    if b_idx == 1:
        return "std5230demo-b01-unit"
    return "std5230demo-b%03d-unit" % b_idx


def building_name(b_idx):
    if b_idx == 1:
        return "5230演示桥"
    return "5230演示桥-%03d" % b_idx


def user_id_sql():
    return ("(SELECT `user_id` FROM `sys_user` WHERE `login_name`=%s)"
            % q(LOGIN_NAME))


def project_id_sql(p_code):
    return ("(SELECT `id` FROM `bi_project` WHERE `code`=%s)" % q(p_code))


def building_id_sql(b_uuid):
    return ("(SELECT `id` FROM `bi_building` WHERE `offline_uuid`=%s)"
            % q(b_uuid))


def main():
    out = []
    w = out.append

    w("-- ---------- 12. 5230 演示环境扩容业务链（1 账号 / 10 项目 / 500 桥梁 / 500 任务；")
    w("--     手工维护，生成器 sql/tools/gen_demo_business_chain.py，零 YAML 依赖） ----------")
    w("-- 目的：为演示账号 %s 打通 user.db 出包与 App 大数据量联调/压测。" % LOGIN_NAME)
    w("-- 登录口令：%s / admin123（Md5Hash(loginName+password+salt)，salt=%s）。"
      % (LOGIN_NAME, SALT))
    w("-- 幂等：自然键 WHERE NOT EXISTS，无固定 id，可重复执行；保留第 1 个项目/第 1 座桥原键。")

    w("")
    w("-- 12.1 演示账号 sys_user（dept_id=105 测试部门）")
    w("INSERT INTO `sys_user`")
    w("  (`dept_id`,`login_name`,`user_name`,`user_type`,`email`,`phonenumber`,`sex`,")
    w("   `password`,`salt`,`status`,`del_flag`,`create_by`,`create_time`,`remark`)")
    w("SELECT %s,%s,%s,'00','','','0'," % (DEPT_ID, q(LOGIN_NAME), q(USER_NAME)))
    w("       %s,%s,'0','0',%s,NOW(),%s"
      % (q(PASSWORD_HASH), q(SALT), q(OPERATOR),
         q("5230演示环境专用账号(登录口令 admin123)")))
    w("WHERE NOT EXISTS (SELECT 1 FROM `sys_user` u WHERE u.`login_name`=%s);"
      % q(LOGIN_NAME))

    w("")
    w("-- 12.2 授予普通角色 sys_user_role（role_id=2）")
    w("INSERT INTO `sys_user_role` (`user_id`,`role_id`)")
    w("SELECT %s, %s" % (user_id_sql(), ROLE_ID))
    w("WHERE NOT EXISTS (SELECT 1 FROM `sys_user_role` ur")
    w("   WHERE ur.`user_id`=%s AND ur.`role_id`=%s);" % (user_id_sql(), ROLE_ID))

    w("")
    w("-- 12.3 演示项目 bi_project（共 %d 个，std_version=%s）"
      % (TOTAL_PROJECTS, STD_VERSION))
    for p_idx in range(1, TOTAL_PROJECTS + 1):
        p_code = project_code(p_idx)
        p_name = project_name(p_idx)
        remark = "5230演示环境专用项目" if p_idx == 1 else "5230演示环境扩容项目(%02d)" % p_idx
        w("INSERT INTO `bi_project` (`name`,`year`,`status`,`del_flag`,`dept_id`,`code`,`std_version`,`create_by`,`create_time`,`remark`) "
          "SELECT %s,%s,'0','0',%s,%s,%s,%s,NOW(),%s "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_project` p WHERE p.`code`=%s);"
          % (q(p_name), PROJECT_YEAR, DEPT_ID, q(p_code), q(STD_VERSION),
             q(OPERATOR), q(remark), q(p_code)))

    w("")
    w("-- 12.4 演示账号以 inspector 加入全部 %d 个项目 bi_project_user" % TOTAL_PROJECTS)
    for p_idx in range(1, TOTAL_PROJECTS + 1):
        p_code = project_code(p_idx)
        w("INSERT INTO `bi_project_user` (`project_id`,`user_id`,`role`,`create_time`) "
          "SELECT %s, %s, %s, NOW() "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_project_user` pu "
          "WHERE pu.`project_id`=%s AND pu.`user_id`=%s AND pu.`role`=%s);"
          % (project_id_sql(p_code), user_id_sql(), q(PROJECT_ROLE),
             project_id_sql(p_code), user_id_sql(), q(PROJECT_ROLE)))

    w("")
    w("-- 12.5 演示桥 bi_building（共 %d 座，new_root_object_id 指向第 11 节 UNIT）"
      % TOTAL_BRIDGES)
    for b_idx in range(1, TOTAL_BRIDGES + 1):
        b_uuid = building_uuid(b_idx)
        u_uuid = unit_uuid(b_idx)
        b_name = building_name(b_idx)
        b_code = BRIDGE_TYPE_CODES[(b_idx - 1) % len(BRIDGE_TYPE_CODES)]
        remark = ("5230演示环境专用桥(B01 整体式板梁桥)" if b_idx == 1
                  else "5230演示环境扩容桥(%s)" % b_code)
        w("INSERT INTO `bi_building` (`name`,`status`,`del_flag`,`is_leaf`,`root_object_id`,`new_root_object_id`,`offline_uuid`,`create_by`,`create_time`,`remark`) "
          "SELECT %s,'0','0','1',NULL,(SELECT `id` FROM `bi_object` WHERE `offline_uuid`=%s),%s,%s,NOW(),%s "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_building` b WHERE b.`offline_uuid`=%s);"
          % (q(b_name), q(u_uuid), q(b_uuid), q(OPERATOR), q(remark), q(b_uuid)))

    w("")
    w("-- 12.6 项目-桥梁关联 bi_project_building（共 %d 条，每项目 %d 座）"
      % (TOTAL_BRIDGES, BRIDGES_PER_PROJECT))
    for b_idx in range(1, TOTAL_BRIDGES + 1):
        p_idx = (b_idx - 1) // BRIDGES_PER_PROJECT + 1
        p_code = project_code(p_idx)
        b_uuid = building_uuid(b_idx)
        w("INSERT INTO `bi_project_building` (`project_id`,`building_id`,`create_time`) "
          "SELECT %s, %s, NOW() "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_project_building` pb "
          "WHERE pb.`project_id`=%s AND pb.`building_id`=%s);"
          % (project_id_sql(p_code), building_id_sql(b_uuid),
             project_id_sql(p_code), building_id_sql(b_uuid)))

    w("")
    w("-- 12.7 未提交检测任务 bi_task（共 %d 条，type=0 未提交，status/del_flag=0）"
      % TOTAL_BRIDGES)
    for b_idx in range(1, TOTAL_BRIDGES + 1):
        p_idx = (b_idx - 1) // BRIDGES_PER_PROJECT + 1
        p_code = project_code(p_idx)
        b_uuid = building_uuid(b_idx)
        remark = ("5230演示环境专用检测任务" if b_idx == 1
                  else "5230演示环境扩容检测任务")
        w("INSERT INTO `bi_task` (`building_id`,`project_id`,`type`,`del_flag`,`status`,`std_version`,`create_by`,`create_time`,`remark`) "
          "SELECT %s, %s, 0, '0', '0', %s, %s, NOW(), %s "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_task` t "
          "WHERE t.`project_id`=%s AND t.`building_id`=%s);"
          % (building_id_sql(b_uuid), project_id_sql(p_code), q(STD_VERSION),
             q(OPERATOR), q(remark),
             project_id_sql(p_code), building_id_sql(b_uuid)))

    sys.stdout.write("\n".join(out) + "\n")
    sys.stderr.write(
        "generated: business chain 1 user + 1 role + %d projects + %d members "
        "+ %d buildings + %d links + %d tasks\n"
        % (TOTAL_PROJECTS, TOTAL_PROJECTS, TOTAL_BRIDGES,
           TOTAL_BRIDGES, TOTAL_BRIDGES)
    )


if __name__ == "__main__":
    main()
