package edu.whut.cs.bi.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.RuoYiApplication;
import edu.whut.cs.bi.api.service.OssV2AttachmentService;
import edu.whut.cs.bi.biz.domain.AssessAbsentMark;
import edu.whut.cs.bi.biz.domain.AssessManualInput;
import edu.whut.cs.bi.biz.domain.Attachment;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Disease;
import edu.whut.cs.bi.biz.domain.DiseaseDetail;
import edu.whut.cs.bi.biz.domain.DiseaseType;
import edu.whut.cs.bi.biz.domain.Element;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.domain.SpanElementPart;
import edu.whut.cs.bi.biz.domain.Task;
import edu.whut.cs.bi.biz.domain.vo.SqliteVo;
import edu.whut.cs.bi.biz.mapper.AssessAbsentMarkMapper;import edu.whut.cs.bi.biz.mapper.AssessManualInputMapper;
import edu.whut.cs.bi.biz.mapper.AttachmentMapper;
import edu.whut.cs.bi.biz.mapper.BiObjectMapper;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseDetailMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseTypeMapper;
import edu.whut.cs.bi.biz.mapper.ElementMapper;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.mapper.SpanElementPartMapper;
import edu.whut.cs.bi.biz.mapper.TaskMapper;
import edu.whut.cs.bi.biz.service.IFileMapService;
import edu.whut.cs.bi.biz.service.impl.SqliteService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * App 现场离线作业全链路 E2E（JTG/T 5230—2026）：
 * <ol>
 *   <li>云端先行（等价 Web 端建桥与任务下发，发生在下载离线包之前）：ROOT 根节点 +
 *       2 个评定单元(B01)、挂接新树根的桥梁、5230 评定任务、EDI 病害类型全部在云端建好；</li>
 *   <li>模拟 App 已下载的 user.db：bi_building / bi_task / ROOT+UNIT 的 bi_object
 *       均为服务端下发行（带 server_id、is_offline_data=0），现场不新增桥梁、不改 bi_building；</li>
 *   <li>现场离线作业只增补结构节点：在下发的 UNIT 下新增 2 个 SPAN（每单元，单元1第1跨
 *       再挂上部结构 LAYER 与板 PART；其余三跨为空跨），乱序写入本地 SQLite；</li>
 *   <li>第一批 sync/upload（JWT + MockMvc，走真实控制器/十二段管线，buildings 为空数组）；
 *       现场新增节点的父链指向云端既存 UNIT，由管线 UUID 反查云端回查兜底落库；</li>
 *   <li>App 在构件页继续录入：element + 锚定 + 病害(EDI 标度2) + 缺损详情，
 *       拍照走 OSS 直传唯一通道（presign → 真实 PUT 阿里云 → confirm 登记 oss:// 记录，
 *       服务端不再生成缩略图）后回填附件元数据，
 *       并录入人工判定（EFI=1）与应设未设标记（幻影支座，作用于单元1第1跨）；</li>
 *   <li>第二批 sync/upload，断言构件/锚定/病害/详情/照片({@code oss://} 路由)/人工判定落库。</li>
 * </ol>
 *
 * <p>注：5230 评定计算引擎与四张结果表已从当前分支清理，本测试不再触发 calculate。</p>
 *
 * @Tag("E2E") 手工执行，需 docker MySQL 3307(bi_test，含第八·十/十一/十二部分 DDL)
 * + znjc_test_1/123456 账号 + 真实阿里云 OSS 公共读桶（注入 OSS_ACCESS_KEY_ID /
 * OSS_ACCESS_KEY_SECRET / OSS_V2_ATTACHMENT_BUCKET，缺失任一项时本用例整体跳过，不假绿）。
 * @Transactional 回滚 MySQL，OSS 照片对象真实保留（与既有附件 E2E 一致）。
 */
@SpringBootTest(classes = RuoYiApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "minio.url=http://localhost:9000",
        "minio.endpoint=http://localhost:9000",
        "spring.datasource.druid.web-stat-filter.enabled=false",
        "spring.datasource.druid.webStatFilter.enabled=false",
        "spring.datasource.druid.stat-view-servlet.enabled=false",
        "spring.datasource.druid.statViewServlet.enabled=false"
})
@Tag("E2E")
@Transactional
public class AppOfflineWorkflowE2ETest {

    /** OSS 直传是唯一在役附件通道：把部署环境变量桥接为 Spring 属性，密钥不进仓库。 */
    @DynamicPropertySource
    static void ossProperties(DynamicPropertyRegistry registry) {
        registry.add("oss.v2-attachment.enabled", () -> "true");
        registry.add("oss.v2-attachment.access-key-id", () -> env("OSS_ACCESS_KEY_ID"));
        registry.add("oss.v2-attachment.access-key-secret", () -> env("OSS_ACCESS_KEY_SECRET"));
        registry.add("oss.v2-attachment.bucket-name", () -> env("OSS_V2_ATTACHMENT_BUCKET"));
        // 本机/CI 跑测试须走公网 endpoint；同地域 ECS 内可设 OSS_V2_USE_INTERNAL=true
        registry.add("oss.v2-attachment.use-internal-endpoint", () -> envOrDefault("OSS_V2_USE_INTERNAL", "false"));
        registry.add("spring.quartz.auto-startup", () -> "false");
    }

    private static String env(String key) {
        String v = System.getenv(key);
        return v == null ? "" : v;
    }

    private static String envOrDefault(String key, String fallback) {
        String v = env(key);
        return v.isEmpty() ? fallback : v;
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;

    /** Spy：generateUserSqliteSync 打桩（离线包重打非本测试关注点），其余（含建表 DDL）走真实方法。 */
    @SpyBean
    private SqliteService sqliteService;

    @Autowired
    private BuildingMapper buildingMapper;
    @Autowired
    private BiObjectMapper biObjectMapper;
    @Autowired
    private TaskMapper taskMapper;
    @Autowired
    private DiseaseTypeMapper diseaseTypeMapper;
    @Autowired
    private ElementMapper elementMapper;
    @Autowired
    private SpanElementPartMapper spanElementPartMapper;
    @Autowired
    private DiseaseMapper diseaseMapper;
    @Autowired
    private DiseaseDetailMapper diseaseDetailMapper;
    @Autowired
    private AttachmentMapper attachmentMapper;
    @Autowired
    private FileMapMapper fileMapMapper;
    @Autowired
    private AssessManualInputMapper manualInputMapper;
    @Autowired
    private AssessAbsentMarkMapper absentMarkMapper;
    @Autowired
    private IFileMapService fileMapService;

    private Path appDb;

    @BeforeEach
    void stubSqliteRegen() throws Exception {
        SqliteVo vo = new SqliteVo();
        vo.setUrl("http://localhost/mock-app-offline-user.db");
        vo.setTimestamp(new Date());
        vo.setSize("1MB");
        doReturn(vo).when(sqliteService).generateUserSqliteSync(anyLong());

        appDb = Files.createTempFile("app-offline-", ".db");
        try (Connection conn = open(appDb)) {
            // 直接复用生产 DDL（14 张用户包表），保证测试库结构与 App 端 user.db 一致
            ReflectionTestUtils.invokeMethod(sqliteService, "createAllTables", conn);
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        Files.deleteIfExists(appDb);
    }

    @Test
    @DisplayName("E2E-APP-001: 离线包已有ROOT/UNIT，现场增补Span/Part→构件页录入→OSS直传拍照→两批同步→人工判定落库")
    void testFieldAddSpansParts_captureDisease_sync_thenBackendAssessment() throws Exception {
        String p = "app001-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        String bUuid = p + "building";
        String rootUuid = p + "root";
        String u1 = p + "unit1";
        String u2 = p + "unit2";
        String u1s1 = p + "u1span1";
        String u1s2 = p + "u1span2";
        String u2s1 = p + "u2span1";
        String u2s2 = p + "u2span2";
        String layerUuid = p + "layer";
        String slabUuid = p + "slab";

        // ---------- 阶段0：云端先行（等价 Web 建桥+任务下发，发生在离线包下载之前） ----------
        BiObject rootNode = new BiObject();
        rootNode.setName("全桥根节点");
        rootNode.setParentId(0L);
        rootNode.setNodeType("ROOT");
        rootNode.setOfflineUuid(rootUuid);
        rootNode.setStatus("0");
        biObjectMapper.insertBiObject(rootNode);

        BiObject u1Node = newBiUnit(u1, rootNode.getId(), "评定单元一");
        BiObject u2Node = newBiUnit(u2, rootNode.getId(), "评定单元二");

        Building building = new Building();
        building.setName("App现场检查桥");
        building.setIsLeaf("1");
        building.setOfflineUuid(bUuid);
        building.setRootObjectId(rootNode.getId());
        building.setNewRootObjectId(rootNode.getId()); // 新树根在云端建桥时已挂好
        buildingMapper.insertBuilding(building);

        DiseaseType ediType = new DiseaseType();
        ediType.setCode("APPE2E-EDI-" + p);
        ediType.setName("App全链路结构性缺损");
        ediType.setMaxScale(3);
        ediType.setStdVersion("5230-2026");
        ediType.setScaleType("EDI");
        diseaseTypeMapper.insertDiseaseType(ediType);

        Task task = new Task();
        task.setBuildingId(building.getId());
        task.setStdVersion("5230-2026");
        taskMapper.insertTask(task);
        Long taskId = task.getId();

        // ---------- 阶段1：模拟 App 已下载的 user.db（服务端下发行：带 server_id、is_offline_data=0） ----------
        try (Connection c = open(appDb)) {
            insert(c, "bi_building", mapOf(
                    "id", building.getId(), "offline_uuid", bUuid, "name", building.getName(),
                    "is_leaf", "1", "status", "0", "root_object_id", rootNode.getId(),
                    "new_root_object_id", rootNode.getId(), "offline_deleted", 0));
            insert(c, "bi_task", mapOf("id", taskId, "building_id", building.getId(),
                    "std_version", "5230-2026", "status", "0"));
            insert(c, "bi_object", downloadedObjectRow(rootUuid, "", rootNode.getId(),
                    "ROOT", "全桥根节点", null, null));
            insert(c, "bi_object", downloadedObjectRow(u1, rootUuid, u1Node.getId(),
                    "UNIT", "评定单元一", "B01", null));
            insert(c, "bi_object", downloadedObjectRow(u2, rootUuid, u2Node.getId(),
                    "UNIT", "评定单元二", "B01", null));
        }

        // ---------- 阶段2：现场离线作业——只在下发的 UNIT 下增补 SPAN/LAYER/PART，不碰 bi_building ----------
        try (Connection c = open(appDb)) {
            // 故意乱序插入（PART/SPAN 先于同批 LAYER 之外的节点），模拟 App 任意时刻建节点 + 服务端多轮父链解析
            insert(c, "bi_object", objectRow(slabUuid, layerUuid, "PART", "实心板", null, null,
                    "{\"part\":\"slab\"}", 75, null));
            insert(c, "bi_object", objectRow(u1s1, u1, "SPAN", "第1跨", "B01", 1, null, null, null));
            insert(c, "bi_object", objectRow(u1s2, u1, "SPAN", "第2跨", "B01", 2, null, null, null));
            insert(c, "bi_object", objectRow(u2s1, u2, "SPAN", "第1跨", "B01", 1, null, null, null));
            insert(c, "bi_object", objectRow(u2s2, u2, "SPAN", "第2跨", "B01", 2, null, null, null));
            insert(c, "bi_object", objectRow(layerUuid, u1s1, "LAYER", "上部结构", null, null,
                    "{\"layer\":\"superstructure\"}", null, new BigDecimal("0.40")));
        }

        // ---------- 阶段3：第一次同步（仅结构增补；buildings 恒为空数组，云端既存父节点走 UUID 回查） ----------
        JsonNode res1 = upload(token(), extractPayloadFromAppDb());
        assertEquals(0, res1.path("code").asInt(-1), "第一批同步失败: " + res1);

        BiObject layerNode = biObjectMapper.selectByOfflineUuid(layerUuid);
        BiObject slabNode = biObjectMapper.selectByOfflineUuid(slabUuid);
        BiObject u1s1Node = biObjectMapper.selectByOfflineUuid(u1s1);
        assertNotNull(slabNode);
        assertNotNull(u1s1Node);
        assertEquals(u1Node.getId(), u1s1Node.getParentId(), "现场新增跨应挂到下发的评定单元一");
        assertEquals(u1s1Node.getId(), layerNode.getParentId(), "现场新增结构层应挂到第1跨");
        assertEquals(layerNode.getId(), slabNode.getParentId(), "现场新增板部件应挂到上部结构层");

        // 离线不更新 bi_building：两批同步前后桥梁行（名称/旧根/新根）保持云端建桥时的状态
        Building untouched = buildingMapper.selectByOfflineUuid(bUuid);
        assertEquals(building.getName(), untouched.getName());
        assertEquals(rootNode.getId(), untouched.getRootObjectId());
        assertEquals(rootNode.getId(), untouched.getNewRootObjectId());

        String elemUuid = p + "element";
        String anchorUuid = p + "anchor";
        String disUuid = p + "disease";
        String detUuid = p + "detail";
        String attUuid = p + "photo";
        String uploadUuid = UUID.randomUUID().toString().replace("-", "");

        // ---------- 阶段4：构件 Element 页录入 + 拍照（OSS 直传唯一通道：presign → 真实 PUT → confirm） ----------
        assumeOssReady();
        byte[] photo = jpegBytes("crack-" + p + ".jpg");
        JsonNode signed = presign(uploadUuid, "crack-" + p + ".jpg", photo.length);
        assertEquals("v2-attachment/" + uploadUuid + ".jpg",
                signed.path("objectKey").asText(), "objectKey 应落在 v2-attachment/ 前缀下且与 uploadUuid 绑定");
        assertEquals(200, putToOss(signed.path("uploadUrl").asText(), photo), "预签名 URL 直传应返回 200");
        JsonNode photoItem = confirm(uploadUuid, signed.path("objectKey").asText(), "crack-" + p + ".jpg");
        assertTrue(photoItem.hasNonNull("minioId"), "confirm 应返回登记的 fileMap id: " + photoItem);
        Long photoMinioId = photoItem.path("minioId").asLong();
        assertTrue(photoItem.path("thumbMinioId").isNull() || photoItem.path("thumbMinioId").isMissingNode(),
                "OSS 直传不生成服务端缩略图");

        try (Connection c = open(appDb)) {
            insert(c, "bi_element", mapOf(
                    "offline_uuid", elemUuid, "code", "EL-APP-1", "name", "1号板",
                    "object_uuid", slabUuid, "status", "0",
                    "is_offline_data", 1, "offline_deleted", 0));
            insert(c, "bi_span_element_part", mapOf(
                    "offline_uuid", anchorUuid, "element_uuid", elemUuid,
                    "span_uuid", u1s1, "part_uuid", slabUuid, "is_shared", 0,
                    "is_offline_data", 1, "offline_deleted", 0));
            insert(c, "bi_disease", mapOf(
                    "offline_uuid", disUuid, "task_id", taskId,
                    "object_uuid", slabUuid, "element_uuid", elemUuid,
                    "disease_type_id", ediType.getId(), "type", "结构性裂缝",
                    "description", "App现场记录：板底横向裂缝", "level", 2,
                    "quantity", "1", "participate_assess", "1", "attachment_count", 0,
                    "is_offline_data", 1, "offline_deleted", 0));
            insert(c, "bi_disease_detail", mapOf(
                    "offline_uuid", detUuid, "disease_uuid", disUuid,
                    "length1", 1.2, "width", 0.25,
                    "is_offline_data", 1, "offline_deleted", 0));
            insert(c, "bi_attachment", mapOf(
                    "offline_uuid", attUuid, "name", "crack-" + p + ".jpg", "type", 1,
                    "minio_id", photoMinioId,
                    "offline_subject_uuid", disUuid,
                    "is_offline_data", 1, "offline_deleted", 0));
            // 构件级人工判定：EFI=1（缺损发展变化状况显著）
            insert(c, "bi_assess_manual_input", mapOf(
                    "offline_uuid", p + "manual", "task_id", taskId,
                    "element_uuid", elemUuid, "efi", 1,
                    "is_offline_data", 1, "offline_deleted", 0));
            // 应设未设：上部结构支座缺失（幻影件），作用范围单元1第1跨
            insert(c, "bi_assess_absent_mark", mapOf(
                    "offline_uuid", p + "absent", "task_id", taskId,
                    "unit_uuid", u1, "span_uuid", u1s1,
                    "part_key", "bearing", "layer_key", "superstructure",
                    "is_offline_data", 1, "offline_deleted", 0));
        }

        // ---------- 阶段5：第二次同步（构件/病害/详情/照片/人工判定） ----------
        JsonNode res2 = upload(token(), extractPayloadFromAppDb());
        assertEquals(0, res2.path("code").asInt(-1), "第二批同步失败: " + res2);

        // 两批同步均不携带 buildings：桥梁行保持云端建桥时状态，无任何回写
        Building stillUntouched = buildingMapper.selectByOfflineUuid(bUuid);
        assertEquals(building.getName(), stillUntouched.getName());
        assertEquals(rootNode.getId(), stillUntouched.getRootObjectId());
        assertEquals(rootNode.getId(), stillUntouched.getNewRootObjectId());

        Element savedElement = elementMapper.selectByOfflineUuid(elemUuid);
        assertNotNull(savedElement);
        SpanElementPart savedAnchor = spanElementPartMapper.selectByOfflineUuid(anchorUuid);
        assertNotNull(savedAnchor);
        assertEquals(savedElement.getId(), savedAnchor.getElementId());
        assertEquals(u1s1Node.getId(), savedAnchor.getSpanId());
        assertEquals(slabNode.getId(), savedAnchor.getPartId());

        Disease savedDisease = diseaseMapper.selectByOfflineUuid(disUuid);
        assertNotNull(savedDisease);
        assertEquals(taskId, savedDisease.getTaskId());
        assertEquals(elemUuid, savedDisease.getElementUuid());
        assertEquals("1", savedDisease.getParticipateAssess());
        DiseaseDetail savedDetail = diseaseDetailMapper.selectByOfflineUuid(detUuid);
        assertNotNull(savedDetail);
        assertEquals(savedDisease.getId(), savedDetail.getDiseaseId());
        assertEquals(0, new BigDecimal("0.25").compareTo(savedDetail.getWidth()));

        AssessManualInput savedManual = manualInputMapper.selectByOfflineUuid(p + "manual");
        assertNotNull(savedManual);
        assertEquals(taskId, savedManual.getTaskId());
        assertEquals(savedElement.getId(), savedManual.getElementId());
        assertEquals(1, savedManual.getEfi());
        AssessAbsentMark savedAbsent = absentMarkMapper.selectByOfflineUuid(p + "absent");
        assertNotNull(savedAbsent);
        assertEquals(u1s1Node.getId(), savedAbsent.getSpanId());
        assertEquals(u1Node.getId(), savedAbsent.getUnitId());
        assertEquals("bearing", savedAbsent.getPartKey());

        Attachment savedPhoto = attachmentMapper.selectByOfflineUuid(attUuid);
        assertNotNull(savedPhoto);
        assertEquals(savedDisease.getId(), savedPhoto.getSubjectId());
        assertEquals(photoMinioId, savedPhoto.getMinioId());
        assertNull(savedPhoto.getThumbMinioId(), "OSS 直传附件无服务端缩略图");
        assertEquals(1, diseaseMapper.selectByOfflineUuid(disUuid).getAttachmentCount(),
                "病害照片落库后 attachment_count 应重算为 1");

        // oss:// 双存储路由：登记行必须带 oss:// 前缀，且能经 FileMapServiceImpl 读回原始照片字节
        FileMap photoFm = fileMapMapper.selectFileMapById(photoMinioId);
        assertNotNull(photoFm, "bi_file_map 行应存在: " + photoMinioId);
        assertTrue(photoFm.getNewName().startsWith(OssV2AttachmentService.OSS_NEW_NAME_PREFIX),
                "OSS 直传登记必须带 oss:// 前缀: " + photoFm.getNewName());
        assertArrayEquals(photo, fileMapService.handleFileDownload(photoMinioId),
                "oss:// 记录应能读回原始照片字节");

        // 注：5230 评定计算引擎与四张结果表已从当前分支清理，本测试仅覆盖 App 两批离线同步 + 附件预上传 + 人工判定落库。
    }

    // ---------- App 端模拟辅助 ----------

    /** 云端建桥时创建的评定单元（ROOT 下挂 B01 单元）。 */
    private BiObject newBiUnit(String uuid, Long rootId, String name) {
        BiObject unit = new BiObject();
        unit.setName(name);
        unit.setParentId(rootId);
        unit.setNodeType("UNIT");
        unit.setBridgeType("B01");
        unit.setOfflineUuid(uuid);
        unit.setStatus("0");
        biObjectMapper.insertBiObject(unit);
        return unit;
    }

    /**
     * 离线包下发行形态（对应 SqliteService.insertBiObjects）：
     * 带 server_id 与父 uuid、is_offline_data=0，App 视为服务端数据不回传。
     */
    private Map<String, Object> downloadedObjectRow(String uuid, String parentUuid, Long serverId,
                                                    String nodeType, String name,
                                                    String bridgeType, Integer spanNo) {
        Map<String, Object> m = mapOf(
                "offline_uuid", uuid, "server_id", serverId, "parent_uuid", parentUuid,
                "name", name, "node_type", nodeType, "status", "0",
                "is_offline_data", 0, "offline_deleted", 0);
        if (bridgeType != null) m.put("bridge_type", bridgeType);
        if (spanNo != null) m.put("span_no", spanNo);
        return m;
    }

    private Map<String, Object> objectRow(String uuid, String parent, String nodeType, String name,
                                          String bridgeType, Integer spanNo, String propsJson,
                                          Integer omega, BigDecimal gamma) {
        Map<String, Object> m = mapOf(
                "offline_uuid", uuid, "parent_uuid", parent == null ? "" : parent,
                "name", name, "node_type", nodeType, "status", "0",
                "is_offline_data", 1, "offline_deleted", 0);
        if (bridgeType != null) m.put("bridge_type", bridgeType);
        if (spanNo != null) m.put("span_no", spanNo);
        if (propsJson != null) m.put("props_json", propsJson);
        if (omega != null) m.put("omega", omega);
        if (gamma != null) m.put("gamma", gamma);
        return m;
    }

    /** 从 App 本地 user.db 抽取 is_offline_data=1 增量行，按 sync/upload 十二段键名组装。 */
    private Map<String, Object> extractPayloadFromAppDb() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        try (Connection c = open(appDb)) {
            // 桥梁由云端建桥时创建并随包下发：现场不新增/修改桥梁，buildings 恒为空数组
            // （本地 bi_building 行是带 server_id 的下发行，App 不会回传）
            payload.put("buildings", new ArrayList<>());
            payload.put("objects", extract(c, "bi_object"));
            // components 为冻结旧链：v1.6 App 新功能不产生该键
            payload.put("elements", extract(c, "bi_element"));
            payload.put("spanElementParts", extract(c, "bi_span_element_part"));
            payload.put("diseases", extract(c, "bi_disease"));
            payload.put("diseaseDetails", extract(c, "bi_disease_detail"));
            payload.put("attachments", extract(c, "bi_attachment"));
            payload.put("assessManualInputs", extract(c, "bi_assess_manual_input"));
            payload.put("assessAbsentMarks", extract(c, "bi_assess_absent_mark"));
            payload.put("assessSingleControlMarks", extract(c, "bi_assess_single_control_mark"));
        }
        return payload;
    }

    private List<Map<String, Object>> extract(Connection c, String table) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!tableExists(c, table)) return rows;
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT * FROM " + table + " WHERE is_offline_data = 1")) {
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> item = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    item.put(snakeToCamel(md.getColumnName(i)), rs.getObject(i));
                }
                // 本地主键/审计列不带入载荷（与 ClosedLoop 夹具同一教训：避免 id 误入新增分支）
                item.remove("id");
                item.remove("serverId");
                item.remove("createBy");
                item.remove("createTime");
                item.remove("updateBy");
                item.remove("updateTime");
                rows.add(item);
            }
        }
        return rows;
    }

    private String token() throws Exception {
        // 登录账号可用环境变量覆盖（远程 bi 库用 APP_E2E_USER=qx；docker bi_test 用默认 znjc_test_1）
        MvcResult login = mockMvc.perform(post("/jwt/login")
                        .param("username", envOrDefault("APP_E2E_USER", "znjc_test_1"))
                        .param("password", envOrDefault("APP_E2E_PASS", "123456")))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                login.getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode tokenNode = json.get("token");
        assertNotNull(tokenNode, "登录返回缺少token: " + json);
        return tokenNode.asText();
    }

    private JsonNode upload(String token, Map<String, Object> payload) throws Exception {
        payload.put("syncUuid", UUID.randomUUID().toString());
        payload.put("clientInfo", "AppOfflineWorkflowE2ETest/1.0");
        payload.put("taskId", null); // 键保留模拟 App，taskId 以各行业务列为准
        MvcResult result = mockMvc.perform(post("/api/v2/sync/upload")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    // ---------- OSS 直传辅助（与 OssV2AttachmentE2ETest 同一套语义） ----------

    /** 缺 OSS 凭证/桶配置时整体跳过：照片段已无 MinIO 降级路径，不做假绿。 */
    private void assumeOssReady() {
        Assumptions.assumeTrue(!env("OSS_ACCESS_KEY_ID").isEmpty(),
                "未注入 OSS_ACCESS_KEY_ID，跳过 App 离线全链路 E2E");
        Assumptions.assumeTrue(!env("OSS_ACCESS_KEY_SECRET").isEmpty(),
                "未注入 OSS_ACCESS_KEY_SECRET，跳过 App 离线全链路 E2E");
        Assumptions.assumeTrue(!env("OSS_V2_ATTACHMENT_BUCKET").isEmpty(),
                "未注入 OSS_V2_ATTACHMENT_BUCKET（须为公共读桶），跳过 App 离线全链路 E2E");
    }

    /** 走 MockMvc + JWT 调真实控制器 /api/v2/sync/attachment/oss/presign，返回 data[0]。 */
    private JsonNode presign(String uploadUuid, String fileName, int fileSize) throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("uploadUuid", uploadUuid);
        item.put("fileName", fileName);
        item.put("contentType", "image/jpeg");
        item.put("fileSize", fileSize);
        Map<String, Object> body = Collections.singletonMap("items", Collections.singletonList(item));
        MvcResult result = mockMvc.perform(post("/api/v2/sync/attachment/oss/presign")
                        .header("Authorization", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "presign 请求失败: " + json);
        return json.path("data").get(0);
    }

    /** 走 MockMvc + JWT 调真实控制器 /api/v2/sync/attachment/oss/confirm，返回 data.items[0]。 */
    private JsonNode confirm(String uploadUuid, String objectKey, String fileName) throws Exception {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("uploadUuid", uploadUuid);
        item.put("objectKey", objectKey);
        item.put("fileName", fileName);
        item.put("contentType", "image/jpeg");
        Map<String, Object> body = Collections.singletonMap("items", Collections.singletonList(item));
        MvcResult result = mockMvc.perform(post("/api/v2/sync/attachment/oss/confirm")
                        .header("Authorization", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "confirm 请求失败: " + json);
        return json.path("data").path("items").get(0);
    }

    /** 真实直传阿里云 OSS：Content-Type 必须与 presign 申请一致，否则签名 403。 */
    private int putToOss(String uploadUrl, byte[] payload) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
        conn.setRequestMethod("PUT");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(payload.length);
        conn.setRequestProperty("Content-Type", "image/jpeg");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        }
        int code = conn.getResponseCode();
        try (InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in != null) {
                byte[] buf = new byte[1024];
                while (in.read(buf) > 0) {
                    // 丢弃响应体
                }
            }
        } catch (Exception ignored) {
            // 响应体读取失败不影响状态码断言
        }
        conn.disconnect();
        return code;
    }

    /** 生成一张真实可解码的 JPEG 字节（OSS 不校验内容，但保持与 App 拍照产物同构）。 */
    private byte[] jpegBytes(String name) throws Exception {
        BufferedImage img = new BufferedImage(1280, 960, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private Connection open(Path db) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
    }

    private void insert(Connection c, String table, Map<String, Object> row) throws SQLException {
        Set<String> cols = columnsOf(c, table);
        Map<String, Object> effective = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (cols.contains(e.getKey())) effective.put(e.getKey(), e.getValue());
        }
        if (effective.isEmpty()) return;
        String sql = "INSERT INTO " + table + " (" + String.join(", ", effective.keySet())
                + ") VALUES (" + String.join(", ", Collections.nCopies(effective.size(), "?")) + ")";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            for (Object v : effective.values()) ps.setObject(i++, v);
            ps.executeUpdate();
        }
    }

    private boolean tableExists(Connection c, String table) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type='table' AND name=?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Set<String> columnsOf(Connection c, String table) throws SQLException {
        Set<String> cols = new HashSet<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) cols.add(rs.getString("name"));
        }
        return cols;
    }

    private static String snakeToCamel(String name) {
        if (name == null || !name.contains("_")) return name;
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char ch : name.toCharArray()) {
            if (ch == '_') {
                up = true;
            } else {
                sb.append(up ? Character.toUpperCase(ch) : ch);
                up = false;
            }
        }
        return sb.toString();
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }
}
