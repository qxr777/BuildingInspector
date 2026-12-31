# App 离线同步开发指南（前后端统一权威版）

> **文档版本**：v2.5（收口 v2.4 评审 P0/P1/P2 项并补齐单测；原《后端数据同步开发指南》已并入并废止）  
> **最后更新**：2026-12-30  
> **适用对象**：App 端开发（Vue.js + Capacitor/Cordova）与后端开发（Spring Boot 2.5.15 + MyBatis + Shiro JWT + SQLite + MinIO）  
> **唯一权威声明**：本文件是本项目 **V2 App 端到后端数据同步的唯一技术方案与契约基准**。

> **v2.1 重大变更（2026-12-29）**
> 1. **双指南合并**：原《后端数据同步开发指南》全部有效内容（架构分层、十二段管线、DDL 治理、E2E 测试矩阵、调试排查 SQL）并入本文件，前后端共用一份权威契约。
> 2. **最小范围清理**：移除 V2 通道 B（`/api/v2/sync/attachment/oss`、`handleDiseasePhotosZip`）、单桥 ZIP（`/api/v2/building/{id}/package`、`BuildingPackage`、`doGenerateBuildingSqlite`）及 5230 评定计算引擎与 4 张结果表映射（保留人工判定 3 表与 `AssessInputRowValidator`）。
> 3. **V1 老版兼容性边界**：`ApiController.java`（`/api/upload/bridgeData`、`/api/upload/bridgeData/oss`、`/api/upload/bridgeDataImage` 等）及 `OssBridgeUploadUtil` **保持原样不动**。
> 4. **方案 A 持久化 `upload_uuid`**：不建本地独立侧表，直接使用 `user.db` 中已预留的 `bi_attachment.upload_uuid TEXT` 列，并约定“仍有未完成预上传及挂接的附件时禁止覆盖替换 `user.db`”。
> 5. **存量 MinIO 保留 + 增量 V2 仅走阿里云 OSS 直传**：V2 附件上传唯一路径为 `POST /api/v2/sync/attachment/oss/presign` → `PUT OSS` → `POST /api/v2/sync/attachment/oss/confirm`（配合 `/sync/attachment/query` 回查），以 `bi_file_map.newName` 的 `oss://` 前缀区分存储，**零 MySQL schema 改动**、对 ECS 既有 MinIO 文件零影响。
> 6. **超 500 张大图量分片策略与 v1.6 缺陷修正**：补齐按 500 分片回查/逐批落盘 `minioId`/60 分钟 JWT 续期约定；对齐真实 SQLite DDL、WAL 安全替换与 `snake_case → camelCase` 转换示例。

> **v2.5 变更（2026-12-30，v2.4 评审 P0/P1/P2 收口）**
> 1. **修复 P0 `processBiObjects` 收敛失败静默丢弃**：5 轮后仍未收敛的结构节点显式计入 `syncErrors`/`syncFailureCount`，防止 App 门禁漏判导致整库覆盖丢节点；同步补充 App 端条数核对防线。
> 2. **修复 P1-1/P1-4**：新增非 `ROOT` 结构节点拒绝空/`"0"` `parentUuid`（防孤儿根树）；移除 `OssV2AttachmentService`/`FileMapServiceImpl` 中 `bi-upload-large` 代码默认值，改为无默认 + fail-fast 校验。
> 3. **补充 P1-2/P1-3 与 P2 细节**：§9.5 新增启动崩溃恢复逻辑与字节级 magic header 校验说明；§3.1.4 明确公共读桶安全权衡与私有桶签名替代方案、预签名 900s 过期重签指引；§3.2 补齐 `failureCount > 0` 响应 `msg` 示例；§10 修正 `bi_assess_%` 精确表数说明。

> **v2.4 变更（2026-12-30，第二轮严格评审收口）**
> 1. **修正文档与代码不一致**：`bi_assess_absent_mark` 实际没有 `(task_id, unit_id, span_id, part_key)` 自然唯一键（仅 `offline_uuid` 唯一）；`bi_attachment` 真实 DDL 没有 `local_path`/`mime_type`/`file_name` 列（`upload_uuid` 是唯一预留给 App 的本地幂等列）；`bi_building`/`bi_task` 无 `is_offline_data` 列。
> 2. **新增待修项至 §8.2**：`bi_object` 五轮收敛失败静默丢弃、`Element.objectUuid` 未强制、OSS Bucket 代码默认值不一致、删除无级联、失败批次无审计、OSS 未确认孤儿、全量重建超时等。
> 3. **修正现场职责边界**：现场 App 可新增 `UNIT`（评定单元）节点（不仅是 `SPAN`/`LAYER`/`PART`），相应更新 §1.1 与 §4.1 `parentUuid` 约定。

**历史版本摘要**：
- v1.6（2026-10-27）：`calculate` 改由后端内部触发（App 不调）；`bi_span_component_part` 整链退役；人工判定三数组唯一写入通道收敛为 `sync/upload`。
- v1.5（2026-10-27）：新增 JTG/T 5230—2026 人工判定三数组（`assessManualInputs`/`assessAbsentMarks`/`assessSingleControlMarks`），`user.db` 增至 14 表。
- v1.4（2026-10-21）：通道 A 附件预上传引入 `uploadUuid` 幂等登记、`/sync/attachment/batch`、`/sync/attachment/query` 及服务端自动缩略图。
- v1.3（2026-10-20）：通道 A 按 `type` 路由主体、物理删除、`attachment_count` 重算；接入 5230 新链 `elements`/`spanElementParts`。

---

## 目录

