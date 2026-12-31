package edu.whut.cs.bi.biz.service.impl;

import edu.whut.cs.bi.biz.config.MinioConfig;
import edu.whut.cs.bi.biz.domain.*;
import edu.whut.cs.bi.biz.domain.vo.SqliteVo;
import edu.whut.cs.bi.biz.mapper.*;
import edu.whut.cs.bi.biz.service.AttachmentService;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.io.File;
import java.io.FileInputStream;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.Date;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * SQLite 数据库文件生成服务
 *
 * 模块化支持：
 * 1. 项目级：全量数据
 * 2. 用户级：bi_project, bi_building, bi_task
 * 3. 结构物级：bi_object, bi_element, bi_attachment, bi_disease,
 * bi_disease_detail, bi_file_map, bi_span_element_part
 * 4. 共用基础级：5230 模板/叶子部件/病害字典等 10 张基础表
 * 5. 任务业务级（用户包）：bi_assess_manual_input/bi_assess_absent_mark/
 * bi_assess_single_control_mark 三张 5230 人工判定表（2026-10 新增）
 *
 * <p>2026-10-15：离线包由旧标 bi_component/bi_span_component_part 链切换为新标
 * bi_element/bi_span_element_part 链（JTG/T 5230—2026）；bi_span_component_part
 * 已于 2026-10-27 退役，bi_component 链 MySQL 侧冻结保留、仅不再下发。</p>
 *
 * @author Antigravity
 */
@Service
@Slf4j
public class SqliteService {

    @Resource
    private TaskMapper taskMapper;
    @Resource
    private BuildingMapper buildingMapper;
    @Resource
    private BiObjectMapper biObjectMapper;
    @Resource
    private ElementMapper elementMapper;
    @Resource
    private DiseaseMapper diseaseMapper;
    @Resource
    private DiseaseDetailMapper diseaseDetailMapper;
    @Resource
    private AttachmentService attachmentService;
    @Resource
    private ProjectMapper projectMapper;
    @Resource
    private FileMapMapper fileMapMapper;
    @Resource
    private UserSqliteMapper userSqliteMapper;
    @Resource
    private BiTemplateObjectMapper biTemplateObjectMapper;
    @Resource
    private DiseaseTypeMapper diseaseTypeMapper;
    @Resource
    private DiseaseScaleMapper diseaseScaleMapper;
    @Resource
    private SpanElementPartMapper spanElementPartMapper;
    @Autowired
    private AssessManualInputMapper assessManualInputMapper;
    @Autowired
    private AssessAbsentMarkMapper assessAbsentMarkMapper;
    @Autowired
    private AssessSingleControlMarkMapper assessSingleControlMarkMapper;
    @Resource
    private PropertyMapper propertyMapper;
    @Resource
    private LeafObjectMapper leafObjectMapper;
    @Resource
    private LoDiseaseTypeMapper loDiseaseTypeMapper;
    @Resource
    private LoDiseasePositionMapper loDiseasePositionMapper;
    @Resource
    private MaterialDurabilityMapper materialDurabilityMapper;
    @Resource
    private RepairStrengtheningStructureMapper repairStrengtheningStructureMapper;
    @Resource
    private MdDiseaseTypeMapper mdDiseaseTypeMapper;
    @Resource
    private RssDiseaseTypeMapper rssDiseaseTypeMapper;

    @Resource
    private TemplateObjectLeafObjectMapper templateObjectLeafObjectMapper;

    @Autowired
    private MinioClient minioClient;
    @Autowired
    private MinioConfig minioConfig;

    private final ConcurrentHashMap<String, Long> lastTriggerTime = new ConcurrentHashMap<>();
    private static final long DEBOUNCE_MS = 5000;

    // ======================== API 入口 ========================

    /**
     * 按用户同步生成核心表 SQLite (供闭环强一致性使用)
     */
    public SqliteVo generateUserSqliteSync(Long userId) {
        if (userId == null)
            return null;

        long t0 = System.currentTimeMillis();
        log.info("[SQLite] 开始为用户 {} 生成核心表 SQLite (同步)", userId);
        File sqliteFile = null;
        try {
            sqliteFile = doGenerateUserSqlite(userId);
            long tGen = System.currentTimeMillis();
            if (sqliteFile != null && sqliteFile.exists()) {
                long fileSize = sqliteFile.length();
                String fileMapId = uploadToMinio(sqliteFile, "user_" + userId + ".db");
                long tUpload = System.currentTimeMillis();
                updateUserSqliteRef(userId, fileMapId, fileSize);
                SqliteVo vo = getUserSqliteUrl(userId);
                long tEnd = System.currentTimeMillis();
                log.info("[SQLite] 用户 {} 核心包上传成功 (同步) | 总耗时={}ms (生成={}ms, 上传MinIO={}ms, 更新引用={}ms, 大小={}KB)",
                        userId, tEnd - t0, tGen - t0, tUpload - tGen, tEnd - tUpload, fileSize / 1024);
                return vo;
            }
        } catch (Exception e) {
            log.error("[SQLite] 用户 {} 生成失败 (同步) | 耗时={}ms", userId, System.currentTimeMillis() - t0, e);
        } finally {
            cleanupTempFile(sqliteFile);
        }
        return null;
    }


    /**
     * 获取用户的 SQLite 文件同步信息
     */
    public SqliteVo getUserSqliteUrl(Long userId) {
        UserSqlite us = userSqliteMapper.selectUserSqliteByUserId(userId);
        if (us == null || us.getMinioId() == null)
            return null;
        return getVoFromFileMapId(us.getMinioId(), us.getPackageSize());
    }

    /**
     * 生成通用基础核心数据 SQLite (模板、病害类型、标度)
     */
    public SqliteVo generateCommonBaseSqlite() {
        log.info("[SQLite] 开始生成通用基础核心表 SQLite");
        File sqliteFile = null;
        try {
            sqliteFile = doGenerateCommonBaseSqlite();
            if (sqliteFile != null && sqliteFile.exists()) {
                String fileMapId = uploadToMinio(sqliteFile, "common_base.db");
                log.info("[SQLite] 通用基础核心包上传成功");
                return getVoFromFileMapId(Long.valueOf(fileMapId), sqliteFile.length() / 1024 + " KB");
            }
        } catch (Exception e) {
            log.error("[SQLite] 通用基础核心包生成失败", e);
        } finally {
            cleanupTempFile(sqliteFile);
        }
        return null;
    }

    private SqliteVo getVoFromFileMapId(Long fileMapId, String size) {
        FileMap fm = fileMapMapper.selectFileMapById(fileMapId);
        if (fm == null)
            return null;
        String objName = fm.getNewName();
        String url = minioConfig.getUrl() + "/" + minioConfig.getBucketName() + "/"
                + objName.substring(0, 2) + "/" + objName;
        SqliteVo vo = new SqliteVo();
        vo.setUrl(url);
        vo.setTimestamp(fm.getCreateTime());
        vo.setSize(size);
        return vo;
    }

    // ======================== 核心生成逻辑 ========================

    private File doGenerateProjectSqlite(Long projectId) throws Exception {
        List<Task> tasks = taskMapper.selectFullTaskListByProjectId(projectId);
        if (tasks.isEmpty())
            return null;

        List<Long> bIds = tasks.stream().map(Task::getBuildingId).filter(Objects::nonNull).distinct()
                .collect(Collectors.toList());
        List<Building> buildings = bIds.isEmpty() ? Collections.emptyList() : buildingMapper.selectBuildingsByIds(bIds);
        Project project = projectMapper.selectProjectById(projectId);

        File tempFile = File.createTempFile("project_" + projectId + "_", ".db");
        try (Connection conn = connect(tempFile)) {
            createAllTables(conn);
            if (project != null)
                insertProjects(conn, Collections.singletonList(project));
            insertTasks(conn, tasks);
            insertBuildings(conn, buildings);

            // 递归查询 Inspection Data (Objects -> Elements -> Diseases)
            exportInspectionData(conn, bIds, buildings);
            conn.commit();
        }
        return tempFile;
    }

