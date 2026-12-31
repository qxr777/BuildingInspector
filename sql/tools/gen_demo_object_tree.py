#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成 5230 种子第 11 节：由 bi_template_object 的 B01–B21 桥型在 bi_object 实例化
500 条评定单元 UNIT 根节点（每座演示桥对应 1 条 UNIT）。

语义与后端 BuildingServiceImpl.generateSpanRootNode() 一致：新标准建桥只自动生成
UNIT，SPAN/LAYER/PART 子树由 App 端在检测作业中创建。
第 1 条保留原有 offline_uuid=std5230demo-b01-unit 与名称，第 2–500 条按 B01–B21
轮询分配（std5230demo-b002-unit ~ std5230demo-b500-unit）。

幂等：全部 INSERT...SELECT...WHERE NOT EXISTS，按 offline_uuid 自然键判重。
用法：python3 -I sql/tools/gen_demo_object_tree.py
"""
import json
import os
import sys

import yaml

STD_VERSION = "5230-2026"
TOTAL_BRIDGES = 500
OPERATOR = "std5230-seed"


def q(s):
    if s is None:
        return "NULL"
    return "'" + str(s).replace("\\", "\\\\").replace("'", "''") + "'"


def unit_uuid(idx):
    if idx == 1:
        return "std5230demo-b01-unit"
    return "std5230demo-b%03d-unit" % idx


def bridge_display_name(idx):
    if idx == 1:
        return "5230演示桥"
    return "5230演示桥-%03d" % idx


def main():
    repo = os.path.dirname(os.path.dirname(os.path.dirname(
        os.path.abspath(__file__))))
    meta_path = os.path.join(repo, "bi-biz", "src", "main", "resources",
                             "std", STD_VERSION, "meta.yml")

    with open(meta_path, encoding="utf-8") as f:
        bridge_types = [(b["code"], b["name"])
                        for b in yaml.safe_load(f)["bridgeTypes"]]

    out = []
    w = out.append

    w("-- ---------- 11. bi_object（500 条演示桥评定单元 UNIT 根节点；")
    w("--     手工维护，生成器 sql/tools/gen_demo_object_tree.py） ----------")
    w("-- 与后端 BuildingServiceImpl.generateSpanRootNode() 语义一致：新标准建桥只生成")
    w("-- UNIT，SPAN/LAYER/PART 由 App 端作业时创建；21 种桥型（B01–B21）轮询均匀分布。")
    w("-- 幂等：固定 offline_uuid 自然键 WHERE NOT EXISTS；第 1 条保留原 std5230demo-b01-unit。")

    cols = ("(`name`,`parent_id`,`ancestors`,`order_num`,`template_object_id`,"
            "`count`,`props_json`,`node_type`,`span_no`,`bridge_type`,"
            "`gamma`,`omega`,`leaf_object_id`,`is_main_component`,"
            "`offline_uuid`,`parent_uuid`,`is_offline_data`,`offline_deleted`,"
            "`create_by`,`create_time`)")

    for idx in range(1, TOTAL_BRIDGES + 1):
        b_code, b_name = bridge_types[(idx - 1) % len(bridge_types)]
        u_uuid = unit_uuid(idx)
        d_name = bridge_display_name(idx)
        tpl_id = ("(SELECT t.`id` FROM `bi_template_object` t "
                  "WHERE t.`node_code`=%s AND t.`std_version`=%s)"
                  % (q("%s.root" % b_code), q(STD_VERSION)))
        unit_props = json.dumps(
            {"stdVersion": STD_VERSION, "bridgeType": b_code,
             "structureComplete": True},
            ensure_ascii=False, separators=(",", ":"))
        values = [
            q("%s(%s)" % (d_name, b_name)),
            "0", q("0"), "0",
            tpl_id,
            "0", q(unit_props), q("UNIT"),
            "NULL", q(b_code),
            "NULL", "NULL", "NULL", "NULL",
            q(u_uuid), q("0"), "0", "0",
            q(OPERATOR), "NOW()",
        ]
        w("INSERT INTO `bi_object` %s SELECT %s "
          "WHERE NOT EXISTS (SELECT 1 FROM `bi_object` o "
          "WHERE o.`offline_uuid`=%s);"
          % (cols, ",".join(values), q(u_uuid)))

    sys.stdout.write("\n".join(out) + "\n")
    sys.stderr.write("generated: bi_object tree nodes=%d (UNIT only, %d bridge types)\n"
                     % (TOTAL_BRIDGES, len(bridge_types)))


if __name__ == "__main__":
    main()