1. [概述与架构边界](#1-概述与架构边界)
2. [同步流程与时序](#2-同步流程与时序)
3. [API 接口契约（App 端 / V2）](#3-api-接口契约app-端--v2)
4. [载荷数据格式与字段规则](#4-载荷数据格式与字段规则)
5. [SQLite 离线包与真实 DDL](#5-sqlite-离线包与真实-ddl)
6. [后端实现架构（十二段管线与通道 A 内核）](#6-后端实现架构十二段管线与通道-a-内核)
7. [离线删除与更新机制](#7-离线删除与更新机制)
8. [错误处理、并发与已知边界](#8-错误处理并发与已知边界)
9. [App 端实现参考（Vue.js + Capacitor）](#9-app-端实现参考vuejs--capacitor)
10. [DDL 治理与上线预检](#10-ddl-治理与上线预检)
11. [测试矩阵与调试排查](#11-测试矩阵与调试排查)
12. [常见问题（FAQ）](#12-常见问题faq)

---

## 1. 概述与架构边界

### 1.1 核心同步模型：Offline-First + Post-Submit Rebuild & Fetch

```
App 离线采集 → 增量附件直传阿里云 OSS（presign → PUT OSS → confirm 拿 minioId）
           → POST /api/v2/sync/upload（十二段管线落库）
           → 服务端同步重建 user.db（存量 MinIO 保留）→ 返回新包 URL → App 原子替换本地库
```

- **零合并逻辑**：App 端无需实现双向冲突合并，直接以最新 `user.db` 覆盖本地。
- **双层幂等**：
  - 业务实体以 **`offlineUuid`（UUID-4）** 为幂等键（同 UUID 重发走更新，`offlineDeleted=1` 表达删除）；
  - 文件预上传以 **`uploadUuid`（32 位去横线 hex）** 为幂等键（同 UUID 重放零重复流量，与 `offlineUuid` 互不替代）。
- **逐行容错**：业务实体在单事务内逐行 `try/catch`，单条非法行不阻断同批其他合法行；仅未捕获的致命异常触发整批回滚。
- **现场与云端职责边界**：桥梁本体（`bi_building`）、5230 检测任务（`bi_task`）及全桥根节点（`ROOT`，含云端建桥时生成的首个 `UNIT` 根节点）在云端 Web 建桥/任务下发时产生，随 `user.db` 下发；其中结构节点带 `server_id` 与 `is_offline_data=0`，`bi_building`/`bi_task` 为只读表（仅 `id`，无 `is_offline_data`/`offline_uuid`，App 不得离线增改）；**现场 App 可新增 `UNIT`（评定单元）节点，并在 `UNIT` 下新增 `SPAN`/`LAYER`/`PART`、构件、病害、附件与人工判定，同步载荷 `buildings` 恒为 `[]`**。

### 1.2 支持同步的实体总览

**5230 新链（当前唯一推荐）：**

| 实体（载荷键） | MySQL 表 | Mapper | 说明 |
|---|---|---|---|
| Building (`buildings`) | `bi_building` | `BuildingMapper` | 桥梁（现场同步固定 `[]`，仅云端建桥链路使用） |
| BiObject (`objects`) | `bi_object` | `BiObjectMapper` | 结构树节点：`UNIT`/`SPAN`/`LAYER`/`PART` |
| Element (`elements`) | `bi_element` | `ElementMapper` | 新规范构件，挂在 `PART` 节点上 |
| Disease (`diseases`) | `bi_disease` | `DiseaseMapper` | 病害（新链带 `elementUuid`/`leafObjectId`/`diseaseTypeId`） |
| DiseaseDetail (`diseaseDetails`) | `bi_disease_detail` | `DiseaseDetailMapper` | 病害测量详情 |
| Attachment (`attachments`) | `bi_attachment` | `AttachmentMapper` | 附件/照片（仅走通道 A） |
| SpanElementPart (`spanElementParts`) | `bi_span_element_part` | `SpanElementPartMapper` | 构件-桥跨-部件锚定关系（`isShared` 标记共用构件） |
| AssessManualInput (`assessManualInputs`) | `bi_assess_manual_input` | `AssessManualInputMapper` | 构件级人工判定（EDDI/ESDI 覆盖/EFI/EAI/3.3.3 安全影响） |
| AssessAbsentMark (`assessAbsentMarks`) | `bi_assess_absent_mark` | `AssessAbsentMarkMapper` | 应设未设部件标记（3.2.2-5 幻影件） |
| AssessSingleControlMark (`assessSingleControlMarks`) | `bi_assess_single_control_mark` | `AssessSingleControlMarkMapper` | 单项控制命中标记（3.4.5 十六项） |

**旧链与已退役项：**

| 实体（载荷键） | 表名 | 状态 |
|---|---|---|
| Component (`components`) | `bi_component` | **冻结保留**（Web 病害 CRUD/旧 H21/报告/CBMS 仍依赖；新功能勿用，App 传 `[]`） |
| ~~SpanComponentPart (`spanComponentParts`)~~ | ~~`bi_span_component_part`~~ | **已退役（v1.6）**：表已 `DROP`、管线段已删，勿传（携带会被忽略） |
| ~~BiObjectComponent (`biObjectComponents`)~~ | ~~`bi_object_component`~~ | **从未在同步链路实现**，携带会被忽略 |

**评定结果四表**（`bi_assess_element_result`、`bi_span_evaluation`、`bi_assess_unit_result`、`bi_assess_bridge_result`）仅由后端评定引擎写入，**不参与 `sync/upload`、不进入任何离线包**。

### 1.3 两类离线包与通道边界

| 包类型 | 内容 | 获取接口 | 表数 |
|---|---|---|---|
| `common.db` | 5230 桥型模板、叶子部件、病害类型/标度等字典（只下行不上行） | `POST /api/v2/common/sqlite` | 11 |
| `user.db` | 当前用户项目/任务/桥梁/双结构树/构件/病害/附件元数据 + 人工判定三表 | `sync/upload` 响应返回，或 `GET/POST /api/v2/user/{id}/sqlite` | 14 |

- **字典 ID 透传规则**：`templateObjectId`、`leafObjectId`、`diseaseTypeId`、`materialDurabilityId` 均为 `common.db` 字典整数 ID 原样透传，不做 UUID 映射。
- **V1 兼容边界**：`bi-api` 中 `ApiController.java`（`/api/upload/bridgeData`、`/api/upload/bridgeData/oss`、`/api/upload/bridgeDataImage` 等）为老版 App 整包上传方案，**保持原样不动**；`OssBridgeUploadUtil` 仅为 V1 服务，V2 不再依赖 OSS ZIP 通道。

---

## 2. 同步流程与时序

```
┌─────────┐             ┌──────────┐             ┌─────────┐
│  App 端  │             │ 阿里云OSS │             │  服务端  │
└────┬────┘             └────┬─────┘             └────┬────┘
     │ 1. 冻结本地写入（防同步期间新编辑被覆盖）       │
     │ 2. 拍照压缩(长边≤2000px/q≈0.8/≤1MB)，         │
     │    生成并持久化 uploadUuid（存 bi_attachment.upload_uuid） │
     │                       │                        │
     │ 3. 分片 POST /api/v2/sync/attachment/query     │ 回查已传清单(≤500/片)
     │───────────────────────────────────────────────>│
     │ 4. 返回 uploaded/minioId（thumbMinioId 恒为 null）│（跳过已传，零流量）
     │<───────────────────────────────────────────────│
     │                       │                        │
     │ 5. 分批 POST /api/v2/sync/attachment/oss/presign│ 签发PUT URL(≤50/批)
     │───────────────────────────────────────────────>│
     │ 6. 返回 objectKey/uploadUrl/publicUrl          │（幂等命中直接exists）
     │<───────────────────────────────────────────────│
     │                       │                        │
     │ 7. PUT <uploadUrl> 直传原图（并发≤3）          │
     │──────────────────────>│（不经过 ECS 3M 带宽）   │
     │                       │                        │
     │ 8. POST /api/v2/sync/attachment/oss/confirm    │ 内网校验对象存在及大小
     │───────────────────────────────────────────────>│ 写 bi_file_map(oss://)
     │ 9. 返回 minioId（每批立即落盘，断点续传）       │ 与 bi_file_upload_registry
     │<───────────────────────────────────────────────│
     │                       │                        │
     │ 10. 回填 minioId，snake_case → camelCase 组装  │
     │ 11. POST /api/v2/sync/upload                   │
     │───────────────────────────────────────────────>│ 十二段管线落库
     │                       │                        │ 重建 user.db（存量MinIO不动）
     │ 12. 返回 { url, timestamp, size }              │
     │<───────────────────────────────────────────────│
     │                       │                        │
     │ 13. 下载校验 → 关DB → 先备份旧库三件套         │
     │     原子替换 → integrity_check → 失败回滚      │

```

### 2.2 现场离线作业端到端工作流与涉及库表

为便于 App 开发者对齐完整业务链路，以下流程与集成测试 `AppOfflineWorkflowE2ETest` 保持一致，覆盖从下载双库、展开桥型模板树、录入构件与病害到两批同步的全过程：

| 阶段 | App 端动作 | 涉及库表（`common.db` / `user.db`） | 关键关联字段与说明 |
|---|---|---|---|
| **1. 准备离线双库** | 下载公共字典包 `common.db`；登录后先调 `GET /api/v2/user/{id}/sqlite` 获取已有 `user.db`，仅在未生成时才调 `POST /api/v2/user/{id}/sqlite` 触发生成，再下载 `user.db` | `common.db`：`bi_template_object`（共 21 个模板根节点 `B01.root`~`B21.root`）<br>`user.db`：`bi_project`、`bi_task`、`bi_building`、`bi_object` | 若为新生成包，校验其已包含云端下发的 `bi_building`、`bi_task` 及 `ROOT`/`UNIT`（`is_offline_data=0`） |
| **2. 指定桥型模板并展开结构树** | 现场将 `UNIT` 指定为 21 个桥型模板之一（如 `B01.root`），在 `UNIT` 下新增 `SPAN`，并按模板递归实例化 `LAYER`/`PART` 子树写入本地库 | `common.db`：`bi_template_object`（只读）<br>`user.db`：`bi_object`（写入 `is_offline_data=1`） | 保留 `template_object_id`、`props_json`、`gamma`、`omega`；`parent_uuid` 指向云端 `UNIT` 或上级 `SPAN`/`LAYER`（**注意**：`bi_object.is_main_component` 当前未写入服务端 `insertBiObject`/`updateBiObject` SQL） |
| **3. 第一批同步** | 抽取 `is_offline_data=1` 的 `bi_object` 增量行，调 `POST /api/v2/sync/upload`（`buildings` 传 `[]`） | 服务端落库：`bi_object`、`bi_id_mapping`、`bi_sync_log` | 服务端最多 5 轮乱序收敛父链（允许 `PART → LAYER → SPAN` 乱序上报）并重建 `user.db` |
| **4. 构件页录入与病害关联** | 在目标 `PART` 节点下创建构件与锚定，并在构件 `Element` 页录入病害；病害类型从 `common.db` 中该 `PART` 绑定的 `LEAF_OBJECT` 允许集合中选取 | `common.db`：`bi_template_object_leaf_object` → `bi_leaf_object` → `bi_lo_disease_type` → `bi_disease_type`<br>`user.db`：`bi_element`、`bi_span_element_part`、`bi_disease`、`bi_disease_detail`、`bi_assess_manual_input`、`bi_assess_absent_mark` | `bi_element.object_uuid` 与 `bi_disease.object_uuid` 均指向 `PART` 类型 `bi_object.offline_uuid`；`bi_disease.element_uuid` 指向构件；`bi_disease.leaf_object_id` 与 `disease_type_id` 直接透传 `common.db` 字典 ID |
| **5. OSS 直传附件与第二批同步** | 先按 `POST /api/v2/sync/attachment/query`（≤500/片）回查已传清单；未传项走 `presign → PUT OSS → confirm` 取得 `minioId` 并可再次 `query` 校验 `uploaded=true` 后回填 `bi_attachment`，再提交第二批 `POST /api/v2/sync/upload` | `user.db`：`bi_attachment`（及上述业务表）<br>服务端落库：`bi_file_map`（`oss://` 前缀）、`bi_file_upload_registry`、`bi_attachment`、`bi_disease`（自动重算 `attachment_count`） | `bi_attachment.offline_subject_uuid` 指向 `bi_disease.offline_uuid`；OSS 直传不生成 `thumbMinioId` |

**`common.db` 查询某 `PART` 模板节点允许关联的 `LEAF_OBJECT` 与病害类型示例：**

```sql
SELECT lo.id AS leaf_object_id, lo.code AS leaf_object_code, lo.name AS leaf_object_name,
       dt.id AS disease_type_id, dt.code AS disease_type_code, dt.name AS disease_type_name
FROM bi_template_object_leaf_object tolo
JOIN bi_leaf_object lo ON lo.id = tolo.leaf_object_id
JOIN bi_lo_disease_type lodt ON lodt.leaf_object_id = lo.id
JOIN bi_disease_type dt ON dt.id = lodt.disease_type_id
WHERE tolo.template_object_id = ?   -- 例：B01.part.slab 对应的 bi_template_object.id
ORDER BY lo.id, dt.id;
```

**端到端实测耗时参考（`AppOfflineWorkflowE2ETest`，3 条病害 / 5 张测试 JPEG 共 1.53 MB）：**

```text
========== [E2E-APP-001] 各步骤耗时汇总（总计 17913 ms） ==========
   1. 前置·阶段0 云端建桥/建项目/关联用户/下发任务                                       534 ms (  3.0%) | projectId=359, buildingId=21928, taskId=20962
   2. 前置·阶段1 下载 common.db                                             232 ms (  1.3%) | 大小=284.0 KB, url=http://59.110.81.142:9000/public/f3/f3a8334d45974a618d805c0eeef2d477.db
   3. 前置·阶段1 解析 common.db 桥型模板与 LEAF_OBJECT 允许病害                     1261 ms (  7.0%) | 模板节点=15, 选用病害=SLB-I-01,SLB-I-02,SLB-I-03
   4. 前置·阶段1 JWT 登录 (POST /jwt/login)                                 142 ms (  0.8%) | user=znjc_demo, userId=227
   5. 前置·阶段1 查询 user.db 地址 (GET /api/v2/user/{id}/sqlite)             127 ms (  0.7%) | 命中已有 user.db，跳过重新生成 | url=http://59.110.81.142:9000/public/92/922dd95715b94793be5566f053f5cd8a.db
   6. 前置·阶段1 下载 user.db 并校验                                           193 ms (  1.1%) | 大小=396.0 KB（复用已有包）
   7. 前置·阶段2 本地 SQLite 逆序写入 SPAN + B01 模板树                              6 ms (  0.0%) | SPAN=4, LAYER=4, PART=11
   8. 第一批同步·步骤10 抽取增量行并 snake_case → camelCase 组装                       2 ms (  0.0%) | objects=19
   9. 第一批同步·步骤11 POST /api/v2/sync/upload（落库 + 重建 user.db）           5558 ms ( 31.0%) | code=0, url=http://59.110.81.142:9000/public/b5/b5ace232f31746cfab8368356bb5a9d3.db, size=392 KB
  10. 第一批同步·步骤12 校验服务端结构树落库与父链                                        537 ms (  3.0%) | 已核对全部 15 个模板节点及桥梁未改动
  11. 第二批·步骤1-2 冻结写入 + 生成 5 张测试 JPEG 与 uploadUuid                     139 ms (  0.8%) | 病害数=3, 图片数=5, 总大小=1.53 MB
  12. 第二批·步骤3-4 POST /api/v2/sync/attachment/query（presign 前批量回查 5 项）      107 ms (  0.6%) | 全部 5 项 uploaded=false
  13. 第二批·步骤5-6 POST /api/v2/sync/attachment/oss/presign（批量签发 5 个 PUT URL）      231 ms (  1.3%) | 已签发 5 个 PUT URL
  14. 第二批·步骤7 PUT <uploadUrl> 直传 5 张原图至阿里云 OSS                        744 ms (  4.2%) | 5 张全部 HTTP 200, 总大小=1.53 MB
  15. 第二批·步骤8-9 POST /api/v2/sync/attachment/oss/confirm（批量校验并登记 5 项）     1386 ms (  7.7%) | minioIds=[1610704, 1610705, 1610706, 1610707, 1610708], thumbMinioId 均为 null
  16. 第二批·步骤3-4(复查) POST /api/v2/sync/attachment/query（confirm 后批量回查 5 项）      281 ms (  1.6%) | 全部 5 项 uploaded=true 且 minioId 一致
  17. 第二批·步骤10 回填 minioId 并写入本地 SQLite + 组装载荷                          11 ms (  0.1%) | elements=1, diseases=3, diseaseDetails=3, attachments=5
  18. 第二批·步骤11 POST /api/v2/sync/upload（构件/病害/附件/判定落库 + 重建 user.db）     5335 ms ( 29.8%) | code=0, url=http://59.110.81.142:9000/public/ee/ee80fe816aed4c2a8c59434a31bb1343.db, size=392 KB
  19. 第二批·步骤12 校验落库结果（构件/锚定/3条病害/3条详情/5条附件/人工判定）                      526 ms (  2.9%) | 3条病害(附件数2/2/1)、3条详情、5条附件与人工判定断言全部通过
  20. 第二批·步骤12(续) 校验 5 个 oss:// 双存储路由并读回原图字节                          545 ms (  3.0%) | 全部 5 个 oss:// 记录均读回原始字节一致
=================================================================================
```

> **瓶颈观察**：经 `SqliteService` 批量查询去 N+1、消除 `bi_building` 重复查询及附件类型下推过滤后，端到端总耗时从 **101,084 ms** 降至 **17,913 ms**（缩短 **82.3%**）；两次 `POST /api/v2/sync/upload`（第 9、18 步）分别从 **45.5 s / 46.0 s** 降至 **5.56 s / 5.34 s**（合计占比降至 **60.8%**）。剩余耗时仍集中在接口内同步重建并上传 `user.db`（App 端请求超时仍建议按 §3.2 设置 ≥60~120 秒）；5 张照片（1.53 MB）走阿里云 OSS 直传全流程（回查 + 预签名 + 直传 + 确认 + 复查）合计仅约 **2.75 秒**（15.4%）。

---

## 3. API 接口契约（App 端 / V2）

### 3.0 统一信封与认证域

- **统一信封**：RuoYi `AjaxResult`（`{ "code": 0 | 500, "msg": "...", "data": ... }`）。**业务失败同样返回 HTTP 200**，前端必须检查 `res.data.code === 0`，不能仅依赖 `try/catch` 判断业务成败。
- **双认证域严格隔离**：
  - **`/api/v2/**`**：App 端使用 JWT Bearer（`Authorization: Bearer {token}`）；
  - **`/biz/**`**：Web 管理端使用 Shiro 会话认证；**两域互不混用，App JWT 不可直接访问 `/biz/**` Web 管理端接口**。

**JWT 登录接口：**

| 属性 | 值 |
|---|---|
| 路径 | `POST /jwt/login` |
| Content-Type | `application/x-www-form-urlencoded`（**必须用表单，不要发 JSON**） |
| 参数 | `username`, `password` |
| Token 有效期 | 60 分钟（到期前 5 分钟建议主动刷新，或遇 401 单例加锁重登） |

```json
{
  "code": 0,
  "msg": "登录成功，请妥善保管您的 token 信息",
  "token": "<jwt>",
  "userId": 101,
  "userName": "测试账号",
  "userDept": "检测中心"
}
```

### 3.1 附件预上传（阿里云 OSS 直传）

所有接口需 JWT 认证；单文件硬上限 **20MB**（`bi.sync.attachment.max-file-bytes`），OSS 预签名/确认单批上限 **50 张**（`oss.v2-attachment.max-presign-batch-size`），回查单次上限 **500 个**；`uploadUuid` 为 32 位小写无横线十六进制（服务端会做 `trim`/`lowercase`/去横线归一化）。

| 接口 | 模式 | 响应 `data` | 幂等 | 缩略图 |
|---|---|---|---|---|
| `POST /api/v2/sync/attachment/query` | 回查已传（分片 ≤500） | `UploadStatusVo[]` | — | — |
| `POST /api/v2/sync/attachment/oss/presign` | 申请预签名 PUT URL | `OssPresignItemVo[]`（1..50） | 是 | — |
| `PUT <uploadUrl>` | 直传文件至阿里云 OSS | HTTP 200（不经 ECS） | 是 | OSS URL 参数 |
| `POST /api/v2/sync/attachment/oss/confirm` | 确认并登记元数据 | `BatchUploadResultVo`（1..50） | 是 | OSS URL 参数 |

> **端点兼容性声明**：`POST /api/v2/sync/attachment` 与 `POST /api/v2/sync/attachment/batch`（旧 MinIO 经转）**仅作存量兼容保留，新版 App 严禁调用**；原 V2 通道 B（`POST /api/v2/sync/attachment/oss` 与 `handleDiseasePhotosZip`）已从代码库清理。新版 App 统一使用上表 OSS 直传四接口。

#### 3.1.2 按 `uploadUuid` 回查

`POST /api/v2/sync/attachment/query`，`Content-Type: application/json`，单次 ≤500 个（空或超限返回 `code=500`）。返回数组**顺序与请求严格一致**（非法/未登记/登记残缺均返回 `uploaded=false`）。

```json
// 请求
{ "uploadUuids": ["4f8a5d2c9b7e4f1a8c3d6e5b0a2947d1", "9c2b1e0a7d4f41b2a8c3d6e5b0a2947d"] }
// 响应
{
  "code": 0, "msg": "查询成功",
  "data": [
    { "uploadUuid": "4f8a5d2c9b7e4f1a8c3d6e5b0a2947d1", "uploaded": true,  "minioId": 288, "thumbMinioId": null },
    { "uploadUuid": "9c2b1e0a7d4f41b2a8c3d6e5b0a2947d", "uploaded": false, "minioId": null, "thumbMinioId": null }
  ]
}
```

> **超过 500 张待传图片时的处理（App 端必看）**：
> 1. **分片回查**：将 `uploadUuids` 按 **500 个/片** 切分，依次调用 `/sync/attachment/query`；命中 `uploaded=true` 的项立即把 `minioId` 回填本地 `bi_attachment` 并移出待传列表。
> 2. **逐批直传并即时落盘**：对剩余 `uploaded=false` 的项按批调用 `/sync/attachment/oss/presign`（≤50/批），用并发池（≤3）`PUT <uploadUrl>` 直传阿里云 OSS 后调 `/sync/attachment/oss/confirm`，**每批返回后立即将 `minioId` 写回本地 `bi_attachment`**，确保中途断网/崩溃后可断点续传。
> 3. **JWT 过期续期**：大图量耗时较长，Token 有效期 60 分钟；遇 401 时靠单例锁刷新 Token 后从断点批继续，**不要**更换 `uploadUuid`。
> 4. **方案 A 约束**：在全部图片拿齐 `minioId` 并完成 `sync/upload` 之前，禁止覆盖替换本地 `user.db`。

#### 3.1.3 `uploadUuid` 生命周期约定
- **拍照/选图压缩保存时生成**，独立于附件 `offlineUuid`；
- **上传超时/响应丢失/401 重试**：复用同一个 `uploadUuid`；
- **用户重拍/替换文件**：生成**新 `uploadUuid`**，但保留同一个附件 **`offlineUuid`**，服务端按 `offlineUuid` 覆盖更新，不产生重复行。
- **无独立缩略图文件（无 `thumbMinioId`）**：阿里云 OSS 直传不生成额外缩略图文件（`thumbMinioId` 仅存量 MinIO 兼容保留，新上传恒为 `null`）；展示端直接对原图 `publicUrl` 追加 OSS 图片处理参数（如 `?x-oss-process=image/resize,m_fill,w_1024,h_768/quality,q_50`）。

#### 3.1.4 V2 增量附件直传阿里云 OSS（存量 MinIO 保留，零 MySQL schema 改动）

为绕开 ECS 3M 公网带宽瓶颈且**完全不影响 ECS 上既有 MinIO 文件**，V2 增量附件上传**统一走阿里云 OSS 预签名直传**（部署环境配置 `OSS_ACCESS_KEY_ID` / `OSS_ACCESS_KEY_SECRET` 并设 `oss.v2-attachment.enabled=true`）：

| 步骤 | 接口 | 请求体 | 响应要点 |
|---|---|---|---|
| 1. 批量申请预签名 PUT URL | `POST /api/v2/sync/attachment/oss/presign` | `{ "items": [{ "uploadUuid", "fileName", "contentType", "fileSize" }] }`（1..50） | 逐项返回 `status`: `presigned`（含 `objectKey`/`uploadUrl`/`publicUrl`/`expiresAt`）、`exists`（**必须回填返回的 `minioId` 至本地 `bi_attachment` 后跳过直传**）、`failed` |
| 2. 直传 OSS | `PUT <uploadUrl>` | 文件二进制流（`Content-Type` 需与申请时一致） | 直达阿里云 OSS，不经过 ECS 3M 带宽 |
| 3. 批量确认登记 | `POST /api/v2/sync/attachment/oss/confirm` | `{ "items": [{ "uploadUuid", "objectKey", "fileName" }] }`（1..50） | 校验 OSS 对象存在且元数据大小满足 `0 < size <= 20MB`（不比对 `presign` 声明的 `fileSize`）后写入 `bi_file_map` 与 `bi_file_upload_registry`，返回 `UploadItemResultVo`（`minioId` 可直接回填 `attachments[]`） |

- **零 MySQL schema 改动**：OSS 直传记录在 `bi_file_map.newName` 中以 `oss://` 前缀保存（如 `oss://v2-attachment/<uploadUuid>.jpg`）；`FileMapServiceImpl` 自动按前缀路由 URL 拼接、内网流读取与删除保护，存量 MinIO 文件零影响。
- **展示 URL 解析规则（`oss://` 还原）**：`user.db` 的 `bi_file_map.new_name` 下发值若以 `oss://` 开头（如 `oss://v2-attachment/<uploadUuid>.jpg`），App 需在环境配置中维护与服务端 `oss.v2-attachment.public-url-prefix`（或默认 `https://<bucket>.<endpoint>`）一致的 `OSS_PUBLIC_BASE_URL`，去掉 `oss://` 前缀后拼接为 `<OSS_PUBLIC_BASE_URL>/<objectKey>`；若不以 `oss://` 开头则为存量 MinIO 文件，按原 `minio.url/bucket` 拼接。
- **缩略图**：OSS 直传默认不生成额外缩略图文件（`thumbMinioId=null`），展示端直接对上述解析后的公网 URL 追加阿里云 OSS 图片处理参数（如 `?x-oss-process=image/resize,m_fill,w_1024,h_768/quality,q_50`）。
- **对象归属校验**：`/sync/attachment/oss/confirm` 强制校验 `objectKey` 必须匹配 `<object-prefix><uploadUuid>`（可带 `.<ext>`），防止跨附件冒用对象。
- **独立 Bucket 与 ACL 要求**：V2 附件直传**必须使用独立 Bucket**（默认 `bi-v2-attachment`，可通过 `OSS_V2_ATTACHMENT_BUCKET` 覆盖），设为**公共读（关闭公共写与 Bucket 列表权限）**，供 App/Web 通过 `publicUrl + ?x-oss-process=...` 直接读图；V1 整包 ZIP 的 `bi-upload-large` **保持私有**，两者严禁共用同一 Bucket。代码已移除 `bi-upload-large` 默认值，配置缺失将 fail-fast 报错（见 §8.2 第 10 项）。
- **公共读安全权衡与增强选项**：公共读模式下依赖 32 位随机不可枚举的 `uploadUuid` 作为 objectKey 且禁用 Bucket 列举，适合内网/低敏展示；若业务要求防止图片链接外泄（桥梁位置/病害信息敏感），应改用**私有 Bucket + 服务端签发时效 GET 签名 URL**（含 `?x-oss-process=` 处理参数）。
- **预签名 URL 过期重签（900s）**：`presign` 返回的 `uploadUrl` 默认有效期 900 秒；若 `PUT` 返回 HTTP 403 且提示过期，App 只需**复用同一个 `uploadUuid`** 重新调用 `oss/presign` 获取新 URL 续传（`objectKey` 不变）。

### 3.2 离线数据同步提交

| 属性 | 值 |
|---|---|
| 路径 | `POST /api/v2/sync/upload` |
| Content-Type | `application/json` |
| 建议超时 | ≥ 60 秒（大批量可放宽至 120 秒） |

**顶层载荷键（11 个实体数组 + 2 个信封键；未知键与已退役的 `spanComponentParts` 会被静默忽略）：**

```json
{
  "syncUuid": "550e8400-e29b-41d4-a716-446655440000",
  "clientInfo": "BridgeInspector-Vue/3.0.0",
  "buildings": [],
  "objects": [],
  "components": [],
  "elements": [],
  "diseases": [],
  "diseaseDetails": [],
  "attachments": [],
  "spanElementParts": [],
  "assessManualInputs": [],
  "assessAbsentMarks": [],
  "assessSingleControlMarks": []
}
```

**响应分流（`ApiControllerV2#syncUpload`）：**
- 成功且识别到当前用户：返回重打包后的 **`SqliteVo`**（`url`、`timestamp`、`size` 以及逐行结果 `syncSuccessCount`、`syncFailureCount`、`syncErrors`）：
  ```json
  { "code": 0, "msg": "同步完成", "data": { "url": "http://<minio-host>:9000/public/ab/ab1234567890abcdef.db", "timestamp": 1713427200000, "size": "248 KB", "syncSuccessCount": 12, "syncFailureCount": 0, "syncErrors": [] } }
  ```
  当 `syncFailureCount > 0` 时，`msg` 为 `"同步部分完成，存在 N 条失败记录，请先处理后再覆盖本地库"`（`code` 仍为 `0`）。
  **硬约束（防静默丢数据）**：App 必须校验 `data.syncFailureCount === 0`（且 `syncErrors` 为空）**并核对本批待同步增量总行数与 `data.syncSuccessCount` 一致**后才允许执行 §9.5 覆盖替换本地 `user.db`；若存在失败行或计数不一致，必须保留本地待同步行与 `upload_uuid`，弹窗展示失败明细供修正或重试。
- 数据已落库但 SQLite 重打包失败/返回 `null`：返回 `code=500`（msg 含 `同步上传成功，但重新打包数据库时发生异常` 或 `离线包生成失败`）。**此时业务数据已提交，勿重传业务载荷，改调 `POST /api/v2/user/{id}/sqlite` 仅重试出包。**
- 未识别到当前用户（非正常 App 场景）：返回 `code=0`，`data` 为 `SyncResultVo`。
- 管线抛出未捕获致命异常：整批回滚，`code=500`（msg 含 `离线数据上传并同步处理异常`）。

### 3.3 离线包获取/重建接口

| 接口 | 方法 | 说明 |
|---|---|---|
| `/api/v2/user/{id}/sqlite` | GET / POST | GET 查询最新用户包；POST 强制同步重建 `user.db` |
| `/api/v2/common/sqlite` | POST | 生成并获取 `common.db`（11 张 5230 字典表） |

### 3.4 5230 评定端点（已从代码库清理）

> `Assess5230Controller`（`/biz/assess5230/**`）、评定计算引擎及四张结果表映射已从当前分支清理，以聚焦 App 离线数据同步。人工判定三表（`assessManualInputs` / `assessAbsentMarks` / `assessSingleControlMarks`）及其校验器 `AssessInputRowValidator` 仍保留并继续随 `sync/upload` 与 `user.db` 同步。

---

## 4. 载荷数据格式与字段规则

载荷为裸 `Map<String, Object>`，后端经 `fastjson` 按目标 Java 实体反序列化，**字段名必须为驼峰（camelCase）**，严禁直接把 SQLite 的 `snake_case` 行展开提交。

### 4.1 关键实体接口定义（TypeScript）

```typescript
interface SyncEntityBase {
  offlineUuid: string;      // 必需，UUID-4，主键/幂等键
  offlineDeleted?: 0 | 1;   // 0=新增/更新，1=删除
}

interface BiObject extends SyncEntityBase {
  parentUuid: string;       // 必需（新增非 ROOT 节点禁止为空或 "0"，否则服务端拒绝并计入 syncErrors）：引用云端 ROOT/UNIT 或同批父节点
  nodeType: 'UNIT' | 'SPAN' | 'LAYER' | 'PART'; // 服务端按此白名单语义使用（当前仅拒绝非 ROOT 空 parentUuid）
  name: string;
  spanNo?: number;          // nodeType=SPAN 时跨号
  bridgeType?: string;      // 如 "B01"
  status?: string;
  templateObjectId?: number;// common.db 字典 ID 直通
  gamma?: number;
  omega?: number;
  propsJson?: string;
  isMainComponent?: number;
}
// 注意：bi_object 不使用 buildingUuid / buildingId

interface Element extends SyncEntityBase {
  objectUuid: string;       // 必需，所属 PART 节点 offlineUuid
  code?: string;
  name: string;
  materialDurabilityId?: number; // common.db 字典 ID 直通
  status?: string;
}

interface SpanElementPart extends SyncEntityBase {
  elementUuid: string;      // 必需，→ elements[].offlineUuid
  spanUuid: string;         // 必需，→ SPAN 节点 offlineUuid
  partUuid: string;         // 必需，→ PART 节点 offlineUuid
  isShared?: 0 | 1;         // 1=共用构件，默认 0
}

interface Disease extends SyncEntityBase {
  buildingUuid?: string;    // → bi_building.offlineUuid
  objectUuid?: string;      // → PART 节点 offlineUuid
  elementUuid?: string;     // 【新链】→ bi_element.offlineUuid
  leafObjectId?: number;    // 【新链】common.db bi_leaf_object.id 直通
  diseaseTypeId?: number;   // common.db bi_disease_type.id 直通
  componentUuid?: string;   // 【旧链】仅兼容存量，新链不传
  taskId?: number;
  description?: string;
  type?: string;
  level?: string;           // 后端 SQLite 中为 TEXT，传字符串或可转换数字均可
  quantity?: string;
  participateAssess?: string;
  commitType?: string;
  // attachmentCount 无需 App 维护，服务端自动重算
}

interface DiseaseDetail extends SyncEntityBase {
  diseaseUuid: string;      // 关联病害 UUID
  reference1Location?: string;
  reference1LocationStart?: number;
  reference1LocationEnd?: number;
  width?: number;
  length1?: number;
  // 其余测量字段与 bi_disease_detail 列驼峰一致
}

interface Attachment extends SyncEntityBase {
  offlineSubjectUuid?: string; // 按 type 解释挂载主体（删除行可缺省）
  name?: string;               // 缺省兜底 disease_{minioId}.jpg
  type?: number;               // 缺省按 1 普通病害照片
  minioId?: number;            // 【非删除行必需】预上传返回的原图 ID
  thumbMinioId?: number | null;// 仅存量 MinIO 兼容保留；OSS 直传恒为 null，App 无需填写
}

interface AssessManualInput extends SyncEntityBase {
  taskId: number;           // 必需，bi_task.id（整数）
  elementUuid: string;      // 必需，反查失败整行拒绝
  eddi?: 0 | 1 | 2;         // 缺省按 0
  esdiOverride?: 0 | 1 | 2 | 3 | null; // 有值覆盖病害自动 max
  efi?: 0 | 1 | 2;          // 缺省按 0
  eai?: -1 | 0 | 1;         // 仅主要构件非 0，否则引擎归零
  safetyAffected?: 0 | 1;   // 3.3.3 安全影响，缺省 0
  evidence?: string;        // ≤500 字（超长截断）
}

interface AssessAbsentMark extends SyncEntityBase {
  taskId: number;           // 必需
  partKey: string;          // 必需，模板部件键，如 "bearing"
  layerKey?: 'deck' | 'superstructure' | 'substructure' | 'ancillary';
  unitUuid?: string | null; // null=全桥广播；非空反查失败阻断
  spanUuid?: string | null; // null=单元内广播；非空反查失败阻断
  evidence?: string;
}

interface AssessSingleControlMark extends SyncEntityBase {
  taskId: number;           // 必需
  indicatorNo: number;      // 必需，1~16
  hit?: 0 | 1;              // 缺省 1
  spanUuid?: string | null; // 证据引用，best-effort 反查失败不阻断
  elementUuid?: string | null;
  evidence?: string;
}
```

> **外键反查与阻断约定（已与代码对齐）**：`Element.objectUuid` 缺失或反查失败、`Disease.buildingUuid`/`Disease.objectUuid` 非空但反查失败时，服务端均计入 `syncErrors` 并阻断落库（删除行 `offlineDeleted=1` 不受父节点反查阻断）。App 端仍应确保 `objectUuid`/`buildingUuid` 为云端既有或同批已同步节点。

### 4.2 `Attachment.type` 主体路由规则

| `type` | 含义 | `offlineSubjectUuid` 指向 | 是否重算 `bi_disease.attachment_count` |
|---|---|---|---|
| `1` / `null` | 普通病害图片（推荐） | `diseases[].offlineUuid` | 是 |
| `7` | 病害 AD 图片 | `diseases[].offlineUuid` | 是 |
| `6` | 桥梁正/侧立面照 | `user.db` 下发 `bi_building.offline_uuid`（载荷 `buildings` 仍传 `[]`，后端回查云端） | 否 |
| `8` | 部件当前照片 | PART 节点（`objects[].offlineUuid`） | 否 |
| `2` / `5` | 设备附件/标准文档 | **通道 A 不支持**，勿提交 | — |

---

## 5. SQLite 离线包与真实 DDL

`bi-biz/.../service/impl/SqliteService.java` 是两类离线包 DDL 的**唯一权威来源**；数据库创建时默认启用 `PRAGMA journal_mode=WAL` 与 `PRAGMA synchronous=NORMAL`。

### 5.1 两类包表清单

- **`user.db`（14 表）**：`bi_project`、`bi_building`、`bi_task`、`bi_object`、`bi_element`、`bi_disease`、`bi_disease_detail`、`bi_attachment`、`bi_file_map`、`bi_span_element_part`、`bi_property`、`bi_assess_manual_input`、`bi_assess_absent_mark`、`bi_assess_single_control_mark`。
- **`common.db`（11 字典表）**：`bi_template_object`、`bi_template_object_leaf_object`、`bi_leaf_object`、`bi_lo_disease_type`、`bi_disease_type`、`bi_disease_scale`、`bi_lo_disease_position`、`bi_material_durability`、`bi_repair_strengthening_structure`、`bi_md_disease_type`、`bi_rss_disease_type`。

### 5.2 生产 `user.db` 核心表真实 DDL（摘自 `SqliteService.java`）

```sql
-- 桥梁表：主键为服务端 id（无 is_offline_data / root_object_uuid）
CREATE TABLE IF NOT EXISTS bi_building (
    id INTEGER PRIMARY KEY, name TEXT, is_leaf TEXT, status TEXT, del_flag TEXT,
    longitude REAL, latitude REAL, altitude REAL, address TEXT, area TEXT, line TEXT,
    admin_dept TEXT, weight REAL, video_feed TEXT,
    root_object_id INTEGER, new_root_object_id INTEGER, root_property_id INTEGER,
    remark TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT,
    offline_uuid TEXT, offline_deleted INTEGER DEFAULT 0
);

-- 结构树表：无 building_uuid；以 offline_uuid 为主键
CREATE TABLE IF NOT EXISTS bi_object (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, parent_id INTEGER, name TEXT,
    ancestors TEXT, status TEXT, del_flag TEXT,
    longitude REAL, latitude REAL, altitude REAL, position TEXT, area TEXT, admin_dept TEXT,
    weight REAL, standard_weight REAL, video_feed TEXT, props TEXT, template_object_id INTEGER,
    create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT,
    parent_uuid TEXT, is_offline_data INTEGER DEFAULT 0, node_type TEXT, bridge_type TEXT,
    gamma REAL, omega INTEGER, props_json TEXT, span_no INTEGER, is_main_component INTEGER,
    offline_deleted INTEGER DEFAULT 0
);

-- 5230 新链构件表
CREATE TABLE IF NOT EXISTS bi_element (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, bi_object_id INTEGER,
    material_durability_id INTEGER, name TEXT, code TEXT, status TEXT, del_flag TEXT,
    create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT,
    object_uuid TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0
);

-- 构件-桥跨-部件锚定表
CREATE TABLE IF NOT EXISTS bi_span_element_part (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, element_id INTEGER, span_id INTEGER,
    part_id INTEGER, element_uuid TEXT, span_uuid TEXT, part_uuid TEXT,
    is_shared INTEGER DEFAULT 0, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0,
    create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT
);

-- 病害表（注意 level / quantity / commit_type 在 SQLite 中实际为 TEXT）
CREATE TABLE IF NOT EXISTS bi_disease (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, position TEXT, position_number TEXT,
    type TEXT, disease_type_id INTEGER, description TEXT, level TEXT, quantity TEXT,
    units TEXT, nature TEXT, participate_assess TEXT, deduct_points INTEGER, img_no_exp TEXT,
    project_id INTEGER, bi_object_id INTEGER, bi_object_name TEXT, building_id INTEGER,
    component_id INTEGER, commit_type TEXT, local_id TEXT, remark TEXT, cause TEXT,
    repair_recommendation TEXT, crack_type TEXT, development_trend TEXT, detection_method TEXT,
    attachment_count INTEGER, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT,
    task_id INTEGER, building_uuid TEXT, object_uuid TEXT, element_uuid TEXT,
    leaf_object_id INTEGER, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0
);

-- 附件表（注意服务端物理删除，del_flag 列仅历史占位；已预留 upload_uuid 列供 App 端本地持久化）
CREATE TABLE IF NOT EXISTS bi_attachment (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, name TEXT, subject_id INTEGER,
    type INTEGER, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT,
    update_time TEXT, weight REAL, minio_id INTEGER, thumb_minio_id INTEGER,
    offline_subject_uuid TEXT, upload_uuid TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0
);

-- 5230 人工判定三表（仅存在于 user.db）
CREATE TABLE IF NOT EXISTS bi_assess_manual_input (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, element_id INTEGER,
    element_uuid TEXT, eddi INTEGER, esdi_override INTEGER, efi INTEGER, eai INTEGER,
    safety_affected INTEGER, evidence TEXT, is_offline_data INTEGER DEFAULT 0,
    offline_deleted INTEGER DEFAULT 0, create_by TEXT, create_time TEXT,
    update_by TEXT, update_time TEXT, remark TEXT
);

CREATE TABLE IF NOT EXISTS bi_assess_absent_mark (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, unit_id INTEGER,
    unit_uuid TEXT, span_id INTEGER, span_uuid TEXT, part_key TEXT, layer_key TEXT,
    evidence TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0,
    create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT
);

CREATE TABLE IF NOT EXISTS bi_assess_single_control_mark (
    offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, indicator_no INTEGER,
    hit INTEGER, span_id INTEGER, span_uuid TEXT, element_id INTEGER, element_uuid TEXT,
    evidence TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0,
    create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT
);
```

> **说明（`upload_uuid` 持久化 — 方案 A）**：不建独立侧表。服务端 `SqliteService.java` 已在 `user.db` 的 `bi_attachment` 中预留 `upload_uuid TEXT` 列，App 在本地直接写入该列保存通道 A 幂等键（`sync/upload` 时仍由 §9.3 `EXCLUDED_KEYS` 剔除）。由于云端 `bi_attachment` 不存储 `upload_uuid`（仅存于 `bi_file_upload_registry`），服务端重建下发 `user.db` 时该列默认为 `NULL`。**硬约束：本地只要仍有未完成通道 A 预上传 + `sync/upload` 挂接的待传附件（或任意图片预上传失败），必须停在预上传阶段重试，禁止整库覆盖替换 `user.db`**（含手动刷新最新包），以免冲掉尚未同步的 `upload_uuid`。⚠ 注意：`bi_attachment` 真实 DDL **没有** `local_path`/`mime_type`/`file_name` 列，App 的本地文件路径、MIME、原始文件名等必须存于 App 侧独立本地存储，重建下发的 `user.db` 不会携带这些字段。

---

## 6. 后端实现架构（十二段管线与通道 A 内核）

### 6.1 模块分层

```
bi-api (Controller / OSS 直传服务层)
  ├── OssV2AttachmentService            V2 阿里云 OSS 预签名直传/确认/归属校验
  └── ApiControllerV2 (@RequestMapping("/api/v2"))
      ├── POST /sync/upload             离线 JSON 同步（闭环重建 user.db）
      ├── POST /sync/attachment/query        按 uploadUuid 批量回查已传（≤500）
      ├── POST /sync/attachment/oss/presign  阿里云 OSS 预签名 PUT URL 批量签发（≤50）
      ├── POST /sync/attachment/oss/confirm  阿里云 OSS 直传确认登记（≤50）
      ├── GET|POST /user/{id}/sqlite    取/重建用户包 user.db
      └── POST /common/sqlite           重建公共字典包 common.db

bi-biz (Service 层)
  ├── SyncUploadServiceImpl             十二段同步管线（单事务、逐行容错）
  ├── SyncAttachmentServiceImpl         通道 A 幂等预上传/批量/回查/缩略图
  ├── SqliteService                     两类离线包唯一生成点 + MinIO 上传
  ├── FileMapServiceImpl                双存储读/URL 路由（存量 MinIO + 新增 oss://）与入库
  ├── AssessInputRowValidator           人工判定三表逐行值域校验
  └── FileUploadRegistryMapper (+XML)   bi_file_upload_registry 读写
```

### 6.2 `SyncUploadServiceImpl` 十二段管线顺序

顺序即外键依赖顺序，禁止随意调整：

| 段 | 方法 | 处理内容 | 关键约束 |
|---|---|---|---|
| 1 | `processBuildings` | 桥梁 | 现场同步通常为 `[]` |
| 2 | `processBiObjects` | 结构树 | 最多 **5 轮**乱序收敛 + 本批/云端回查；未收敛显式 `addError`；新增非 `ROOT` 禁空/`"0"` `parentUuid` |
| 3 | `processBuildingsRootIds` | 回填 `root_object_id` | 仅同批均命中 `uuidMap` 时回填 |
| 4 | `processComponents` | 旧链构件 | **冻结段**，新功能不产生 |
| 5 | `processElements` | 新链构件 | `objectUuid` 必填且反查 `PART`（本批+云端回查），缺失或失败计入 `errors` 不落库 |
| 6 | `processDiseases` | 病害 | `building`/`object` 非空时反查失败计入 `errors` 不落库（删除优先）；新链带 `elementUuid` |
| 7 | `processDiseaseDetails` | 病害详情 | `diseaseUuid` 支持本批+云端回查，失败计入 `errors` 不落库 |
| 8 | `processAttachments` | 附件元数据 | 删除优先 → 主体路由 → `minioId` 校验 → 重算 `attachment_count` |
| 9 | `processSpanElementParts` | 构件-桥跨-部件锚定 | `element`/`span`/`part` 三 UUID 缺一即报错 |
| 10 | `processAssessManualInputs` | 人工判定 | 值域校验 + `elementUuid` 必中 |
| 11 | `processAssessAbsentMarks` | 应设未设标记 | `unit`/`span` 可空=广播，非空必中 |
| 12 | `processAssessSingleControlMarks` | 单项控制命中 | `indicatorNo` 1~16；证据 UUID best-effort 不阻断 |

**事务边界**：`@Transactional(rollbackFor = Exception.class)`。各段循环内 `try/catch` 将异常写入 `SyncResultVo.errors` 并通过 `SqliteVo` 回传前端而不触发回滚；逃出循环的致命异常触发整批回滚；`bi_sync_log` 的插入与状态更新通过 `REQUIRES_NEW` 独立事务写入，业务回滚时失败批次的 `status=2` 审计记录仍会保留。

### 6.3 `SyncAttachmentServiceImpl` 存量 MinIO 兼容内核（新版 App 请用 §3.1.4 OSS 直传）

1. 归一化并校验 `uploadUuid`（`^[0-9a-f]{32}$`），校验文件非空与 ≤20MB；
2. **幂等快路径**：查 `bi_file_upload_registry` 命中且原图 `bi_file_map` 存在 → 直接返回 `status=exists`（零 MinIO 流量）；若登记存在但 `bi_file_map` 缺失 → **硬失败**（`服务端登记状态不一致，请联系管理员`），绝不自动重传换 ID；
3. 临时文件落盘（`finally` 删除）→ 原图 `storeFromFile`（`putObject` 成功后 DB 插入失败会自删对象）；
4. 若 `thumbnail-enabled=true` 且为图片 → `ThumbPhotoUtils.createThumbnail(tmp, 1024, 768, 0.5f)` 另存；缩略图失败仅记 `warn`、`thumbMinioId=null`，不阻断原图；
5. 插入 `bi_file_upload_registry`（`uk_file_upload_registry_upload_uuid` 兜底并发）；负方捕 `DuplicateKeyException` 后调用 `deleteFileMapById` 补偿删除自己写入的原图/缩略图，返回胜方结果（`exists`）；
6. **批量与回查**：批内用 `Set` 去重（重复项确定性 `failed`）且按序执行（CPU 密集，并发由 App 批间控制）；回查单次 `IN` 查询并按请求顺序输出。

**配置项（`ruoyi-admin/application.yml`）：**

```yaml
oss:
  bridge-upload:                 # 存量 V1 桥包直传（原样保留）
    enabled: true
    endpoint: https://oss-cn-beijing.aliyuncs.com
    internal-endpoint: https://oss-cn-beijing-internal.aliyuncs.com
    use-internal-endpoint: true
    bucket-name: bi-upload-large
    object-prefix: ""
  v2-attachment:                 # 增量 V2 附件直传（合并在同一顶层 oss 键下！）
    enabled: ${OSS_V2_ATTACHMENT_ENABLED:false}  # 生产/测试环境需设 OSS_V2_ATTACHMENT_ENABLED=true
    endpoint: https://oss-cn-beijing.aliyuncs.com
    internal-endpoint: https://oss-cn-beijing-internal.aliyuncs.com
    use-internal-endpoint: true
    bucket-name: ${OSS_V2_ATTACHMENT_BUCKET:bi-v2-attachment}  # 独立公共读 Bucket，严禁与 V1 私有大包共用
    object-prefix: v2-attachment/
    public-url-prefix: ""
    presign-expire-seconds: 900
    max-presign-batch-size: 50

bi:
  sync:
    attachment:
      max-file-bytes: 20971520   # 单文件硬上限（20MB）
      max-batch-size: 20         # 仅存量 MinIO 兼容接口使用
      thumbnail-enabled: true    # 仅作用于存量 MinIO 通道；OSS 直传不生成服务端缩略图
```

---

## 7. 离线删除与更新机制

### 7.1 删除与更新原则
- **离线删除**：不要物理删本地记录；将目标行置 `offline_deleted = 1, is_offline_data = 1`，UI 立即隐藏，随下一批 `sync/upload` 上传。
- **离线更新**：直接改字段并置 `is_offline_data = 1, offline_deleted = 0`。冲突策略当前为**服务端按 `offlineUuid` 覆盖优先**（不比较时间戳）。
- **幂等性**：对云端不存在的 `offlineUuid` 发送 `offlineDeleted = 1`，服务端一律静默跳过不报错。

### 7.2 全实体删除语义对照表（已核对 Mapper XML）

| 实体 | MySQL 删除方式 | 重传删除幂等 | 备注 |
|---|---|---|---|
| `Building` | 逻辑删 `del_flag='1'` | 是 | `update`，非 `DELETE` |
| `BiObject` | 逻辑删 `del_flag='1'` | 是 | — |
| `Component`（旧链） | 逻辑删 `del_flag='1'` | 是 | 冻结维护 |
| `Element`（新链） | 逻辑删 `del_flag='2'` | 是 | `'2'` 区分于停用 |
| `Disease` | **物理删** | 是 | `DELETE FROM bi_disease` |
| `DiseaseDetail` | **物理删** | 是 | — |
| `Attachment` | **物理删** | 是 | 删后重算病害 `attachment_count` |
| `SpanElementPart` | **物理删** | 是 | 自然唯一键 `(element, span, part)` |
| `AssessManualInput` | **物理删** | 是 | 自然唯一键 `(task_id, element_uuid)` |
| `AssessAbsentMark` | **物理删** | 是 | 仅 `offline_uuid` 唯一，**无** `(task_id, unit_id, span_id, part_key)` 自然键；重复记录需 App 端自控 |
| `AssessSingleControlMark` | **物理删** | 是 | 自然唯一键 `(task_id, indicator_no)` |

> 不可更新字段：`id` / `server_id`、`offline_uuid`、`is_offline_data`、`create_time`、`create_by`（`AttachmentMapper.xml` 的 `update` 已剔除 `create_by`/`create_time`/`is_offline_data`，App 载荷侧亦按 §9.3 剔除）。

---

## 8. 错误处理、并发与已知边界

### 8.1 重试与部分失败策略
- **网络超时/5xx/连接失败**：指数退避重试（最多 3 次，1s → 2s → 4s，上限 30s）；**附件预上传重试必须复用同一个 `uploadUuid`**。
- **401 鉴权失败**：使用**单例 Promise 锁**执行一次重登/刷新 Token，避免批量并发请求同时弹出登录页。
- **逐行错误可见性与防覆盖门禁**：`/api/v2/sync/upload` 响应 `SqliteVo` 已透传 `syncSuccessCount`、`syncFailureCount`、`syncErrors`。App 端必须仅在 `syncFailureCount === 0` 时覆盖替换本地 `user.db`；存在失败行时保留本地数据并向用户提示失败原因。

### 8.2 已知待修项（前后端联调 Backlog）
1. ~~**`errors[]` 透传**~~：已在 `SqliteVo` 增加 `syncSuccessCount`/`syncFailureCount`/`syncErrors` 并在 `ApiControllerV2#syncUpload` 透传；App 需按 `syncFailureCount === 0` 门禁执行库替换。
2. ~~**`processDiseaseDetails` 云端回查与阻断**~~：已补齐 `diseaseMapper.selectByOfflineUuid` 回查与 `null` 校验（失败计入 `syncErrors` 不落库）。
3. ~~**`processElements` 非空外键阻断**~~：已补齐 `objectUuid` 反查 `null` 校验（失败计入 `syncErrors` 不落库）；`processDiseases` 仍建议 App 确保 `buildingUuid`/`objectUuid` 为云端既有或同批节点。
4. ~~**`user.db` 中 `bi_attachment.upload_uuid` 列**~~：已在 `SqliteService.java`、`app-end/make_demo_user_db.py` 及 `SqliteServiceTest.java` 中预留 `upload_uuid TEXT` 列（服务端下发行默认 `NULL`）。
5. ~~**V2 通道 B 代码清理**~~：已从 `ApiControllerV2.java` 移除 `/sync/attachment/oss`，并从 `IFileMapService`/`FileMapServiceImpl` 移除 `handleDiseasePhotosZip`（V1 `ApiController.java` 与 `OssBridgeUploadUtil.java` 原样保留）。
6. **`AssessSingleControlMark` 唯一键规则**：DDL 已存在 `uk_assess_sc_task_indicator(task_id, indicator_no)`，换新 `offlineUuid` 重录会触发 `DuplicateKeyException` 并进入 `syncErrors`；**App 端修改同一项判定必须复用原 `offlineUuid`，若确需删后重录，需将 `offlineDeleted=1` 的删除项排在新增项之前或分两批提交**。
7. **多设备并发编辑**：当前无设备锁，避免同一账号在多台设备同时离线编辑同一条记录。
8. ~~**`bi_object` 五轮收敛失败静默丢弃（P0）**~~：**已修复**。`SyncUploadServiceImpl#processBiObjects` 在 5 轮循环结束后补记所有未收敛行到 `result.addError(ENTITY_OBJECT, offlineUuid, "5 轮收敛失败，父节点未找到")`，同时拒绝新增非 `ROOT` 节点使用空/`"0"` `parentUuid`。
9. ~~**`Element.objectUuid` / `Disease.buildingUuid`·`objectUuid` 未阻断（P1）**~~：**已修复**。`processElements` 强制非删除行必填 `objectUuid` 且反查成功；`processDiseases` 在删除优先后，对非空 `buildingUuid`/`objectUuid` 反查失败均计入 `syncErrors` 阻断落库。
10. ~~**OSS Bucket 代码默认值不一致（P1）**~~：**已修复**。`OssV2AttachmentService` 与 `FileMapServiceImpl` 的 `@Value("${oss.v2-attachment.bucket-name:}")` 已移除 `bi-upload-large` 默认值，缺失配置时分别通过 `validateConfig()` 与 `buildOssUrl()` fail-fast 报错。
11. **删除级联（P1，局部已修）**：物理删 `bi_disease` 已同步级联删除其 `bi_disease_detail` 及病害类附件（`type=null/1/7`，避免误删 `type=6/8`）；`bi_object` 逻辑删仍不级联子树，App 需自底向上枚举子树并逐行置 `offlineDeleted=1`。
12. **`AssessAbsentMark` 无自然唯一键、`AssessManualInput` 另有 `(task_id, element_uuid)` 唯一键（P1）**：两者换新 `offlineUuid` 重录分别会产生重复行 / 撞键进入 `syncErrors`；修改同一项判定必须复用原 `offlineUuid`（§7.2 已修正自然键描述）。
13. ~~**致命异常无审计痕迹（P2）**~~：**已修复**。`SyncUploadServiceImpl` 已通过 `REQUIRES_NEW` 独立事务写入 `bi_sync_log` 的 `insert` 与 `updateStatus`，业务异常回滚时仍保留 `status=2` 失败记录。
14. **OSS 直传“已 PUT 未 confirm”孤儿（P2）**：已上传 OSS 但未确认的对象无 `bi_file_upload_registry` 记录，§11.3 #4 的清理 SQL 覆盖不到，公共读桶会永久残留，需补充 OSS 生命周期或对账任务。
15. **同步请求内全量重建 `user.db`（P2）**：`/sync/upload` 在同一 HTTP 请求内同步执行 `generateUserSqliteSync`，大项目/多任务可能超过 §3.2 建议的 60~120s 超时；大批量场景需异步化或分页重建。
16. **`bi_building.offline_uuid` 未兜底（P2）**：`insertBuildings` 未用 `offlineUuidOrNew`，存量桥梁 `offline_uuid` 为 NULL 时，type=6 立面照的 `offlineSubjectUuid` 反查会失败。

---

## 9. App 端实现参考（Vue.js + Capacitor）

### 9.1 安全 UUID 生成（禁止在生产使用 `Math.random()`）

```javascript
export function generateUuid() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = [...bytes].map(b => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}
export const generateUploadUuid = () => generateUuid().replace(/-/g, '')
```

### 9.2 表单登录与单锁拦截器

```javascript
// 登录必须使用 application/x-www-form-urlencoded
export async function login(username, password) {
  const params = new URLSearchParams({ username, password })
  const res = await axios.post('/jwt/login', params, {
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' }
  })
  if (res.data.code !== 0) throw new Error(res.data.msg || '登录失败')
  // 生产环境应使用 @capacitor/preferences 或系统加密存储，勿明文存 localStorage
  return res.data
}
```

### 9.3 `snake_case → camelCase` 载荷转换（必须执行）

```javascript
function toCamelCase(str) {
  return str.replace(/_([a-z0-9])/g, (_, ch) => ch.toUpperCase())
}

// 剔除不可篡改审计列、server_id 及仅 App 本地使用的列：
//   upload_uuid 存在于 bi_attachment；local_path/mime_type/file_name 为 App 侧本地字段
//   （不在服务端 DDL 内），统一在此剔除，防止误传未知键
const EXCLUDED_KEYS = new Set([
  'server_id', 'local_path', 'upload_uuid', 'mime_type', 'file_name',
  'create_by', 'create_time', 'update_by', 'update_time', 'is_offline_data'
])

// 仅提交本地增量变更行（严禁整表全量回传）
function filterIncrementalRows(rows) {
  return rows.filter(r => r.is_offline_data === 1 || r.offline_deleted === 1)
}

function mapRowToPayload(row) {
  const out = {}
  for (const [k, v] of Object.entries(row)) {
    if (EXCLUDED_KEYS.has(k)) continue
    out[toCamelCase(k)] = v
  }
  return out
}
```

### 9.4 批量预上传（真并发池 ≤3 + 正确读取文件/MIME）

```javascript
async function readLocalFile(localPath, fileName = 'photo.jpg', mimeType = 'image/jpeg') {
  const result = await Filesystem.readFile({ path: localPath, directory: Directory.Data })
  const bytes = Uint8Array.from(atob(result.data), c => c.charCodeAt(0))
  return new File([bytes], fileName, { type: mimeType })
}

async function runWithConcurrency(tasks, limit = 3) {
  let next = 0
  const workers = Array.from({ length: Math.min(limit, tasks.length) }, async () => {
    while (next < tasks.length) {
      const idx = next++
      await tasks[idx]()
    }
  })
  await Promise.all(workers)
}

// 阿里云 OSS 直传流程（V2 唯一附件上传路径）：
// 1) presign：POST /api/v2/sync/attachment/oss/presign（≤50项/批）拿到 objectKey/uploadUrl；
// 2) upload：使用并发池（limit ≤ 3）执行 fetch(uploadUrl, { method: 'PUT', headers: { 'Content-Type': mimeType }, body: file })；
// 3) confirm：POST /api/v2/sync/attachment/oss/confirm 拿回 minioId 并立刻写回本地 bi_attachment。
// 遇失败保留 bi_attachment.upload_uuid，不覆盖 user.db，待下次先 query 后补传。
```

### 9.5 安全原子替换 SQLite（必清 WAL 伴生文件 + 备份回滚）

```javascript
// SQLite 文件头 16 字节魔数："SQLite format 3\0"（建议按原始字节对比，避免 JS 字符串处理 \0 差异）
const SQLITE_MAGIC_BYTES = new Uint8Array([
  0x53, 0x51, 0x4c, 0x69, 0x74, 0x65, 0x20, 0x66,
  0x6f, 0x72, 0x6d, 0x61, 0x74, 0x20, 0x33, 0x00
])

// 注：readFirstBytes / fileExists / closeAllDbConnections / openAndRunIntegrityCheck
// 为平台适配桩函数，需按 Capacitor/Cordova SQLite 插件实际 API 实现。
async function verifySqliteHeader(path) {
  const stat = await Filesystem.stat({ path, directory: Directory.Data })
  if (!stat.size || stat.size < 4096) {
    throw new Error('离线包体积过小')
  }
  const head = await readFirstBytes(path, 16)
  if (head.length !== 16 || !SQLITE_MAGIC_BYTES.every((b, i) => head[i] === b)) {
    throw new Error('离线包不是有效的 SQLite 文件')
  }
}

// App 启动崩溃恢复：若在备份旧库与重命名新库之间发生崩溃，启动时自动从 .bak 三件套恢复
export async function recoverDatabaseIfNeeded(dbName = 'BridgeInspector.db') {
  const backupPath = `${dbName}.bak`
  if (await fileExists(dbName) || !(await fileExists(backupPath))) return
  for (const suffix of ['', '-wal', '-shm']) {
    if (await fileExists(`${backupPath}${suffix}`)) {
      await Filesystem.rename({ from: `${backupPath}${suffix}`, to: `${dbName}${suffix}`, directory: Directory.Data })
    }
  }
}

export async function downloadAndReplaceDatabase(url, dbName = 'BridgeInspector.db') {
  const tempPath = `${dbName}.tmp`
  const backupPath = `${dbName}.bak`
  const suffixes = ['', '-wal', '-shm']

  // 1. 下载至临时文件并校验 magic header（未通过则立即终止，不动旧库）
  await Filesystem.downloadFile({ url, path: tempPath, directory: Directory.Data })
  try {
    await verifySqliteHeader(tempPath)
  } catch (err) {
    await Filesystem.deleteFile({ path: tempPath, directory: Directory.Data }).catch(() => {})
    throw new Error('下载的离线包校验失败: ' + err.message)
  }

  // 2. 冻结 UI 写操作并关闭所有活跃连接
  await closeAllDbConnections()

  // 3. 先备份旧库三件套（.db / -wal / -shm），绝不先删 WAL！备份失败直接中止
  const backedUp = []
  for (const suffix of suffixes) {
    const src = `${dbName}${suffix}`
    const dst = `${backupPath}${suffix}`
    const exists = await fileExists(src)
    if (!exists) continue
    await Filesystem.rename({ from: src, to: dst, directory: Directory.Data }) // 严禁吞异常
    backedUp.push(suffix)
  }

  // 4. 原子替换 → 打开执行 PRAGMA integrity_check；失败则完整回滚三件套
  try {
    await Filesystem.rename({ from: tempPath, to: dbName, directory: Directory.Data })
    const integrity = await openAndRunIntegrityCheck(dbName) // 校验 PRAGMA integrity_check === 'ok'
    if (integrity !== 'ok') {
      throw new Error('PRAGMA integrity_check failed: ' + integrity)
    }
    for (const suffix of backedUp) {
      await Filesystem.deleteFile({ path: `${backupPath}${suffix}`, directory: Directory.Data }).catch(() => {})
    }
  } catch (err) {
    await Filesystem.deleteFile({ path: dbName, directory: Directory.Data }).catch(() => {})
    for (const suffix of backedUp) {
      await Filesystem.rename({ from: `${backupPath}${suffix}`, to: `${dbName}${suffix}`, directory: Directory.Data })
    }
    throw new Error('新离线包校验失败，已完整回滚旧库三件套: ' + err.message)
  }
}
```

> **并发写保护**：在开始同步（步骤 1）到 `downloadAndReplaceDatabase` 完成之前，App 必须禁用本地表单保存按钮或将新编辑写入内存/队列暂存，避免同步期间新增的数据被整库覆盖丢失。

---

## 10. DDL 治理与上线预检

- **唯一允许手改的 DDL 文件**：`sql/prod_v2_sync_migration.sql`（幂等演进）；`sql/bi_schema.sql` 为生产快照，**禁止手工修改**。生产库变更必须由人工执行。
- 关键演进段：
  - **第八·九部分**：`bi_attachment.offline_uuid` 去重并加唯一键 `uk_attachment_offline_uuid`；
  - **第八·十部分**：幂等预上传登记表 `bi_file_upload_registry`（`uk_file_upload_registry_upload_uuid`）；
  - **第八·十一部分**：5230 评定六表（3 张人工判定 + 3 张结果）+ `bi_span_evaluation.unit_id`；
  - **第八·十二部分**：`DROP TABLE IF EXISTS bi_span_component_part;`（退役旧锚定表）。

**上线/测试库预检 SQL：**

```sql
SHOW TABLES LIKE 'bi_file_upload_registry';
SHOW INDEX FROM bi_file_upload_registry WHERE Key_name = 'uk_file_upload_registry_upload_uuid';
SHOW TABLES LIKE 'bi_assess_%';                             -- 期望 6 张（3 张人工判定：manual_input/absent_mark/single_control_mark + 3 张历史结果表；本分支只同步人工判定 3 表）
SHOW TABLES LIKE 'bi_span_component_part';                 -- 期望 0 行（空）
-- 部署环境与 OSS 预检：
-- 1) OSS_V2_ATTACHMENT_ENABLED=true 且已注入 OSS_ACCESS_KEY_ID / OSS_ACCESS_KEY_SECRET
-- 2) OSS_V2_ATTACHMENT_BUCKET 指向独立公共读 Bucket（关闭列表权限与公共写）；V1 bi-upload-large 保持私有
```

---

## 11. 测试矩阵与调试排查

### 11.1 自动化测试清单

| 模块 | 测试类 | 类型 / 用例数 | 覆盖要点 |
|---|---|---|---|
| `bi-api` | `ApiControllerV2Test` | 单测 / 17 | 预上传双模式、`batch`/`query` 校验、`sqlite` 分支 |
| `bi-api` | `OssV2AttachmentServiceTest` | 单测 / 4 | OSS 预签名幂等、路径校验、`oss://` 登记、并发补偿 |
| `bi-biz` | `SyncAttachmentServiceImplTest` | 单测 / 14 | 幂等零流量、残缺登记、缩略图、并发负方补偿、批内重复、回查保序 |
| `bi-biz` | `SyncUploadAssessMarksTest` | 单测 / 10 | 人工判定三数组增/改/物理删/反查阻断/值域校验 |
| `bi-biz` | `SyncUploadServiceImplTest` | 单测 / 9 | `bi_object` 收敛失败/`parentUuid` 校验、`element`/`disease`/`diseaseDetail` 外键阻断、删病害局部级联 |
| `bi-biz` | `SqliteServiceTest` | 单测 / 7 | 两类包表清单、DDL、`upload_uuid` 列断言 |
| `ruoyi-admin` | `OssV2AttachmentE2ETest` | E2E / 8 | 真实阿里云 OSS：presign/PUT/confirm、幂等、归属校验、Content-Type、混合失败、控制器校验 |
| `ruoyi-admin` | `AppOfflineWorkflowE2ETest` | E2E / 1 | 下载 `common.db`（21 个桥型模板）+ `GET` 复用/按需 `POST` 生成并下载 `user.db` → 按模板补充 `bi_object` 树 → 构件页录入 3 条病害与 5 张测试 JPEG（关联 `LEAF_OBJECT` 与 `PART`）→ 两批同步 + `query` 回查 + 阿里云 OSS 批量直传 + 人工判定落库（详见 §2.2 及实测耗时参考） |

### 11.2 本地执行命令（JDK 17 + Docker MySQL 3307 + MinIO 9000）

```bash
export JAVA_HOME=/Users/qixin/Library/Java/JavaVirtualMachines/corretto-17.0.14/Contents/Home

# 纯单测（无需容器）
mvn -pl bi-biz -am -Dtest=SqliteServiceTest,SyncAttachmentServiceImplTest,SyncUploadAssessMarksTest test
mvn -pl bi-api -am -Dtest=ApiControllerV2Test,OssV2AttachmentServiceTest test

# E2E 测试（默认跳过 ruoyi-admin 测试，需显式开启）
mvn -pl ruoyi-admin -am \
  -Dskip.admin.tests=false \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=AppOfflineWorkflowE2ETest \
  -DargLine="-Dspring.datasource.druid.master.url=jdbc:mysql://localhost:3307/bi_test?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=GMT%2B8 -Dspring.datasource.druid.master.username=root -Dspring.datasource.druid.master.password=root -Dminio.endpoint=http://localhost:9000 -Dminio.url=http://localhost:9000" \
  test
```

> **踩坑提醒**：修改 `bi-biz`/`bi-api` 后若用 `mvn spring-boot:run` 联调，必须先执行 `mvn -pl bi-biz,bi-api -am install -DskipTests`，否则会加载 `~/.m2` 中的旧 jar。

### 11.3 常用排查 SQL

```sql
-- 1) 最近同步批次（注意：批内存在逐行错误时 status 仍可能为 1）
SELECT sync_uuid, status, client_info, remark, create_time
FROM bi_sync_log WHERE user_id = ? ORDER BY create_time DESC LIMIT 20;

-- 2) UUID → 服务端 ID 映射
SELECT entity_type, offline_uuid, server_id, sync_uuid, create_time
FROM bi_id_mapping WHERE offline_uuid = 'xxx';

-- 3) 预上传登记表残缺检查（指向的 bi_file_map 行被删时接口会报“登记状态不一致”）
SELECT r.upload_uuid, r.file_map_id, fm.id AS file_map_exists
FROM bi_file_upload_registry r
LEFT JOIN bi_file_map fm ON fm.id = r.file_map_id
WHERE fm.id IS NULL;

-- 4) 孤儿预上传文件候选（登记满 30 天且未被 bi_attachment 引用，清理前需人工复核）
SELECT r.id, r.upload_uuid, r.file_map_id, r.thumb_file_map_id, r.create_time
FROM bi_file_upload_registry r
LEFT JOIN bi_attachment a1 ON a1.minio_id = r.file_map_id OR a1.thumb_minio_id = r.file_map_id
LEFT JOIN bi_attachment a2 ON r.thumb_file_map_id IS NOT NULL
                          AND (a2.minio_id = r.thumb_file_map_id OR a2.thumb_minio_id = r.thumb_file_map_id)
WHERE r.create_time < DATE_SUB(NOW(), INTERVAL 30 DAY)
  AND a1.id IS NULL AND a2.id IS NULL;
```

> 仓库内排查与联调工具：`app-end/make_demo_user_db.py`（生成现场离线两阶段样例 `user.db`）；`sync_test_tool.py` 与 `json/BI-API.postman_collection.json` 仍包含旧 MinIO 通道或已清理端点示例，联调前请以本文档 §3 契约为准并按需更新。

---

## 12. 常见问题（FAQ）

- **Q1：为什么不能直接把 `user.db` 的 `SELECT *` 行放进 `/sync/upload`？**  
  SQLite 为 `snake_case`，后端 `fastjson` 反序列化要求 `camelCase`，必须经过 §9.3 转换并剔除本地专用列。
- **Q2：`bi_object` 增量新增（含新增 `UNIT`）时要不要重传云端下发的 `ROOT`/`UNIT` 节点？**  
  不需要。`parentUuid` 直接引用 `user.db` 中 `ROOT`/`UNIT` 的 `offline_uuid`，服务端会回查云端补齐。
- **Q3：重拍病害照片如何避免重复附件行和 `attachment_count` 翻倍？**  
  保留原附件 `offlineUuid`，为新照片生成**新 `uploadUuid`** 直传 OSS 并 confirm 拿新 `minioId`，再提交 `attachments[]`，服务端按 `offlineUuid` 覆盖更新并重算数量。
- **Q4：返回 `服务端登记状态不一致，请联系管理员` 怎么办？**  
  说明 `bi_file_upload_registry` 指向的 `bi_file_map` 记录已缺失，**不要换 `uploadUuid` 硬传**，交后端排查存储/数据库一致性。
- **Q5：V1 老版 App 上传接口和 `OssBridgeUploadUtil` 还能删吗？**  
  **不能**。为兼容老版 App，V1 的 `/api/upload/bridgeData`、`/api/upload/bridgeData/oss` 等接口保持原样不动；仅 V2 通道 B（`/api/v2/sync/attachment/oss`）废止移除。
- **Q6：为什么新旧 `user.db` 替换后有时出现旧数据或打不开库？**  
  服务端生成的是 WAL 模式 SQLite，替换主 `.db` 前未删除旧 `-wal`/`-shm` 文件会导致日志错乱，务必使用 §9.5 的完整替换流程。
- **Q7：切换为阿里云 OSS 直传会影响 ECS 上已有的 MinIO 历史文件吗？**  
  **不会**。新方案采用“存量 MinIO 保留 + 增量 V2 走 OSS 直传”并存模式：仅对新增 V2 直传记录在 `bi_file_map.newName` 写入 `oss://` 前缀，`FileMapServiceImpl` 自动按前缀路由读流与 URL，历史 MinIO 文件不迁移、不修改，MySQL 也无需改表结构。