    private File doGenerateUserSqlite(Long userId) throws Exception {
        long tStart = System.currentTimeMillis();
        // 1. 获取关联项目
        List<Project> projects = projectMapper.selectProjectList(new Project(), userId, null);
        if (projects.isEmpty())
            return null;
        long tProjects = System.currentTimeMillis();

        List<Long> pIds = projects.stream().map(Project::getId).distinct().collect(Collectors.toList());

        // 2. 批量获取关联任务（消除按项目 N+1）
        List<Task> tasks = pIds.isEmpty() ? Collections.emptyList()
                : taskMapper.selectFullTaskListByProjectIds(pIds);
        long tTasks = System.currentTimeMillis();

        // 3. 获取所有桥梁记录（仅查一次，后续复用传入 exportInspectionData）
        List<Long> bIds = tasks.stream().map(Task::getBuildingId).filter(Objects::nonNull).distinct()
                .collect(Collectors.toList());
        List<Building> buildings = bIds.isEmpty() ? Collections.emptyList() : buildingMapper.selectBuildingsByIds(bIds);
        long tBuildings = System.currentTimeMillis();

        File tempFile = File.createTempFile("user_" + userId + "_", ".db");
        long tAssess = tBuildings;
        long tInspect = tBuildings;
        long tProps = tBuildings;
        int propCount = 0;
        try (Connection conn = connect(tempFile)) {
            // 合并创建用户级与桥梁检查级相关的所有表（新标 bi_element 链）
            createTables(conn, "bi_project", "bi_building", "bi_task", "bi_object", "bi_element", "bi_disease",
                    "bi_disease_detail", "bi_attachment", "bi_file_map", "bi_span_element_part", "bi_property",
                    "bi_assess_manual_input", "bi_assess_absent_mark", "bi_assess_single_control_mark");

            insertProjects(conn, projects);
            insertBuildings(conn, buildings);
            insertTasks(conn, tasks);

            // 5230 人工判定（任务级业务数据）：随用户包下发，供 App 离线编辑后 upsert 回传
            List<Long> taskIds = tasks.stream().map(Task::getId).distinct().collect(Collectors.toList());
            if (!taskIds.isEmpty()) {
                insertAssessManualInputs(conn, assessManualInputMapper.selectByTaskIds(taskIds));
                insertAssessAbsentMarks(conn, assessAbsentMarkMapper.selectByTaskIds(taskIds));
                insertAssessSingleControlMarks(conn, assessSingleControlMarkMapper.selectByTaskIds(taskIds));
            }
            tAssess = System.currentTimeMillis();

            // 4. 将所有关联桥梁的检查数据 (部件结构树、病害、照片等) 直接装填入此单一 DB
            if (!bIds.isEmpty()) {
                exportInspectionData(conn, bIds, buildings);
                tInspect = System.currentTimeMillis();

                // 批量获取并插入桥梁相关的属性数据 (bi_property，消除按桥梁 N+1)
                List<Long> rootPropertyIds = buildings.stream()
                        .map(Building::getRootPropertyId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .collect(Collectors.toList());
                if (!rootPropertyIds.isEmpty()) {
                    List<Property> properties = propertyMapper.selectAllChildrenByIds(rootPropertyIds);
                    if (properties != null && !properties.isEmpty()) {
                        propCount = properties.size();
                        insertProperties(conn, properties);
                    }
                }
                tProps = System.currentTimeMillis();
            } else {
                tInspect = tAssess;
                tProps = tAssess;
            }
            conn.commit();
        }
        long tCommit = System.currentTimeMillis();
        log.info("[SQLite] 用户 {} 构包明细 | 总耗时={}ms | projects={}({}ms), tasks={}({}ms), buildings={}({}ms), 人工判定={}ms, inspection={}ms, properties={}({}ms), commit={}ms",
                userId, tCommit - tStart,
                projects.size(), tProjects - tStart,
                tasks.size(), tTasks - tProjects,
                buildings.size(), tBuildings - tTasks,
                tAssess - tBuildings,
                tInspect - tAssess,
                propCount, tProps - tInspect,
                tCommit - tProps);
        return tempFile;
    }

    private File doGenerateCommonBaseSqlite() throws Exception {
        // 1. 获取基础数据：仅下发 JTG/T 5230—2026 新规范字典（旧 H21 模板/病害类型/标度不下发）。
        //    4 张绑定表(lo/md/rss)无 std_version 列且种子只含 5230 数据，全量即 5230。
        final String STD_5230 = "5230-2026";
        BiTemplateObject templateQuery = new BiTemplateObject();
        templateQuery.setStdVersion(STD_5230);
        List<BiTemplateObject> templateObjects = biTemplateObjectMapper
                .selectBiTemplateObjectList(templateQuery);
        LeafObject leafQuery = new LeafObject();
        leafQuery.setStdVersion(STD_5230);
        List<LeafObject> leafObjects = leafObjectMapper.selectLeafObjectList(leafQuery);
        List<LoDiseaseType> loDiseaseTypes = loDiseaseTypeMapper.selectLoDiseaseTypeList(new LoDiseaseType());
        DiseaseType diseaseTypeQuery = new DiseaseType();
        diseaseTypeQuery.setStdVersion(STD_5230);
        List<DiseaseType> diseaseTypes = diseaseTypeMapper.selectDiseaseTypeList(diseaseTypeQuery);
        DiseaseScale diseaseScaleQuery = new DiseaseScale();
        diseaseScaleQuery.setStdVersion(STD_5230);
        List<DiseaseScale> diseaseScales = diseaseScaleMapper.selectDiseaseScaleList(diseaseScaleQuery);
        List<LoDiseasePosition> loDiseasePositions = loDiseasePositionMapper
                .selectLoDiseasePositionList(new LoDiseasePosition());
        MaterialDurability materialQuery = new MaterialDurability();
        materialQuery.setStdVersion(STD_5230);
        List<MaterialDurability> materialDurabilities = materialDurabilityMapper
                .selectMaterialDurabilityList(materialQuery);
        RepairStrengtheningStructure rssDictQuery = new RepairStrengtheningStructure();
        rssDictQuery.setStdVersion(STD_5230);
        List<RepairStrengtheningStructure> repairStrengtheningStructures = repairStrengtheningStructureMapper
                .selectRepairStrengtheningStructureList(rssDictQuery);
        List<MdDiseaseType> mdDiseaseTypes = mdDiseaseTypeMapper.selectMdDiseaseTypeList(new MdDiseaseType());
        List<RssDiseaseType> rssDiseaseTypes = rssDiseaseTypeMapper.selectRssDiseaseTypeList(new RssDiseaseType());
        List<TemplateObjectLeafObject> templateLeafBindings = templateObjectLeafObjectMapper
                .selectTemplateObjectLeafObjectList(new TemplateObjectLeafObject());

        File tempFile = File.createTempFile("common_base_", ".db");
        try (Connection conn = connect(tempFile)) {
            createTables(conn, "bi_template_object", "bi_template_object_leaf_object", "bi_leaf_object",
                    "bi_lo_disease_type", "bi_disease_type",
                    "bi_disease_scale", "bi_lo_disease_position", "bi_material_durability",
                    "bi_repair_strengthening_structure", "bi_md_disease_type", "bi_rss_disease_type");
            insertTemplateObjects(conn, templateObjects);
            insertTemplateObjectLeafObjects(conn, templateLeafBindings);
            insertLeafObjects(conn, leafObjects);
            insertLoDiseaseTypes(conn, loDiseaseTypes);
            insertDiseaseTypes(conn, diseaseTypes);
            insertDiseaseScales(conn, diseaseScales);
            insertLoDiseasePositions(conn, loDiseasePositions);
            insertMaterialDurabilities(conn, materialDurabilities);
            insertRepairStrengtheningStructures(conn, repairStrengtheningStructures);
            insertMdDiseaseTypes(conn, mdDiseaseTypes);
            insertRssDiseaseTypes(conn, rssDiseaseTypes);
            conn.commit();
        }
        return tempFile;
    }

    private void exportInspectionData(Connection conn, List<Long> buildingIds, List<Building> buildings) throws Exception {
        long tStart = System.currentTimeMillis();
        // 双树下发：同时收集旧规范树根(rootObjectId) + 新规范树根(newRootObjectId)，
        // 支撑新规范病害发展趋势对多期历史检测数据的比对。
        List<Long> rootObjectIds = new ArrayList<>();
        for (Building b : buildings) {
            if (b.getRootObjectId() != null) rootObjectIds.add(b.getRootObjectId());
            if (b.getNewRootObjectId() != null) rootObjectIds.add(b.getNewRootObjectId());
        }
        rootObjectIds = rootObjectIds.stream().distinct().collect(Collectors.toList());

        // 批量递归查询所有树根及其子节点（消除 2*N 循环往返与无用自连接）
        List<BiObject> allObjects = rootObjectIds.isEmpty() ? Collections.emptyList()
                : biObjectMapper.selectObjectsAndChildrenByRootIds(rootObjectIds);
        if (allObjects == null) {
            allObjects = Collections.emptyList();
        }
        long tObj = System.currentTimeMillis();

        List<Long> oIds = allObjects.stream().map(BiObject::getId).distinct().collect(Collectors.toList());
        List<Element> elements = oIds.isEmpty() ? Collections.emptyList()
                : elementMapper.selectElementsByBiObjectIds(oIds);
        List<Disease> diseases = diseaseMapper.selectDiseasesByBuildingIds(buildingIds);
        List<Long> dIds = diseases.stream().map(Disease::getId).collect(Collectors.toList());
        List<DiseaseDetail> details = dIds.isEmpty() ? Collections.emptyList()
                : diseaseDetailMapper.selectDiseaseDetailsByDiseaseIds(dIds);
        long tEd = System.currentTimeMillis();

        List<Attachment> attachments = new ArrayList<>();
        if (!dIds.isEmpty())
            attachments.addAll(attachmentService.getAttachmentBySubjectIds(dIds));

        // 导出构件-桥跨-部件映射 (2026新标 bi_span_element_part, App端锚定；一次 IN 批量查询)
        List<SpanElementPart> spanRels = oIds.isEmpty() ? Collections.emptyList()
                : spanElementPartMapper.selectBySpanIds(oIds);

        if (!buildingIds.isEmpty()) {
            // 桥梁正/侧立面照片(type=6)按 building_id 挂载，SQL 层过滤类型减少无效行传输
            List<Attachment> bAtts = attachmentService.getAttachmentBySubjectIdsAndType(buildingIds, 6);
            if (bAtts != null) {
                attachments.addAll(bAtts);
            }
        }
        if (!oIds.isEmpty()) {
            // 部件当前照片(type=8)挂载在 PART 节点(bi_object)上，SQL 层过滤类型减少无效行传输
            List<Attachment> oAtts = attachmentService.getAttachmentBySubjectIdsAndType(oIds, 8);
            if (oAtts != null) {
                attachments.addAll(oAtts);
            }
        }
        long tAtt = System.currentTimeMillis();

        // 搜集所有关联的文件 ID (原图和缩略图)
        List<Long> mIds = attachments.stream()
                .flatMap(a -> java.util.stream.Stream.of(a.getMinioId(), a.getThumbMinioId()))
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        List<FileMap> fMaps = mIds.isEmpty() ? Collections.emptyList() : fileMapMapper.selectFileMapByIds(mIds);
        long tFm = System.currentTimeMillis();

        insertBiObjects(conn, allObjects);
        insertElements(conn, elements);
        insertDiseases(conn, diseases);
        insertDiseaseDetails(conn, details);
        insertAttachments(conn, attachments);
        insertFileMaps(conn, fMaps);
        if (!spanRels.isEmpty()) {
            insertSpanElementParts(conn, spanRels);
        }
        long tWrite = System.currentTimeMillis();
        log.info("[SQLite] exportInspectionData 明细 | 总耗时={}ms | roots={}, objects={}({}ms), elements={}/diseases={}/details={}({}ms), spanRels={}/attachments={}({}ms), fileMaps={}({}ms), writeSQLite={}ms",
                tWrite - tStart,
                rootObjectIds.size(), allObjects.size(), tObj - tStart,
                elements.size(), diseases.size(), details.size(), tEd - tObj,
                spanRels.size(), attachments.size(), tAtt - tEd,
                fMaps.size(), tFm - tAtt,
                tWrite - tFm);
    }

    // ======================== 辅助方法 ========================

    private Connection connect(File file) throws SQLException {
        try {
            // 某些运行方式下 SPI 自动注册不会生效，这里显式加载避免 No suitable driver
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC 驱动未加载，请检查 org.xerial:sqlite-jdbc 依赖是否在运行时类路径中", e);
        }

        String jdbcUrl = "jdbc:sqlite:" + file.getAbsolutePath();
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA synchronous=NORMAL");
        }
        conn.setAutoCommit(false);
        return conn;
    }

    private boolean isDebounced(String key) {
        long now = System.currentTimeMillis();
        Long last = lastTriggerTime.get(key);
        if (last != null && now - last < DEBOUNCE_MS)
            return true;
        lastTriggerTime.put(key, now);
        return false;
    }

    private void cleanupTempFile(File file) {
        if (file != null && file.exists())
            file.delete();
    }

    private String uploadToMinio(File file, String oldName) throws Exception {
        String objectName = UUID.randomUUID().toString().replace("-", "") + ".db";
        try (FileInputStream fis = new FileInputStream(file)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(objectName.substring(0, 2) + "/" + objectName)
                    .stream(fis, file.length(), -1)
                    .contentType("application/x-sqlite3")
                    .build());
        }
        FileMap fm = new FileMap();
        fm.setOldName(oldName);
        fm.setNewName(objectName);
        fm.setCreateTime(new Date());
        fm.setCreateBy("system");
        fileMapMapper.insertFileMap(fm);
        return fm.getId().toString();
    }

    private void updateUserSqliteRef(Long userId, String fileMapId, long size) {
        UserSqlite us = userSqliteMapper.selectUserSqliteByUserId(userId);
        boolean exists = (us != null);
        if (!exists)
            us = new UserSqlite();
        us.setUserId(userId);
        us.setMinioId(Long.valueOf(fileMapId));
        us.setPackageTime(new Date());
        us.setUpdateTime(new Date());
        us.setPackageSize(size / 1024 + " KB");
        if (exists)
            userSqliteMapper.updateUserSqlite(us);
        else {
            // 查询按 del_flag='0' 过滤，新插入显式置 '0' 双保险（列默认值亦为 '0'）
            us.setDelFlag("0");
            userSqliteMapper.insertUserSqlite(us);
        }
    }

    // ======================== DDL/DML ========================

    private void createAllTables(Connection conn) throws SQLException {
        createTables(conn, "bi_project", "bi_building", "bi_task", "bi_object", "bi_element", "bi_disease",
                "bi_disease_detail", "bi_attachment", "bi_file_map", "bi_span_element_part",
                "bi_assess_manual_input", "bi_assess_absent_mark", "bi_assess_single_control_mark");
    }

    private void createTables(Connection conn, String... tableNames) throws SQLException {
        Set<String> set = new HashSet<>(Arrays.asList(tableNames));
        try (Statement s = conn.createStatement()) {
            if (set.contains("bi_project"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_project (id INTEGER PRIMARY KEY, name TEXT, year INTEGER, status TEXT, code TEXT, start_date TEXT, end_date TEXT, std_version TEXT)");
            if (set.contains("bi_task"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_task (id INTEGER PRIMARY KEY, building_id INTEGER, project_id INTEGER, status TEXT, evaluation_result INTEGER, type INTEGER, std_version TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_building"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_building (id INTEGER PRIMARY KEY, name TEXT, is_leaf TEXT, status TEXT, del_flag TEXT, longitude REAL, latitude REAL, altitude REAL, address TEXT, area TEXT, line TEXT, admin_dept TEXT, weight REAL, video_feed TEXT, root_object_id INTEGER, new_root_object_id INTEGER, root_property_id INTEGER, remark TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, offline_uuid TEXT, offline_deleted INTEGER DEFAULT 0)");
            if (set.contains("bi_object"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_object (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, parent_id INTEGER, name TEXT, ancestors TEXT, status TEXT, del_flag TEXT, longitude REAL, latitude REAL, altitude REAL, position TEXT, area TEXT, admin_dept TEXT, weight REAL, standard_weight REAL, video_feed TEXT, props TEXT, template_object_id INTEGER, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT, parent_uuid TEXT, is_offline_data INTEGER DEFAULT 0, node_type TEXT, bridge_type TEXT, gamma REAL, omega INTEGER, props_json TEXT, span_no INTEGER, is_main_component INTEGER, offline_deleted INTEGER DEFAULT 0)");
            if (set.contains("bi_element"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_element (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, bi_object_id INTEGER, material_durability_id INTEGER, name TEXT, code TEXT, status TEXT, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT, object_uuid TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0)");
            if (set.contains("bi_disease"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_disease (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, position TEXT, position_number TEXT, type TEXT, disease_type_id INTEGER, description TEXT, level TEXT, quantity TEXT, units TEXT, nature TEXT, participate_assess TEXT, deduct_points INTEGER, img_no_exp TEXT, project_id INTEGER, bi_object_id INTEGER, bi_object_name TEXT, building_id INTEGER, component_id INTEGER, commit_type TEXT, local_id TEXT, remark TEXT, cause TEXT, repair_recommendation TEXT, crack_type TEXT, development_trend TEXT, detection_method TEXT, attachment_count INTEGER, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, task_id INTEGER, building_uuid TEXT, object_uuid TEXT, element_uuid TEXT, leaf_object_id INTEGER, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0)");
            if (set.contains("bi_file_map"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_file_map (id INTEGER PRIMARY KEY, old_name TEXT, new_name TEXT, create_time TEXT, update_time TEXT, create_by TEXT, file_type TEXT)");
            if (set.contains("bi_attachment"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_attachment (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, name TEXT, subject_id INTEGER, type INTEGER, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, weight REAL, minio_id INTEGER, thumb_minio_id INTEGER, offline_subject_uuid TEXT, upload_uuid TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0)");
            if (set.contains("bi_disease_detail"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_disease_detail (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, disease_id INTEGER, reference1_location TEXT, reference1_location_start REAL, reference1_location_end REAL, reference2_location TEXT, reference2_location_start REAL, reference2_location_end REAL, length1 REAL, length2 REAL, length3 REAL, width REAL, height_depth REAL, crack_width REAL, area_length REAL, area_width REAL, area_identifier INTEGER, deformation REAL, angle INTEGER, numerator_ratio INTEGER, denominator_ratio INTEGER, length_range_start REAL, length_range_end REAL, width_range_start REAL, width_range_end REAL, height_depth_range_start REAL, height_depth_range_end REAL, crack_width_range_start REAL, crack_width_range_end REAL, area_range_start REAL, area_range_end REAL, deformation_range_start REAL, deformation_range_end REAL, angle_range_start REAL, angle_range_end REAL, other TEXT, disease_uuid TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0)");

            // 基础模板表
            if (set.contains("bi_template_object"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_template_object (id INTEGER PRIMARY KEY, parent_id INTEGER, name TEXT, ancestors TEXT, status TEXT, del_flag TEXT, weight REAL, props TEXT, order_num INTEGER, gamma REAL, omega INTEGER, category_i TEXT, std_version TEXT, node_code TEXT, node_type TEXT, is_main_component INTEGER, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_template_object_leaf_object"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_template_object_leaf_object (id INTEGER PRIMARY KEY, template_object_id INTEGER, leaf_object_id INTEGER, create_time TEXT)");
            // 5230 叶子部件字典 + 叶子部件-病害类型绑定
            if (set.contains("bi_leaf_object"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_leaf_object (id INTEGER PRIMARY KEY, code TEXT, name TEXT, structure_layer TEXT, order_num INTEGER, std_version TEXT, status TEXT, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_lo_disease_type"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_lo_disease_type (id INTEGER PRIMARY KEY, leaf_object_id INTEGER, disease_type_id INTEGER, create_time TEXT)");
            if (set.contains("bi_disease_type"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_disease_type (id INTEGER PRIMARY KEY, code TEXT, name TEXT, max_scale INTEGER, min_scale INTEGER, status TEXT, threshold INTEGER, group_name TEXT, std_version TEXT, scale_type TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_disease_scale"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_disease_scale (id INTEGER PRIMARY KEY, type_code TEXT, scale INTEGER, qualitative_description TEXT, quantitative_description TEXT, status TEXT, std_version TEXT, metric_key TEXT, value_lower REAL, value_upper REAL, unit TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_lo_disease_position"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_lo_disease_position (id INTEGER PRIMARY KEY, leaf_object_id INTEGER, position TEXT, ref1 TEXT, ref2 TEXT, create_time TEXT)");
            if (set.contains("bi_material_durability"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_material_durability (id INTEGER PRIMARY KEY, code TEXT, name TEXT, order_num INTEGER, std_version TEXT, status TEXT, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_repair_strengthening_structure"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_repair_strengthening_structure (id INTEGER PRIMARY KEY, code TEXT, name TEXT, order_num INTEGER, std_version TEXT, status TEXT, del_flag TEXT, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_md_disease_type"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_md_disease_type (id INTEGER PRIMARY KEY, material_durability_id INTEGER, disease_type_id INTEGER, create_time TEXT)");
            if (set.contains("bi_rss_disease_type"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_rss_disease_type (id INTEGER PRIMARY KEY, repair_strengthening_structure_id INTEGER, disease_type_id INTEGER, create_time TEXT)");
            if (set.contains("bi_span_element_part"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_span_element_part (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, element_id INTEGER, span_id INTEGER, part_id INTEGER, element_uuid TEXT, span_uuid TEXT, part_uuid TEXT, is_shared INTEGER DEFAULT 0, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_property"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_property (id INTEGER PRIMARY KEY, name TEXT, value TEXT, parent_id INTEGER, ancestors TEXT, order_num INTEGER, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");

            // 5230 人工判定三表（任务级业务数据，随用户包下发；主键 offline_uuid 供 App 离线 upsert）
            if (set.contains("bi_assess_manual_input"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_assess_manual_input (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, element_id INTEGER, element_uuid TEXT, eddi INTEGER, esdi_override INTEGER, efi INTEGER, eai INTEGER, safety_affected INTEGER, evidence TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_assess_absent_mark"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_assess_absent_mark (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, unit_id INTEGER, unit_uuid TEXT, span_id INTEGER, span_uuid TEXT, part_key TEXT, layer_key TEXT, evidence TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
            if (set.contains("bi_assess_single_control_mark"))
                s.execute(
                        "CREATE TABLE IF NOT EXISTS bi_assess_single_control_mark (offline_uuid TEXT PRIMARY KEY, server_id INTEGER, task_id INTEGER, indicator_no INTEGER, hit INTEGER, span_id INTEGER, span_uuid TEXT, element_id INTEGER, element_uuid TEXT, evidence TEXT, is_offline_data INTEGER DEFAULT 0, offline_deleted INTEGER DEFAULT 0, create_by TEXT, create_time TEXT, update_by TEXT, update_time TEXT, remark TEXT)");
        }
    }

    private void insertProjects(Connection conn, List<Project> projects) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_project (id, name, year, status, code, start_date, end_date, std_version) VALUES (?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Project p : projects) {
                ps.setLong(1, p.getId());
                ps.setString(2, p.getName());
                setIntOrNull(ps, 3, p.getYear());
                ps.setString(4, p.getStatus());
                ps.setString(5, p.getCode());
                ps.setString(6, dateToStr(p.getStartDate()));
                ps.setString(7, dateToStr(p.getEndDate()));
                ps.setString(8, p.getStdVersion());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertTasks(Connection conn, List<Task> tasks) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_task (id, building_id, project_id, status, evaluation_result, type, std_version, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Task t : tasks) {
                ps.setLong(1, t.getId());
                setLongOrNull(ps, 2, t.getBuildingId());
                setLongOrNull(ps, 3, t.getProjectId());
                ps.setString(4, t.getStatus());
                setIntOrNull(ps, 5, t.getEvaluationResult());
                setIntOrNull(ps, 6, t.getType());
                ps.setString(7, t.getStdVersion());
                ps.setString(8, t.getCreateBy());
                ps.setString(9, dateToStr(t.getCreateTime()));
                ps.setString(10, t.getUpdateBy());
                ps.setString(11, dateToStr(t.getUpdateTime()));
                ps.setString(12, t.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertBuildings(Connection conn, List<Building> buildings) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_building (id, name, is_leaf, status, del_flag, longitude, latitude, altitude, address, area, line, admin_dept, weight, video_feed, root_object_id, new_root_object_id, root_property_id, remark, create_by, create_time, update_by, update_time, offline_uuid, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Building b : buildings) {
                ps.setLong(1, b.getId());
                ps.setString(2, b.getName());
                ps.setString(3, b.getIsLeaf());
                ps.setString(4, b.getStatus());
                ps.setString(5, b.getDelFlag());
                setDecimalOrNull(ps, 6, b.getLongitude());
                setDecimalOrNull(ps, 7, b.getLatitude());
                setDecimalOrNull(ps, 8, b.getAltitude());
                ps.setString(9, b.getAddress());
                ps.setString(10, b.getArea());
                ps.setString(11, b.getLine());
                ps.setString(12, b.getAdminDept());
                setDecimalOrNull(ps, 13, b.getWeight());
                ps.setString(14, b.getVideoFeed());
                setLongOrNull(ps, 15, b.getRootObjectId());
                setLongOrNull(ps, 16, b.getNewRootObjectId());
                setLongOrNull(ps, 17, b.getRootPropertyId());
                ps.setString(18, b.getRemark());
                ps.setString(19, b.getCreateBy());
                ps.setString(20, dateToStr(b.getCreateTime()));
                ps.setString(21, b.getUpdateBy());
                ps.setString(22, dateToStr(b.getUpdateTime()));
                ps.setString(23, b.getOfflineUuid());
                ps.setInt(24, 0); // 默认未被删除
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertBiObjects(Connection conn, List<BiObject> objects) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_object (server_id, parent_id, name, ancestors, status, del_flag, longitude, latitude, altitude, position, area, admin_dept, weight, standard_weight, video_feed, props, template_object_id, create_by, create_time, update_by, update_time, remark, offline_uuid, parent_uuid, is_offline_data, node_type, bridge_type, gamma, omega, props_json, span_no, is_main_component, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (BiObject o : objects) {
                ps.setLong(1, o.getId());
                setLongOrNull(ps, 2, o.getParentId());
                ps.setString(3, o.getName());
                ps.setString(4, o.getAncestors());
                ps.setString(5, o.getStatus());
                ps.setString(6, o.getDelFlag());
                setDecimalOrNull(ps, 7, o.getLongitude());
                setDecimalOrNull(ps, 8, o.getLatitude());
                setDecimalOrNull(ps, 9, o.getAltitude());
                ps.setString(10, o.getPosition());
                ps.setString(11, o.getArea());
                ps.setString(12, o.getAdminDept());
                setDecimalOrNull(ps, 13, o.getWeight());
                setDecimalOrNull(ps, 14, o.getStandardWeight());
                ps.setString(15, o.getVideoFeed());
                ps.setString(16, o.getProps());
                setLongOrNull(ps, 17, o.getTemplateObjectId());
                ps.setString(18, o.getCreateBy());
                ps.setString(19, dateToStr(o.getCreateTime()));
                ps.setString(20, o.getUpdateBy());
                ps.setString(21, dateToStr(o.getUpdateTime()));
                ps.setString(22, o.getRemark());
                ps.setString(23, offlineUuidOrNew(o.getOfflineUuid()));
                ps.setString(24, o.getParentUuid());
                ps.setInt(25, 0); 
                ps.setString(26, o.getNodeType());
                ps.setString(27, o.getBridgeType());
                setDecimalOrNull(ps, 28, o.getGamma());
                setIntOrNull(ps, 29, o.getOmega());
                ps.setString(30, o.getPropsJson());
                setIntOrNull(ps, 31, o.getSpanNo());
                setIntOrNull(ps, 32, o.getIsMainComponent());
                ps.setInt(33, 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertSpanElementParts(Connection conn, List<SpanElementPart> rels) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_span_element_part (server_id, element_id, span_id, part_id, element_uuid, span_uuid, part_uuid, is_shared, offline_uuid, is_offline_data, offline_deleted, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (SpanElementPart r : rels) {
                ps.setLong(1, r.getId());
                setLongOrNull(ps, 2, r.getElementId());
                setLongOrNull(ps, 3, r.getSpanId());
                setLongOrNull(ps, 4, r.getPartId());
                ps.setString(5, r.getElementUuid());
                ps.setString(6, r.getSpanUuid());
                ps.setString(7, r.getPartUuid());
                setIntOrNull(ps, 8, r.getIsShared());
                ps.setString(9, offlineUuidOrNew(r.getOfflineUuid()));
                ps.setInt(10, 0);
                ps.setInt(11, 0);
                ps.setString(12, r.getCreateBy());
                ps.setString(13, dateToStr(r.getCreateTime()));
                ps.setString(14, r.getUpdateBy());
                ps.setString(15, dateToStr(r.getUpdateTime()));
                ps.setString(16, r.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertAssessManualInputs(Connection conn, List<AssessManualInput> rows) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_assess_manual_input (offline_uuid, server_id, task_id, element_id, element_uuid, eddi, esdi_override, efi, eai, safety_affected, evidence, is_offline_data, offline_deleted, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssessManualInput r : rows) {
                ps.setString(1, offlineUuidOrNew(r.getOfflineUuid()));
                ps.setLong(2, r.getId());
                setLongOrNull(ps, 3, r.getTaskId());
                setLongOrNull(ps, 4, r.getElementId());
                ps.setString(5, r.getElementUuid());
                setIntOrNull(ps, 6, r.getEddi());
                setIntOrNull(ps, 7, r.getEsdiOverride());
                setIntOrNull(ps, 8, r.getEfi());
                setIntOrNull(ps, 9, r.getEai());
                setIntOrNull(ps, 10, r.getSafetyAffected());
                ps.setString(11, r.getEvidence());
                ps.setInt(12, 0);
                ps.setInt(13, 0);
                ps.setString(14, r.getCreateBy());
                ps.setString(15, dateToStr(r.getCreateTime()));
                ps.setString(16, r.getUpdateBy());
                ps.setString(17, dateToStr(r.getUpdateTime()));
                ps.setString(18, r.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertAssessAbsentMarks(Connection conn, List<AssessAbsentMark> rows) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_assess_absent_mark (offline_uuid, server_id, task_id, unit_id, unit_uuid, span_id, span_uuid, part_key, layer_key, evidence, is_offline_data, offline_deleted, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssessAbsentMark r : rows) {
                ps.setString(1, offlineUuidOrNew(r.getOfflineUuid()));
                ps.setLong(2, r.getId());
                setLongOrNull(ps, 3, r.getTaskId());
                setLongOrNull(ps, 4, r.getUnitId());
                ps.setString(5, r.getUnitUuid());
                setLongOrNull(ps, 6, r.getSpanId());
                ps.setString(7, r.getSpanUuid());
                ps.setString(8, r.getPartKey());
                ps.setString(9, r.getLayerKey());
                ps.setString(10, r.getEvidence());
                ps.setInt(11, 0);
                ps.setInt(12, 0);
                ps.setString(13, r.getCreateBy());
                ps.setString(14, dateToStr(r.getCreateTime()));
                ps.setString(15, r.getUpdateBy());
                ps.setString(16, dateToStr(r.getUpdateTime()));
                ps.setString(17, r.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertAssessSingleControlMarks(Connection conn, List<AssessSingleControlMark> rows) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_assess_single_control_mark (offline_uuid, server_id, task_id, indicator_no, hit, span_id, span_uuid, element_id, element_uuid, evidence, is_offline_data, offline_deleted, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssessSingleControlMark r : rows) {
                ps.setString(1, offlineUuidOrNew(r.getOfflineUuid()));
                ps.setLong(2, r.getId());
                setLongOrNull(ps, 3, r.getTaskId());
                setIntOrNull(ps, 4, r.getIndicatorNo());
                setIntOrNull(ps, 5, r.getHit());
                setLongOrNull(ps, 6, r.getSpanId());
                ps.setString(7, r.getSpanUuid());
                setLongOrNull(ps, 8, r.getElementId());
                ps.setString(9, r.getElementUuid());
                ps.setString(10, r.getEvidence());
                ps.setInt(11, 0);
                ps.setInt(12, 0);
                ps.setString(13, r.getCreateBy());
                ps.setString(14, dateToStr(r.getCreateTime()));
                ps.setString(15, r.getUpdateBy());
                ps.setString(16, dateToStr(r.getUpdateTime()));
                ps.setString(17, r.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertElements(Connection conn, List<Element> elements) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_element (server_id, bi_object_id, material_durability_id, name, code, status, del_flag, create_by, create_time, update_by, update_time, remark, offline_uuid, object_uuid, is_offline_data, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Element c : elements) {
                ps.setLong(1, c.getId());
                setLongOrNull(ps, 2, c.getBiObjectId());
                setLongOrNull(ps, 3, c.getMaterialDurabilityId());
                ps.setString(4, c.getName());
                ps.setString(5, c.getCode());
                ps.setString(6, c.getStatus());
                ps.setString(7, c.getDelFlag());
                ps.setString(8, c.getCreateBy());
                ps.setString(9, dateToStr(c.getCreateTime()));
                ps.setString(10, c.getUpdateBy());
                ps.setString(11, dateToStr(c.getUpdateTime()));
                ps.setString(12, c.getRemark());
                ps.setString(13, offlineUuidOrNew(c.getOfflineUuid()));
                ps.setString(14, c.getObjectUuid());
                ps.setInt(15, 0); // 云端下发的数据，状态标记为已完成同步 (0)
                ps.setInt(16, 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertDiseases(Connection conn, List<Disease> diseases) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_disease (server_id, position, position_number, type, disease_type_id, description, level, quantity, units, nature, participate_assess, deduct_points, img_no_exp, project_id, bi_object_id, bi_object_name, building_id, component_id, commit_type, local_id, remark, cause, repair_recommendation, crack_type, development_trend, detection_method, attachment_count, create_by, create_time, update_by, update_time, task_id, offline_uuid, building_uuid, object_uuid, element_uuid, leaf_object_id, is_offline_data, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Disease d : diseases) {
                ps.setLong(1, d.getId());
                ps.setString(2, d.getPosition());
                ps.setString(3, d.getPositionNumber() == null ? null : String.valueOf(d.getPositionNumber()));
                ps.setString(4, d.getType());
                setLongOrNull(ps, 5, d.getDiseaseTypeId());
                ps.setString(6, d.getDescription());
                ps.setString(7, String.valueOf(d.getLevel()));
                ps.setString(8, String.valueOf(d.getQuantity()));
                ps.setString(9, d.getUnits());
                ps.setString(10, d.getNature());
                ps.setString(11, d.getParticipateAssess());
                setIntOrNull(ps, 12, d.getDeductPoints());
                ps.setString(13, d.getImgNoExp());
                setLongOrNull(ps, 14, d.getProjectId());
                setLongOrNull(ps, 15, d.getBiObjectId());
                ps.setString(16, d.getBiObjectName());
                setLongOrNull(ps, 17, d.getBuildingId());
                setLongOrNull(ps, 18, d.getComponentId());
                ps.setString(19, d.getCommitType() == null ? null : String.valueOf(d.getCommitType()));
                ps.setString(20, d.getLocalId() == null ? null : String.valueOf(d.getLocalId()));
                ps.setString(21, d.getRemark());
                ps.setString(22, d.getCause());
                ps.setString(23, d.getRepairRecommendation());
                ps.setString(24, d.getCrackType());
                ps.setString(25, d.getDevelopmentTrend());
                ps.setString(26, d.getDetectionMethod());
                setIntOrNull(ps, 27, d.getAttachmentCount());
                ps.setString(28, d.getCreateBy());
                ps.setString(29, dateToStr(d.getCreateTime()));
                ps.setString(30, d.getUpdateBy());
                ps.setString(31, dateToStr(d.getUpdateTime()));
                setLongOrNull(ps, 32, d.getTaskId());
                ps.setString(33, offlineUuidOrNew(d.getOfflineUuid()));
                ps.setString(34, d.getBuildingUuid());
                ps.setString(35, d.getObjectUuid());
                ps.setString(36, d.getElementUuid());
                setLongOrNull(ps, 37, d.getLeafObjectId());
                ps.setInt(38, 0); // 云端下发的数据，状态标记为已完成同步 (0)
                ps.setInt(39, 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertDiseaseDetails(Connection conn, List<DiseaseDetail> details) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_disease_detail (server_id, disease_id, reference1_location, reference1_location_start, reference1_location_end, reference2_location, reference2_location_start, reference2_location_end, length1, length2, length3, width, height_depth, crack_width, area_length, area_width, area_identifier, deformation, angle, numerator_ratio, denominator_ratio, length_range_start, length_range_end, width_range_start, width_range_end, height_depth_range_start, height_depth_range_end, crack_width_range_start, crack_width_range_end, area_range_start, area_range_end, deformation_range_start, deformation_range_end, angle_range_start, angle_range_end, other, offline_uuid, disease_uuid, is_offline_data, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (DiseaseDetail dd : details) {
                ps.setLong(1, dd.getId());
                setLongOrNull(ps, 2, dd.getDiseaseId());
                ps.setString(3, dd.getReference1Location());
                setDecimalOrNull(ps, 4, dd.getReference1LocationStart());
                setDecimalOrNull(ps, 5, dd.getReference1LocationEnd());
                ps.setString(6, dd.getReference2Location());
                setDecimalOrNull(ps, 7, dd.getReference2LocationStart());
                setDecimalOrNull(ps, 8, dd.getReference2LocationEnd());
                setDecimalOrNull(ps, 9, dd.getLength1());
                setDecimalOrNull(ps, 10, dd.getLength2());
                setDecimalOrNull(ps, 11, dd.getLength3());
                setDecimalOrNull(ps, 12, dd.getWidth());
                setDecimalOrNull(ps, 13, dd.getHeightDepth());
                setDecimalOrNull(ps, 14, dd.getCrackWidth());
                setDecimalOrNull(ps, 15, dd.getAreaLength());
                setDecimalOrNull(ps, 16, dd.getAreaWidth());
                setIntOrNull(ps, 17, dd.getAreaIdentifier());
                setDecimalOrNull(ps, 18, dd.getDeformation());
                setIntOrNull(ps, 19, dd.getAngle());
                setIntOrNull(ps, 20, dd.getNumeratorRatio());
                setIntOrNull(ps, 21, dd.getDenominatorRatio());
                setDecimalOrNull(ps, 22, dd.getLengthRangeStart());
                setDecimalOrNull(ps, 23, dd.getLengthRangeEnd());
                setDecimalOrNull(ps, 24, dd.getWidthRangeStart());
                setDecimalOrNull(ps, 25, dd.getWidthRangeEnd());
                setDecimalOrNull(ps, 26, dd.getHeightDepthRangeStart());
                setDecimalOrNull(ps, 27, dd.getHeightDepthRangeEnd());
                setDecimalOrNull(ps, 28, dd.getCrackWidthRangeStart());
                setDecimalOrNull(ps, 29, dd.getCrackWidthRangeEnd());
                setDecimalOrNull(ps, 30, dd.getAreaRangeStart());
                setDecimalOrNull(ps, 31, dd.getAreaRangeEnd());
                setDecimalOrNull(ps, 32, dd.getDeformationRangeStart());
                setDecimalOrNull(ps, 33, dd.getDeformationRangeEnd());
                setDecimalOrNull(ps, 34, dd.getAngleRangeStart());
                setDecimalOrNull(ps, 35, dd.getAngleRangeEnd());
                ps.setString(36, dd.getOther());
                ps.setString(37, offlineUuidOrNew(dd.getOfflineUuid()));
                ps.setString(38, dd.getDiseaseUuid());
                ps.setInt(39, 0); // 已同步标志
                ps.setInt(40, 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertAttachments(Connection conn, List<Attachment> attachments) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_attachment (server_id, name, subject_id, type, minio_id, thumb_minio_id, offline_uuid, offline_subject_uuid, is_offline_data, offline_deleted) VALUES (?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Attachment a : attachments) {
                ps.setLong(1, a.getId());
                ps.setString(2, a.getName());
                setLongOrNull(ps, 3, a.getSubjectId());
                setIntOrNull(ps, 4, a.getType());
                setLongOrNull(ps, 5, a.getMinioId());
                setLongOrNull(ps, 6, a.getThumbMinioId());
                ps.setString(7, offlineUuidOrNew(a.getOfflineUuid()));
                ps.setString(8, a.getOfflineSubjectUuid());
                ps.setInt(9, 0); // 已同步标志
                ps.setInt(10, 0);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertFileMaps(Connection conn, List<FileMap> fileMaps) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_file_map (id, old_name, new_name, create_time, update_time, create_by, file_type) VALUES (?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (FileMap f : fileMaps) {
                ps.setInt(1, f.getId());
                ps.setString(2, f.getOldName());
                ps.setString(3, f.getNewName());
                ps.setString(4, dateToStr(f.getCreateTime()));
                ps.setString(5, dateToStr(f.getUpdateTime()));
                ps.setString(6, f.getCreateBy());
                ps.setString(7, f.getFileType());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertProperties(Connection conn, List<Property> properties) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_property (id, name, value, parent_id, ancestors, order_num, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Property p : properties) {
                ps.setLong(1, p.getId());
                ps.setString(2, p.getName());
                ps.setString(3, p.getValue());
                setLongOrNull(ps, 4, p.getParentId());
                ps.setString(5, p.getAncestors());
                setIntOrNull(ps, 6, p.getOrderNum());
                ps.setString(7, p.getCreateBy());
                ps.setString(8, dateToStr(p.getCreateTime()));
                ps.setString(9, p.getUpdateBy());
                ps.setString(10, dateToStr(p.getUpdateTime()));
                ps.setString(11, p.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertTemplateObjects(Connection conn, List<BiTemplateObject> objects) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_template_object (id, parent_id, name, ancestors, status, del_flag, weight, props, order_num, gamma, omega, category_i, std_version, node_code, node_type, is_main_component, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (BiTemplateObject o : objects) {
                ps.setLong(1, o.getId());
                setLongOrNull(ps, 2, o.getParentId());
                ps.setString(3, o.getName());
                ps.setString(4, o.getAncestors());
                ps.setString(5, o.getStatus());
                ps.setString(6, o.getDelFlag());
                setDecimalOrNull(ps, 7, o.getWeight());
                ps.setString(8, o.getProps());
                setIntOrNull(ps, 9, o.getOrderNum());
                setDecimalOrNull(ps, 10, o.getGamma());
                setIntOrNull(ps, 11, o.getOmega());
                ps.setString(12, o.getCategoryI());
                ps.setString(13, o.getStdVersion());
                ps.setString(14, o.getNodeCode());
                ps.setString(15, o.getNodeType());
                setIntOrNull(ps, 16, o.getIsMainComponent());
                ps.setString(17, o.getCreateBy());
                ps.setString(18, dateToStr(o.getCreateTime()));
                ps.setString(19, tToUpdateBy(o));
                ps.setString(20, dateToStr(o.getUpdateTime()));
                ps.setString(21, o.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertTemplateObjectLeafObjects(Connection conn, List<TemplateObjectLeafObject> rows) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_template_object_leaf_object (id, template_object_id, leaf_object_id, create_time) VALUES (?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (TemplateObjectLeafObject r : rows) {
                ps.setLong(1, r.getId());
                setLongOrNull(ps, 2, r.getTemplateObjectId());
                setLongOrNull(ps, 3, r.getLeafObjectId());
                ps.setString(4, dateToStr(r.getCreateTime()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertLeafObjects(Connection conn, List<LeafObject> leafObjects) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_leaf_object (id, code, name, structure_layer, order_num, std_version, status, del_flag, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (LeafObject o : leafObjects) {
                ps.setLong(1, o.getId());
                ps.setString(2, o.getCode());
                ps.setString(3, o.getName());
                ps.setString(4, o.getStructureLayer());
                setIntOrNull(ps, 5, o.getOrderNum());
                ps.setString(6, o.getStdVersion());
                ps.setString(7, o.getStatus());
                ps.setString(8, o.getDelFlag());
                ps.setString(9, o.getCreateBy());
                ps.setString(10, dateToStr(o.getCreateTime()));
                ps.setString(11, o.getUpdateBy());
                ps.setString(12, dateToStr(o.getUpdateTime()));
                ps.setString(13, o.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertLoDiseaseTypes(Connection conn, List<LoDiseaseType> rels) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_lo_disease_type (id, leaf_object_id, disease_type_id, create_time) VALUES (?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (LoDiseaseType r : rels) {
                ps.setLong(1, r.getId());
                setLongOrNull(ps, 2, r.getLeafObjectId());
                setLongOrNull(ps, 3, r.getDiseaseTypeId());
                ps.setString(4, dateToStr(r.getCreateTime()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertLoDiseasePositions(Connection conn, List<LoDiseasePosition> positions) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_lo_disease_position (id, leaf_object_id, position, ref1, ref2, create_time) VALUES (?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (LoDiseasePosition p : positions) {
                ps.setLong(1, p.getId());
                setLongOrNull(ps, 2, p.getLeafObjectId());
                ps.setString(3, p.getPosition());
                ps.setString(4, p.getRef1());
                ps.setString(5, p.getRef2());
                ps.setString(6, dateToStr(p.getCreateTime()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertMaterialDurabilities(Connection conn, List<MaterialDurability> materials) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_material_durability (id, code, name, order_num, std_version, status, del_flag, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MaterialDurability m : materials) {
                ps.setLong(1, m.getId());
                ps.setString(2, m.getCode());
                ps.setString(3, m.getName());
                setIntOrNull(ps, 4, m.getOrderNum());
                ps.setString(5, m.getStdVersion());
                ps.setString(6, m.getStatus());
                ps.setString(7, m.getDelFlag());
                ps.setString(8, m.getCreateBy());
                ps.setString(9, dateToStr(m.getCreateTime()));
                ps.setString(10, m.getUpdateBy());
                ps.setString(11, dateToStr(m.getUpdateTime()));
                ps.setString(12, m.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertRepairStrengtheningStructures(Connection conn, List<RepairStrengtheningStructure> structures)
            throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_repair_strengthening_structure (id, code, name, order_num, std_version, status, del_flag, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (RepairStrengtheningStructure s : structures) {
                ps.setLong(1, s.getId());
                ps.setString(2, s.getCode());
                ps.setString(3, s.getName());
                setIntOrNull(ps, 4, s.getOrderNum());
                ps.setString(5, s.getStdVersion());
                ps.setString(6, s.getStatus());
                ps.setString(7, s.getDelFlag());
                ps.setString(8, s.getCreateBy());
                ps.setString(9, dateToStr(s.getCreateTime()));
                ps.setString(10, s.getUpdateBy());
                ps.setString(11, dateToStr(s.getUpdateTime()));
                ps.setString(12, s.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertMdDiseaseTypes(Connection conn, List<MdDiseaseType> rels) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_md_disease_type (id, material_durability_id, disease_type_id, create_time) VALUES (?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MdDiseaseType r : rels) {
                ps.setLong(1, r.getId());
                setLongOrNull(ps, 2, r.getMaterialDurabilityId());
                setLongOrNull(ps, 3, r.getDiseaseTypeId());
                ps.setString(4, dateToStr(r.getCreateTime()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertRssDiseaseTypes(Connection conn, List<RssDiseaseType> rels) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_rss_disease_type (id, repair_strengthening_structure_id, disease_type_id, create_time) VALUES (?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (RssDiseaseType r : rels) {
                ps.setLong(1, r.getId());
                setLongOrNull(ps, 2, r.getRepairStrengtheningStructureId());
                setLongOrNull(ps, 3, r.getDiseaseTypeId());
                ps.setString(4, dateToStr(r.getCreateTime()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertDiseaseTypes(Connection conn, List<DiseaseType> types) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_disease_type (id, code, name, max_scale, min_scale, status, threshold, group_name, std_version, scale_type, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (DiseaseType t : types) {
                ps.setLong(1, t.getId());
                ps.setString(2, t.getCode());
                ps.setString(3, t.getName());
                setIntOrNull(ps, 4, t.getMaxScale());
                setIntOrNull(ps, 5, t.getMinScale());
                ps.setString(6, t.getStatus());
                setIntOrNull(ps, 7, t.getThreshold());
                ps.setString(8, t.getGroupName());
                ps.setString(9, t.getStdVersion());
                ps.setString(10, t.getScaleType());
                ps.setString(11, t.getCreateBy());
                ps.setString(12, dateToStr(t.getCreateTime()));
                ps.setString(13, t.getUpdateBy());
                ps.setString(14, dateToStr(t.getUpdateTime()));
                ps.setString(15, t.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void insertDiseaseScales(Connection conn, List<DiseaseScale> scales) throws SQLException {
        String sql = "INSERT OR REPLACE INTO bi_disease_scale (id, type_code, scale, qualitative_description, quantitative_description, status, std_version, metric_key, value_lower, value_upper, unit, create_by, create_time, update_by, update_time, remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (DiseaseScale s : scales) {
                ps.setLong(1, s.getId());
                ps.setString(2, s.getTypeCode());
                setIntOrNull(ps, 3, s.getScale());
                ps.setString(4, s.getQualitativeDescription());
                ps.setString(5, s.getQuantitativeDescription());
                ps.setString(6, s.getStatus());
                ps.setString(7, s.getStdVersion());
                ps.setString(8, s.getMetricKey());
                setDecimalOrNull(ps, 9, s.getValueLower());
                setDecimalOrNull(ps, 10, s.getValueUpper());
                ps.setString(11, s.getUnit());
                ps.setString(12, s.getCreateBy());
                ps.setString(13, dateToStr(s.getCreateTime()));
                ps.setString(14, s.getUpdateBy());
                ps.setString(15, dateToStr(s.getUpdateTime()));
                ps.setString(16, s.getRemark());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private String tToUpdateBy(BiTemplateObject o) {
        try {
            return o.getUpdateBy();
        } catch (Error | Exception e) {
            return null;
        }
    }

    private void setLongOrNull(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value != null)
            ps.setLong(index, value);
        else
            ps.setNull(index, Types.INTEGER);
    }

    private void setIntOrNull(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value != null)
            ps.setInt(index, value);
        else
            ps.setNull(index, Types.INTEGER);
    }

    private void setDecimalOrNull(PreparedStatement ps, int index, BigDecimal value) throws SQLException {
        if (value != null)
            ps.setDouble(index, value.doubleValue());
        else
            ps.setNull(index, Types.REAL);
    }

    /**
     * offline_uuid 主键兜底：云端存量数据可能尚未回填 offline_uuid（P2 才回填），
     * 为 null 时自动生成一个 UUID，保证 SQLite 主键非空唯一，避免下发失败或数据覆盖。
     */
    private String offlineUuidOrNew(String offlineUuid) {
        return (offlineUuid == null || offlineUuid.trim().isEmpty())
                ? UUID.randomUUID().toString().replace("-", "")
                : offlineUuid;
    }

    private String dateToStr(Date date) {
        if (date == null)
            return null;
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(date);
    }
}
