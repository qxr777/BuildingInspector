package edu.whut.cs.bi.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.RuoYiApplication;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.system.mapper.SysUserMapper;
import edu.whut.cs.bi.api.service.OssV2AttachmentService;
import edu.whut.cs.bi.biz.domain.AssessAbsentMark;
import edu.whut.cs.bi.biz.domain.AssessManualInput;
import edu.whut.cs.bi.biz.domain.Attachment;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Disease;
import edu.whut.cs.bi.biz.domain.DiseaseDetail;
import edu.whut.cs.bi.biz.domain.Element;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.domain.Project;
import edu.whut.cs.bi.biz.domain.SpanElementPart;
import edu.whut.cs.bi.biz.domain.SyncLog;
import edu.whut.cs.bi.biz.domain.Task;
import edu.whut.cs.bi.biz.mapper.AssessAbsentMarkMapper;
import edu.whut.cs.bi.biz.mapper.AssessManualInputMapper;
import edu.whut.cs.bi.biz.mapper.AttachmentMapper;
import edu.whut.cs.bi.biz.mapper.BiObjectMapper;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseDetailMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseMapper;
import edu.whut.cs.bi.biz.mapper.ElementMapper;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.mapper.ProjectMapper;
import edu.whut.cs.bi.biz.mapper.ProjectUserMapper;
import edu.whut.cs.bi.biz.mapper.SpanElementPartMapper;
import edu.whut.cs.bi.biz.mapper.SyncLogMapper;
import edu.whut.cs.bi.biz.mapper.TaskMapper;
import edu.whut.cs.bi.biz.service.IFileMapService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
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
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * App 现场离线作业全链路 E2E（JTG/T 5230—2026）：
 * <ol>
 *   <li>云端先行（等价 Web 端建桥、建项目并关联检测人员、下发任务，发生在下载离线包之前）：
 *       ROOT 根节点 + 2 个评定单元、挂接新树根的桥梁、关联测试账号的项目、
 *       5230 评定任务全部在云端建好；</li>
 *   <li>准备离线双库：
 *       <ul>
 *         <li>下载公共字典包 {@code common.db}（默认 {@code http://59.110.81.142:9000/public/f3/f3a8334d45974a618d805c0eeef2d477.db}），
 *             校验其中包含 21 个桥型模板根节点；</li>
 *         <li>通过 Controller 触发 {@code POST /api/v2/user/{id}/sqlite} 生成新的用户级 {@code user.db}
 *             上传至 MinIO（{@code http://59.110.81.142:9000}），再调用 {@code GET /api/v2/user/{id}/sqlite}
 *             获取地址并下载到本地临时文件，校验包内已包含桥梁、任务与 ROOT/UNIT（is_offline_data=0）；</li>
 *       </ul>
 *   </li>
 *   <li>现场离线作业——依据 {@code common.db} 展开桥型模板树：指定 UNIT 为 21 个桥型模板之一
 *       （{@code B01.root} 整体式实心板梁桥、整体式空心板梁桥），在 UNIT 下新增 SPAN，
 *       并按 {@code bi_template_object} 递归实例化该模板的 LAYER/PART 树结构写入 {@code bi_object}
 *       （保留 {@code template_object_id}、{@code props_json}、{@code gamma}、{@code omega}）；
 *       故意乱序插入以覆盖多轮父链解析；</li>
 *   <li>第一批 sync/upload（JWT + MockMvc，走真实控制器/十二段管线，buildings 为空数组）；
 *       断言 SPAN、LAYER、PART 按模板父链落库；</li>
 *   <li>App 在构件 {@code Element} 页录入病害：从 {@code common.db} 的
 *       {@code bi_template_object_leaf_object} → {@code bi_leaf_object} → {@code bi_lo_disease_type} → {@code bi_disease_type}
 *       查出目标 PART 绑定的 {@code LEAF_OBJECT} 及其允许关联的真实病害类型，
 *       同时关联 {@code LEAF_OBJECT}（{@code leaf_object_id}）与 {@code PART} 类型 Object（{@code object_uuid}），
 *       拍照走 OSS 直传唯一通道（presign → 真实 PUT 阿里云 → confirm 登记 {@code oss://} 记录）后回填附件元数据，
 *       并录入人工判定（EFI=1）与应设未设标记（幻影支座，作用于单元1第1跨）；</li>
 *   <li>第二批 sync/upload，断言构件/锚定/病害（含 {@code biObjectId}、{@code objectUuid}、{@code elementUuid}、
 *       {@code leafObjectId}、{@code diseaseTypeId}）/详情/照片({@code oss://} 路由)/人工判定落库；</li>
 *   <li>第三批 sync/upload（离线更新与删除）：先下载第二批重建的 {@code user.db} 对齐端侧状态，
 *       对 1 张存量照片重拍替换（同 {@code offline_uuid} + 新 {@code upload_uuid} 走 OSS 直传），
 *       同时离线更新构件、病害#2、详情#2、附件#2、人工判定（5 项），并标记删除附件#1、病害#3（级联删详情/附件）、
 *       应设未设标记与空 {@code SPAN} 节点（4 项）；校验 {@code syncSuccessCount==5}、服务端状态及重建后 {@code user.db}。</li>
 * </ol>
 *
 * <p>注：5230 评定计算引擎与四张结果表已从当前分支清理，本测试不再触发 calculate。</p>
 *
 * @Tag("E2E") 手工执行，需远程/本地 MySQL（含第八·十/十一/十二部分 DDL 及 5230 字典种子）、
 * MinIO（http://59.110.81.142:9000）、znjc_test_1/123456 账号（可通过 APP_E2E_USER / APP_E2E_PASS 覆盖）、
 * common.db（可通过 APP_E2E_COMMON_DB_URL 覆盖）
 * 以及真实阿里云 OSS 公共读桶（注入 OSS_ACCESS_KEY_ID / OSS_ACCESS_KEY_SECRET / OSS_V2_ATTACHMENT_BUCKET，
 * 缺失任一项时在 OSS 阶段跳过，不假绿）。
 * @Transactional 回滚 MySQL，OSS 照片对象与新上传到 MinIO 的 user_&lt;id&gt;.db 会保留在远端存储。
 */
@SpringBootTest(classes = RuoYiApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "minio.url=http://59.110.81.142:9000",
        "minio.endpoint=http://59.110.81.142:9000",
        "spring.datasource.druid.web-stat-filter.enabled=false",
        "spring.datasource.druid.webStatFilter.enabled=false",
        "spring.datasource.druid.stat-view-servlet.enabled=false",
        "spring.datasource.druid.statViewServlet.enabled=false"
})
@Tag("E2E")
@Transactional
public class AppOfflineWorkflowE2ETest {

    private static final Logger log = LoggerFactory.getLogger(AppOfflineWorkflowE2ETest.class);

    private static final String DEFAULT_COMMON_DB_URL =
            "http://59.110.81.142:9000/public/f3/f3a8334d45974a618d805c0eeef2d477.db";
    private static final String TARGET_TEMPLATE_ROOT_CODE = "B01.root";
    private static final String TARGET_BRIDGE_TYPE = "B01";
    private static final String TARGET_PART_NODE_CODE = "B01.part.slab";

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

    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private ProjectMapper projectMapper;
    @Autowired
    private ProjectUserMapper projectUserMapper;
    @Autowired
    private BuildingMapper buildingMapper;
    @Autowired
    private BiObjectMapper biObjectMapper;
    @Autowired
    private TaskMapper taskMapper;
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
    private SyncLogMapper syncLogMapper;
    @Autowired
    private IFileMapService fileMapService;

    private String lastSyncUuid;

    private Path appDb;
    private Path commonDb;

    @BeforeEach
    void initTempDbPaths() throws Exception {
        appDb = Files.createTempFile("app-offline-", ".db");
        commonDb = Files.createTempFile("app-common-", ".db");
    }

    @AfterEach
    void cleanup() throws Exception {
        Files.deleteIfExists(appDb);
        Files.deleteIfExists(commonDb);
    }

    @Test
    @DisplayName("E2E-APP-001: 下载common.db并生成下载user.db→按模板补充bi_object树→构件页录入关联LEAF_OBJECT与PART→OSS直传→三批同步(含离线更新与删除)落库")
    void testFieldAddSpansParts_captureDisease_sync_thenBackendAssessment() throws Exception {
        StepTimer timer = new StepTimer("E2E-APP-001");
        String p = "app001-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        String bUuid = p + "building";
        String rootUuid = p + "root";
        String u1 = p + "unit1";
        String u2 = p + "unit2";
        String u1s1 = p + "u1span1";
        String u1s2 = p + "u1span2";
        String u2s1 = p + "u2span1";
        String u2s2 = p + "u2span2";

        try {
            // ---------- 阶段0：云端先行（等价 Web 建桥+建项目关联用户+任务下发，发生在离线包下载之前） ----------
            timer.begin("前置·阶段0 云端建桥/建项目/关联用户/下发任务");
            SysUser user = sysUserMapper.selectUserByLoginName(loginUsername());
            assertNotNull(user, "测试登录账号不存在: " + loginUsername());
            Long userId = user.getUserId();

            Project project = new Project();
            project.setName("App现场离线E2E项目-" + p);
            project.setStatus("0");
            project.setDelFlag("0");
            projectMapper.insertProject(project);
            assertNotNull(project.getId(), "项目创建失败");
            projectUserMapper.saveProjectUser(project.getId(), Collections.singletonList(userId), "1");

            BiObject rootNode = new BiObject();
            rootNode.setName("全桥根节点");
            rootNode.setParentId(0L);
            rootNode.setNodeType("ROOT");
            rootNode.setOfflineUuid(rootUuid);
            rootNode.setStatus("0");
            biObjectMapper.insertBiObject(rootNode);

            // 云端建 UNIT（桥型模板由现场作业时从 common.db 的 21 个模板中指定并展开）
            BiObject u1Node = newBiUnit(u1, rootNode.getId(), "评定单元一");
            BiObject u2Node = newBiUnit(u2, rootNode.getId(), "评定单元二");

            Building building = new Building();
            building.setName("App现场检查桥");
            building.setIsLeaf("1");
            building.setOfflineUuid(bUuid);
            building.setRootObjectId(rootNode.getId());
            building.setNewRootObjectId(rootNode.getId()); // 新树根在云端建桥时已挂好
            buildingMapper.insertBuilding(building);

            Task task = new Task();
            task.setProjectId(project.getId());
            task.setBuildingId(building.getId());
            task.setStdVersion("5230-2026");
            taskMapper.insertTask(task);
            Long taskId = task.getId();
            timer.end("projectId=" + project.getId() + ", buildingId=" + building.getId() + ", taskId=" + taskId);

            // ---------- 阶段1：下载 common.db；向 Controller 请求生成并下载新的 user.db ----------
            timer.begin("前置·阶段1 下载 common.db");
            downloadToFile(commonDbUrl(), commonDb);
            timer.end("大小=" + formatSize(Files.size(commonDb)) + ", url=" + commonDbUrl());

            timer.begin("前置·阶段1 解析 common.db 桥型模板与 LEAF_OBJECT 允许病害");
            long templateRootId;
            List<TemplateNode> templateNodes;
            List<LeafObjectDiseaseChoice> leafDiseaseChoices;
            try (Connection cc = open(commonDb)) {
                assertEquals(21, queryCount(cc,
                        "SELECT COUNT(*) FROM bi_template_object WHERE parent_id = 0 AND node_type = 'ROOT'"),
                        "common.db 中应包含 21 个桥型模板根节点");

                templateRootId = loadTemplateRootId(cc, TARGET_TEMPLATE_ROOT_CODE);
                templateNodes = loadTemplateDescendants(cc, templateRootId);
                assertFalse(templateNodes.isEmpty(), "模板 " + TARGET_TEMPLATE_ROOT_CODE + " 下应存在 LAYER/PART 子树");

                TemplateNode slabTemplate = templateNodes.stream()
                        .filter(n -> TARGET_PART_NODE_CODE.equals(n.nodeCode))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("模板中未找到目标 PART 节点: " + TARGET_PART_NODE_CODE));
                leafDiseaseChoices = loadAllowedLeafObjectDiseases(cc, slabTemplate.id, 3);
                assertEquals(3, leafDiseaseChoices.size(), "模板 " + TARGET_PART_NODE_CODE + " 下应至少有 3 种允许关联的病害类型");
            }
            timer.end("模板节点=" + templateNodes.size() + ", 选用病害="
                    + leafDiseaseChoices.get(0).diseaseTypeCode + ","
                    + leafDiseaseChoices.get(1).diseaseTypeCode + ","
                    + leafDiseaseChoices.get(2).diseaseTypeCode);

            timer.begin("前置·阶段1 JWT 登录 (POST /jwt/login)");
            String jwt = token();
            timer.end("user=" + loginUsername() + ", userId=" + userId);

            timer.begin("前置·阶段1 查询 user.db 地址 (GET /api/v2/user/{id}/sqlite)");
            String downloadUrl = getUserSqliteUrlOrNull(jwt, userId);
            boolean reusedExistingUserDb = (downloadUrl != null);
            if (reusedExistingUserDb) {
                timer.end("命中已有 user.db，跳过重新生成 | url=" + downloadUrl);
            } else {
                timer.end("未找到已有 user.db，准备触发生成");
                timer.begin("前置·阶段1 服务端生成 user.db (POST /api/v2/user/{id}/sqlite)");
                downloadUrl = generateUserSqlite(jwt, userId);
                timer.end("url=" + downloadUrl);
            }

            timer.begin("前置·阶段1 下载 user.db 并校验");
            downloadToFile(downloadUrl, appDb);
            try (Connection c = open(appDb)) {
                assertTrue(tableExists(c, "bi_building") && tableExists(c, "bi_task") && tableExists(c, "bi_object"),
                        "下载的 user.db 应包含 bi_building / bi_task / bi_object 核心表");
                if (!reusedExistingUserDb) {
                    assertEquals(1, queryCount(c,
                            "SELECT COUNT(*) FROM bi_building WHERE offline_uuid = ?", bUuid),
                            "下载的 user.db 应包含刚创建的桥梁");
                    assertEquals(1, queryCount(c,
                            "SELECT COUNT(*) FROM bi_task WHERE id = ?", taskId),
                            "下载的 user.db 应包含刚创建的任务");
                    assertEquals(3, queryCount(c,
                            "SELECT COUNT(*) FROM bi_object WHERE offline_uuid IN (?, ?, ?) AND is_offline_data = 0",
                            rootUuid, u1, u2),
                            "下载的 user.db 应包含云端下发的 ROOT 与 2 个 UNIT（is_offline_data=0）");
                }
            }
            timer.end("大小=" + formatSize(Files.size(appDb)) + (reusedExistingUserDb ? "（复用已有包）" : "（新生成包）"));

            // ---------- 阶段2：现场离线作业——指定 UNIT 为 B01 模板，依据 common.db 补充 SPAN + 模板树结构 ----------
            timer.begin("前置·阶段2 本地 SQLite 逆序写入 SPAN + B01 模板树");
            Map<Long, String> templateIdToUuid = new LinkedHashMap<>();
            for (TemplateNode tn : templateNodes) {
                templateIdToUuid.put(tn.id, p + "tpl-" + tn.nodeCode.replace('.', '-'));
            }
            String superLayerUuid = templateNodes.stream()
                    .filter(n -> "B01.layer.superstructure".equals(n.nodeCode))
                    .map(n -> templateIdToUuid.get(n.id))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("模板中未找到 B01.layer.superstructure"));
            TemplateNode slabTemplate = templateNodes.stream()
                    .filter(n -> TARGET_PART_NODE_CODE.equals(n.nodeCode))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("模板中未找到 " + TARGET_PART_NODE_CODE));
            String slabUuid = templateIdToUuid.get(slabTemplate.id);

            try (Connection c = open(appDb)) {
                // 故意按 PART → LAYER → SPAN 逆序插入，覆盖服务端多轮父链解析
                List<TemplateNode> reversed = new ArrayList<>(templateNodes);
                Collections.reverse(reversed);
                for (TemplateNode tn : reversed) {
                    String parentUuid = tn.parentId == templateRootId ? u1s1 : templateIdToUuid.get(tn.parentId);
                    insert(c, "bi_object", templateObjectRow(templateIdToUuid.get(tn.id), parentUuid, tn));
                }
                insert(c, "bi_object", objectRow(u1s1, u1, "SPAN", "第1跨", TARGET_BRIDGE_TYPE, 1));
                insert(c, "bi_object", objectRow(u1s2, u1, "SPAN", "第2跨", TARGET_BRIDGE_TYPE, 2));
                insert(c, "bi_object", objectRow(u2s1, u2, "SPAN", "第1跨", TARGET_BRIDGE_TYPE, 1));
                insert(c, "bi_object", objectRow(u2s2, u2, "SPAN", "第2跨", TARGET_BRIDGE_TYPE, 2));
            }

            long expectedLayerCount = templateNodes.stream().filter(n -> "LAYER".equals(n.nodeType)).count();
            long expectedPartCount = templateNodes.stream().filter(n -> "PART".equals(n.nodeType)).count();
            assertTrue(expectedLayerCount > 0 && expectedPartCount > 0, "模板应同时包含 LAYER 与 PART 节点");
            timer.end("SPAN=4, LAYER=" + expectedLayerCount + ", PART=" + expectedPartCount);

            // ---------- 阶段3：第一次同步（对应指南 §2 步骤10-12，buildings 恒为空数组） ----------
            timer.begin("第一批同步·步骤10 抽取增量行并 snake_case → camelCase 组装");
            Map<String, Object> payload1 = extractPayloadFromAppDb();
            timer.end("objects=" + ((List<?>) payload1.get("objects")).size());

            timer.begin("第一批同步·步骤11 POST /api/v2/sync/upload（落库 + 重建 user.db）");
            JsonNode res1 = upload(jwt, payload1);
            assertEquals(0, res1.path("code").asInt(-1), "第一批同步失败: " + res1);
            timer.end("code=" + res1.path("code").asInt()
                    + ", url=" + res1.path("data").path("url").asText()
                    + ", size=" + res1.path("data").path("size").asText());

            timer.begin("第一批同步·步骤12 校验服务端结构树落库与父链");
            BiObject layerNode = biObjectMapper.selectByOfflineUuid(superLayerUuid);
            BiObject slabNode = biObjectMapper.selectByOfflineUuid(slabUuid);
            BiObject u1s1Node = biObjectMapper.selectByOfflineUuid(u1s1);
            assertNotNull(slabNode);
            assertNotNull(layerNode);
            assertNotNull(u1s1Node);
            assertEquals(u1Node.getId(), u1s1Node.getParentId(), "现场新增跨应挂到下发的评定单元一");
            assertEquals(u1s1Node.getId(), layerNode.getParentId(), "模板上部结构层应挂到第1跨");
            assertEquals(layerNode.getId(), slabNode.getParentId(), "模板板部件应挂到上部结构层");
            assertEquals(slabTemplate.id, slabNode.getTemplateObjectId(), "PART 节点应保留 common.db 中的 template_object_id");
            assertEquals(slabTemplate.props, slabNode.getPropsJson(), "PART 节点应保留 common.db 中的 props_json");
            assertEquals("PART", slabNode.getNodeType(), "目标节点类型应为 PART");
            assertEquals(loginUsername(), slabNode.getCreateBy(), "第一批新增结构节点应记录当前操作用户 createBy");
            SyncLog batch1Log = syncLogMapper.selectBySyncUuid(lastSyncUuid);
            assertNotNull(batch1Log, "第一批同步应写入 bi_sync_log");
            assertEquals(userId, batch1Log.getUserId(), "bi_sync_log 应记录操作用户 userId");
            assertEquals(1, batch1Log.getStatus(), "第一批同步日志状态应为成功(1)");
            assertTrue(batch1Log.getRemark() != null && batch1Log.getRemark().contains("成功 19，失败 0"),
                    "第一批 bi_sync_log remark 应记录成功/失败条数: " + batch1Log.getRemark());

            for (TemplateNode tn : templateNodes) {
                BiObject synced = biObjectMapper.selectByOfflineUuid(templateIdToUuid.get(tn.id));
                assertNotNull(synced, "模板节点未同步落库: " + tn.nodeCode);
                assertEquals(tn.id, synced.getTemplateObjectId(), "template_object_id 不匹配: " + tn.nodeCode);
            }

            // 离线不更新 bi_building：两批同步前后桥梁行（名称/旧根/新根）保持云端建桥时的状态
            Building untouched = buildingMapper.selectByOfflineUuid(bUuid);
            assertEquals(building.getName(), untouched.getName());
            assertEquals(rootNode.getId(), untouched.getRootObjectId());
            assertEquals(rootNode.getId(), untouched.getNewRootObjectId());
            timer.end("已核对全部 " + templateNodes.size() + " 个模板节点及桥梁未改动");

            String elemUuid = p + "element";
            String anchorUuid = p + "anchor";

            // 3 条病害分别绑定 2 / 2 / 1 张测试 JPEG（共 3 条病害、3 条详情、5 张照片）
            int[] photoCountsPerDisease = new int[]{2, 2, 1};
            List<String> diseaseUuids = new ArrayList<>();
            List<String> detailUuids = new ArrayList<>();
            List<String> attUuids = new ArrayList<>();
            List<Integer> attDiseaseIndex = new ArrayList<>();
            List<String> uploadUuids = new ArrayList<>();
            List<String> photoNames = new ArrayList<>();
            List<byte[]> photos = new ArrayList<>();

            // ---------- 阶段4：构件 Element 页录入 + 3条病害关联 LEAF_OBJECT 与 PART + 5张照片 OSS 批量直传 ----------
            assumeOssReady();

            timer.begin("第二批·步骤1-2 冻结写入 + 生成 5 张测试 JPEG 与 uploadUuid");
            int photoSeq = 1;
            for (int d = 0; d < leafDiseaseChoices.size(); d++) {
                diseaseUuids.add(p + "disease-" + (d + 1));
                detailUuids.add(p + "detail-" + (d + 1));
                for (int k = 0; k < photoCountsPerDisease[d]; k++) {
                    String fileName = "disease-" + (d + 1) + "-photo-" + (k + 1) + "-" + p + ".jpg";
                    attUuids.add(p + "photo-" + photoSeq);
                    attDiseaseIndex.add(d);
                    uploadUuids.add(UUID.randomUUID().toString().replace("-", ""));
                    photoNames.add(fileName);
                    photos.add(jpegBytes(photoSeq));
                    photoSeq++;
                }
            }
            long totalPhotoBytes = photos.stream().mapToLong(b -> b.length).sum();
            timer.end("病害数=" + diseaseUuids.size() + ", 图片数=" + photos.size()
                    + ", 总大小=" + formatSize(totalPhotoBytes));

            timer.begin("第二批·步骤3-4 POST /api/v2/sync/attachment/query（presign 前批量回查 5 项）");
            JsonNode beforeUpload = queryAttachments(jwt, uploadUuids);
            assertEquals(uploadUuids.size(), beforeUpload.size(), "query 应返回与请求等长的数组: " + beforeUpload);
            for (int i = 0; i < uploadUuids.size(); i++) {
                assertEquals(uploadUuids.get(i), beforeUpload.get(i).path("uploadUuid").asText(),
                        "query 返回顺序应与请求一致: index=" + i);
                assertFalse(beforeUpload.get(i).path("uploaded").asBoolean(),
                        "presign 前 query 应返回 uploaded=false: " + uploadUuids.get(i));
                assertTrue(beforeUpload.get(i).path("minioId").isNull() || beforeUpload.get(i).path("minioId").isMissingNode(),
                        "presign 前 query 返回的 minioId 应为 null");
            }
            timer.end("全部 " + uploadUuids.size() + " 项 uploaded=false");

            timer.begin("第二批·步骤5-6 POST /api/v2/sync/attachment/oss/presign（批量签发 5 个 PUT URL）");
            List<Map<String, Object>> presignItems = new ArrayList<>();
            for (int i = 0; i < uploadUuids.size(); i++) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("uploadUuid", uploadUuids.get(i));
                item.put("fileName", photoNames.get(i));
                item.put("contentType", "image/jpeg");
                item.put("fileSize", photos.get(i).length);
                presignItems.add(item);
            }
            JsonNode signedList = presignBatch(jwt, presignItems);
            assertEquals(uploadUuids.size(), signedList.size(), "presign 返回条数应与请求一致");
            List<String> objectKeys = new ArrayList<>();
            List<String> uploadUrls = new ArrayList<>();
            for (int i = 0; i < uploadUuids.size(); i++) {
                JsonNode signed = signedList.get(i);
                String expectedKey = "v2-attachment/" + uploadUuids.get(i) + ".jpg";
                assertEquals(expectedKey, signed.path("objectKey").asText(),
                        "objectKey 应落在 v2-attachment/ 前缀下且与 uploadUuid 绑定");
                assertEquals("presigned", signed.path("status").asText(), "预签名状态应为 presigned: " + signed);
                objectKeys.add(signed.path("objectKey").asText());
                uploadUrls.add(signed.path("uploadUrl").asText());
            }
            timer.end("已签发 " + objectKeys.size() + " 个 PUT URL");

            timer.begin("第二批·步骤7 PUT <uploadUrl> 直传 5 张原图至阿里云 OSS");
            for (int i = 0; i < uploadUrls.size(); i++) {
                long putStartNs = System.nanoTime();
                int httpCode = putToOss(uploadUrls.get(i), photos.get(i));
                long putMs = (System.nanoTime() - putStartNs) / 1_000_000L;
                assertEquals(200, httpCode, "预签名 URL 直传应返回 200: " + photoNames.get(i));
                log.info("[E2E-APP-001]   PUT OSS [{}/{}] {} | 大小={} | 耗时={} ms",
                        i + 1, uploadUrls.size(), objectKeys.get(i), formatSize(photos.get(i).length), putMs);
            }
            timer.end("5 张全部 HTTP 200, 总大小=" + formatSize(totalPhotoBytes));

            timer.begin("第二批·步骤8-9 POST /api/v2/sync/attachment/oss/confirm（批量校验并登记 5 项）");
            List<Map<String, Object>> confirmItems = new ArrayList<>();
            for (int i = 0; i < uploadUuids.size(); i++) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("uploadUuid", uploadUuids.get(i));
                item.put("objectKey", objectKeys.get(i));
                item.put("fileName", photoNames.get(i));
                item.put("contentType", "image/jpeg");
                confirmItems.add(item);
            }
            JsonNode confirmList = confirmBatch(jwt, confirmItems);
            assertEquals(uploadUuids.size(), confirmList.size(), "confirm 返回条数应与请求一致");
            List<Long> photoMinioIds = new ArrayList<>();
            for (int i = 0; i < uploadUuids.size(); i++) {
                JsonNode photoItem = confirmList.get(i);
                assertTrue(photoItem.hasNonNull("minioId"), "confirm 应返回登记的 fileMap id: " + photoItem);
                assertTrue(photoItem.path("thumbMinioId").isNull() || photoItem.path("thumbMinioId").isMissingNode(),
                        "OSS 直传不生成服务端缩略图");
                photoMinioIds.add(photoItem.path("minioId").asLong());
            }
            timer.end("minioIds=" + photoMinioIds + ", thumbMinioId 均为 null");

            timer.begin("第二批·步骤3-4(复查) POST /api/v2/sync/attachment/query（confirm 后批量回查 5 项）");
            JsonNode afterUpload = queryAttachments(jwt, uploadUuids);
            assertEquals(uploadUuids.size(), afterUpload.size(), "confirm 后 query 应返回与请求等长的数组: " + afterUpload);
            for (int i = 0; i < uploadUuids.size(); i++) {
                assertTrue(afterUpload.get(i).path("uploaded").asBoolean(),
                        "confirm 后 query 应返回 uploaded=true: " + uploadUuids.get(i));
                assertEquals(photoMinioIds.get(i).longValue(), afterUpload.get(i).path("minioId").asLong(),
                        "confirm 后 query 返回的 minioId 应与 confirm 一致");
                assertTrue(afterUpload.get(i).path("thumbMinioId").isNull() || afterUpload.get(i).path("thumbMinioId").isMissingNode(),
                        "OSS 直传 query 返回的 thumbMinioId 应为 null");
            }
            timer.end("全部 " + uploadUuids.size() + " 项 uploaded=true 且 minioId 一致");

            timer.begin("第二批·步骤10 回填 minioId 并写入本地 SQLite + 组装载荷");
            try (Connection c = open(appDb)) {
                insert(c, "bi_element", mapOf(
                        "offline_uuid", elemUuid, "code", "EL-APP-1", "name", "1号板",
                        "object_uuid", slabUuid, "status", "0",
                        "is_offline_data", 1, "offline_deleted", 0));
                insert(c, "bi_span_element_part", mapOf(
                        "offline_uuid", anchorUuid, "element_uuid", elemUuid,
                        "span_uuid", u1s1, "part_uuid", slabUuid, "is_shared", 0,
                        "is_offline_data", 1, "offline_deleted", 0));

                for (int d = 0; d < leafDiseaseChoices.size(); d++) {
                    LeafObjectDiseaseChoice choice = leafDiseaseChoices.get(d);
                    insert(c, "bi_disease", mapOf(
                            "offline_uuid", diseaseUuids.get(d), "task_id", taskId,
                            "object_uuid", slabUuid, "element_uuid", elemUuid,
                            "leaf_object_id", choice.leafObjectId,
                            "disease_type_id", choice.diseaseTypeId,
                            "type", choice.diseaseTypeName,
                            "description", "App现场记录#" + (d + 1) + "：" + choice.leafObjectName + " - " + choice.diseaseTypeName,
                            "level", (d % 3) + 1,
                            "quantity", String.valueOf(d + 1), "participate_assess", "1", "attachment_count", 0,
                            "is_offline_data", 1, "offline_deleted", 0));
                    insert(c, "bi_disease_detail", mapOf(
                            "offline_uuid", detailUuids.get(d), "disease_uuid", diseaseUuids.get(d),
                            "length1", 1.0 + d * 0.4, "width", 0.25 + d * 0.05,
                            "is_offline_data", 1, "offline_deleted", 0));
                }

                for (int i = 0; i < attUuids.size(); i++) {
                    int dIdx = attDiseaseIndex.get(i);
                    insert(c, "bi_attachment", mapOf(
                            "offline_uuid", attUuids.get(i), "name", photoNames.get(i), "type", 1,
                            "minio_id", photoMinioIds.get(i),
                            "offline_subject_uuid", diseaseUuids.get(dIdx),
                            "is_offline_data", 1, "offline_deleted", 0));
                }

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
            Map<String, Object> payload2 = extractPayloadFromAppDb();
            timer.end("elements=" + ((List<?>) payload2.get("elements")).size()
                    + ", diseases=" + ((List<?>) payload2.get("diseases")).size()
                    + ", diseaseDetails=" + ((List<?>) payload2.get("diseaseDetails")).size()
                    + ", attachments=" + ((List<?>) payload2.get("attachments")).size());

            // ---------- 阶段5：第二次同步（对应指南 §2 步骤11-12） ----------
            timer.begin("第二批·步骤11 POST /api/v2/sync/upload（构件/病害/附件/判定落库 + 重建 user.db）");
            JsonNode res2 = upload(jwt, payload2);
            assertEquals(0, res2.path("code").asInt(-1), "第二批同步失败: " + res2);
            timer.end("code=" + res2.path("code").asInt()
                    + ", url=" + res2.path("data").path("url").asText()
                    + ", size=" + res2.path("data").path("size").asText());

            timer.begin("第二批·步骤12 校验落库结果（构件/锚定/3条病害/3条详情/5条附件/人工判定）");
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

            List<Disease> savedDiseases = new ArrayList<>();
            for (int d = 0; d < leafDiseaseChoices.size(); d++) {
                LeafObjectDiseaseChoice choice = leafDiseaseChoices.get(d);
                Disease savedDisease = diseaseMapper.selectByOfflineUuid(diseaseUuids.get(d));
                assertNotNull(savedDisease, "病害未落库: " + diseaseUuids.get(d));
                assertEquals(taskId, savedDisease.getTaskId());
                assertEquals(slabNode.getId(), savedDisease.getBiObjectId(), "病害应关联 PART 类型 Object 服务端 ID");
                assertEquals(slabUuid, savedDisease.getObjectUuid(), "病害应关联 PART 类型 Object offline_uuid");
                assertEquals(elemUuid, savedDisease.getElementUuid(), "病害应关联构件 Element");
                assertEquals(choice.leafObjectId, savedDisease.getLeafObjectId(),
                        "病害应关联 common.db 规定的 LEAF_OBJECT");
                assertEquals(choice.diseaseTypeId, savedDisease.getDiseaseTypeId(),
                        "病害类型应为 common.db 中 LEAF_OBJECT 允许的病害类型");
                assertEquals("1", savedDisease.getParticipateAssess());
                assertEquals(photoCountsPerDisease[d], savedDisease.getAttachmentCount(),
                        "病害#" + (d + 1) + " 照片落库后 attachment_count 应重算正确");
                savedDiseases.add(savedDisease);

                DiseaseDetail savedDetail = diseaseDetailMapper.selectByOfflineUuid(detailUuids.get(d));
                assertNotNull(savedDetail, "病害详情未落库: " + detailUuids.get(d));
                assertEquals(savedDisease.getId(), savedDetail.getDiseaseId());
            }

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
            assertEquals(loginUsername(), savedElement.getCreateBy(), "第二批新增构件应记录操作用户 createBy");
            assertEquals(loginUsername(), savedDiseases.get(0).getCreateBy(), "第二批新增病害应记录操作用户 createBy");
            assertEquals(loginUsername(), savedManual.getCreateBy(), "第二批新增人工判定应记录操作用户 createBy");
            assertEquals(loginUsername(), savedAbsent.getCreateBy(), "第二批新增应设未设标记应记录操作用户 createBy");
            SyncLog batch2Log = syncLogMapper.selectBySyncUuid(lastSyncUuid);
            assertNotNull(batch2Log, "第二批同步应写入 bi_sync_log");
            assertEquals(userId, batch2Log.getUserId(), "第二批 bi_sync_log 应记录操作用户 userId");
            assertEquals(1, batch2Log.getStatus(), "第二批同步日志状态应为成功(1)");
            assertTrue(batch2Log.getRemark() != null && batch2Log.getRemark().contains("失败 0"),
                    "第二批 bi_sync_log remark 应记录成功/失败条数: " + batch2Log.getRemark());

            for (int i = 0; i < attUuids.size(); i++) {
                int dIdx = attDiseaseIndex.get(i);
                Attachment savedPhoto = attachmentMapper.selectByOfflineUuid(attUuids.get(i));
                assertNotNull(savedPhoto, "附件未落库: " + attUuids.get(i));
                assertEquals(savedDiseases.get(dIdx).getId(), savedPhoto.getSubjectId());
                assertEquals(photoMinioIds.get(i), savedPhoto.getMinioId());
                assertNull(savedPhoto.getThumbMinioId(), "OSS 直传附件无服务端缩略图");
            }
            timer.end("3条病害(附件数2/2/1)、3条详情、5条附件与人工判定断言全部通过");

            timer.begin("第二批·步骤12(续) 校验 5 个 oss:// 双存储路由并读回原图字节");
            for (int i = 0; i < photoMinioIds.size(); i++) {
                Long fmId = photoMinioIds.get(i);
                FileMap photoFm = fileMapMapper.selectFileMapById(fmId);
                assertNotNull(photoFm, "bi_file_map 行应存在: " + fmId);
                assertTrue(photoFm.getNewName().startsWith(OssV2AttachmentService.OSS_NEW_NAME_PREFIX),
                        "OSS 直传登记必须带 oss:// 前缀: " + photoFm.getNewName());
                byte[] downloadedPhoto = fileMapService.handleFileDownload(fmId);
                assertArrayEquals(photos.get(i), downloadedPhoto, "oss:// 记录应能读回原始照片字节: " + fmId);
            }
            timer.end("全部 5 个 oss:// 记录均读回原始字节一致");

            // ---------- 阶段6：第三批同步·离线更新与删除 ----------
            timer.begin("第三批·步骤1-9 模拟重拍替换 1 张照片（OSS 直传，同 offlineUuid 新 uploadUuid）");
            String replacedUploadUuid = UUID.randomUUID().toString().replace("-", "");
            String replacedPhotoName = "disease-1-photo-2-replaced-" + p + ".jpg";
            byte[] replacedPhotoBytes = jpegBytes(99);
            Map<String, Object> replacePresignItem = new LinkedHashMap<>();
            replacePresignItem.put("uploadUuid", replacedUploadUuid);
            replacePresignItem.put("fileName", replacedPhotoName);
            replacePresignItem.put("contentType", "image/jpeg");
            replacePresignItem.put("fileSize", replacedPhotoBytes.length);
            JsonNode replaceSignedList = presignBatch(jwt, Collections.singletonList(replacePresignItem));
            assertEquals(1, replaceSignedList.size(), "替换照片 presign 返回条数应为 1");
            String replacedObjectKey = replaceSignedList.get(0).path("objectKey").asText();
            String replacedUploadUrl = replaceSignedList.get(0).path("uploadUrl").asText();
            assertEquals(200, putToOss(replacedUploadUrl, replacedPhotoBytes), "替换照片直传 OSS 应返回 200");
            Map<String, Object> replaceConfirmItem = new LinkedHashMap<>();
            replaceConfirmItem.put("uploadUuid", replacedUploadUuid);
            replaceConfirmItem.put("objectKey", replacedObjectKey);
            replaceConfirmItem.put("fileName", replacedPhotoName);
            replaceConfirmItem.put("contentType", "image/jpeg");
            JsonNode replaceConfirmList = confirmBatch(jwt, Collections.singletonList(replaceConfirmItem));
            assertEquals(1, replaceConfirmList.size(), "替换照片 confirm 返回条数应为 1");
            Long replacedMinioId = replaceConfirmList.get(0).path("minioId").asLong();
            assertTrue(replacedMinioId > 0 && !replacedMinioId.equals(photoMinioIds.get(1)),
                    "替换照片应分配新的 minioId");
            timer.end("newMinioId=" + replacedMinioId + ", 大小=" + formatSize(replacedPhotoBytes.length));

            timer.begin("第三批·步骤10 同步第二批 user.db 并标记离线更新与删除");
            // 模拟 App 在第二批同步成功后已用服务端重建的 user.db 覆盖本地库（is_offline_data=0, attachment_count 已重算）
            downloadToFile(res2.path("data").path("url").asText(), appDb);
            String updatedElementName = "1号板(已修订)";
            String updatedElementCode = "EL-APP-1R";
            String updatedDiseaseDesc = "App现场修订#2：复测更新";
            int updatedDiseaseLevel = 3;
            int updatedDiseaseQty = 5;
            BigDecimal updatedLength1 = new BigDecimal("2.6");
            BigDecimal updatedWidth = new BigDecimal("0.45");
            int updatedEfi = 2;
            try (Connection c = open(appDb)) {
                // 离线更新（5 项：构件、病害#2、详情#2、病害#1附件#2重拍替换、人工判定）
                executeUpdate(c, "UPDATE bi_element SET name = ?, code = ?, is_offline_data = 1, offline_deleted = 0 WHERE offline_uuid = ?",
                        updatedElementName, updatedElementCode, elemUuid);
                executeUpdate(c, "UPDATE bi_disease SET description = ?, level = ?, quantity = ?, is_offline_data = 1, offline_deleted = 0 WHERE offline_uuid = ?",
                        updatedDiseaseDesc, String.valueOf(updatedDiseaseLevel), String.valueOf(updatedDiseaseQty), diseaseUuids.get(1));
                executeUpdate(c, "UPDATE bi_disease_detail SET length1 = ?, width = ?, is_offline_data = 1, offline_deleted = 0 WHERE offline_uuid = ?",
                        updatedLength1.doubleValue(), updatedWidth.doubleValue(), detailUuids.get(1));
                executeUpdate(c, "UPDATE bi_attachment SET name = ?, minio_id = ?, is_offline_data = 1, offline_deleted = 0 WHERE offline_uuid = ?",
                        replacedPhotoName, replacedMinioId, attUuids.get(1));
                executeUpdate(c, "UPDATE bi_assess_manual_input SET efi = ?, is_offline_data = 1, offline_deleted = 0 WHERE offline_uuid = ?",
                        updatedEfi, p + "manual");

                // 离线删除（4 项：病害#1照片#1、病害#3及级联子项、应设未设标记、空 SPAN u2s2）
                markOfflineDeleted(c, "bi_attachment", attUuids.get(0));
                markOfflineDeleted(c, "bi_disease", diseaseUuids.get(2));
                markOfflineDeleted(c, "bi_assess_absent_mark", p + "absent");
                markOfflineDeleted(c, "bi_object", u2s2);
            }
            Map<String, Object> payload3 = extractPayloadFromAppDb();
            timer.end("更新=5(element/disease/detail/attachment/manual), 删除=4(object/disease/attachment/absent)");

            timer.begin("第三批·步骤11 POST /api/v2/sync/upload（离线更新与删除 + 重建 user.db）");
            JsonNode res3 = upload(jwt, payload3);
            assertEquals(0, res3.path("code").asInt(-1), "第三批同步失败: " + res3);
            assertEquals(0, res3.path("data").path("syncFailureCount").asInt(0),
                    "第三批同步不应存在失败项: " + res3);
            assertEquals(5, res3.path("data").path("syncSuccessCount").asInt(-1),
                    "同批更新5项+删除4项时，syncSuccessCount 应仅统计非删除更新项(5): " + res3);
            String res3DbUrl = res3.path("data").path("url").asText();
            assertFalse(res3DbUrl.isEmpty(), "第三批同步应返回重建后的 user.db 下载地址: " + res3);
            timer.end("code=" + res3.path("code").asInt()
                    + ", successCount=" + res3.path("data").path("syncSuccessCount").asInt()
                    + ", url=" + res3DbUrl
                    + ", size=" + res3.path("data").path("size").asText());

            timer.begin("第三批·步骤12 校验服务端更新/重拍替换/删除级联与重算");
            // 删除校验
            assertNull(attachmentMapper.selectByOfflineUuid(attUuids.get(0)), "附件#1 应已物理删除");
            assertNull(diseaseMapper.selectByOfflineUuid(diseaseUuids.get(2)), "病害#3 应已物理删除");
            assertNull(diseaseDetailMapper.selectByOfflineUuid(detailUuids.get(2)), "病害#3 详情应已级联物理删除");
            assertNull(attachmentMapper.selectByOfflineUuid(attUuids.get(4)), "病害#3 照片应已级联物理删除");
            assertNull(absentMarkMapper.selectByOfflineUuid(p + "absent"), "应设未设标记应已物理删除");
            assertNull(biObjectMapper.selectByOfflineUuid(u2s2),
                    "空 SPAN 节点 u2s2 逻辑删除(del_flag='1')后按有效节点查询应为空");
            assertNotNull(biObjectMapper.selectByOfflineUuid(u2s1), "同级 SPAN 节点 u2s1 应保留");

            // 更新校验
            Element updatedElement = elementMapper.selectByOfflineUuid(elemUuid);
            assertNotNull(updatedElement);
            assertEquals(updatedElementName, updatedElement.getName(), "构件名称应已更新");
            assertEquals(updatedElementCode, updatedElement.getCode(), "构件编码应已更新");

            Disease updatedDisease2 = diseaseMapper.selectByOfflineUuid(diseaseUuids.get(1));
            assertNotNull(updatedDisease2);
            assertEquals(updatedDiseaseDesc, updatedDisease2.getDescription(), "病害#2 描述应已更新");
            assertEquals(updatedDiseaseLevel, updatedDisease2.getLevel(), "病害#2 等级应已更新");
            assertEquals(updatedDiseaseQty, updatedDisease2.getQuantity(), "病害#2 数量应已更新");
            assertEquals(2, updatedDisease2.getAttachmentCount(), "未变动附件的病害#2 attachment_count 应保持 2");

            DiseaseDetail updatedDetail2 = diseaseDetailMapper.selectByOfflineUuid(detailUuids.get(1));
            assertNotNull(updatedDetail2);
            assertEquals(0, updatedLength1.compareTo(updatedDetail2.getLength1()), "详情#2 length1 应已更新");
            assertEquals(0, updatedWidth.compareTo(updatedDetail2.getWidth()), "详情#2 width 应已更新");

            Attachment replacedAtt = attachmentMapper.selectByOfflineUuid(attUuids.get(1));
            assertNotNull(replacedAtt, "病害#1 的第 2 张附件应保留");
            assertEquals(replacedMinioId, replacedAtt.getMinioId(), "重拍替换后 minioId 应切为新值");
            assertEquals(replacedPhotoName, replacedAtt.getName(), "重拍替换后文件名应已更新");
            assertEquals(1, diseaseMapper.selectByOfflineUuid(diseaseUuids.get(0)).getAttachmentCount(),
                    "病害#1 删#1+替换#2 后 attachment_count 应为 1（不翻倍）");
            assertArrayEquals(replacedPhotoBytes, fileMapService.handleFileDownload(replacedMinioId),
                    "替换后的 oss:// 照片应能读回新原图字节");

            AssessManualInput updatedManual = manualInputMapper.selectByOfflineUuid(p + "manual");
            assertNotNull(updatedManual);
            assertEquals(updatedEfi, updatedManual.getEfi(), "人工判定 EFI 应已更新为 2");
            assertEquals(loginUsername(), updatedElement.getUpdateBy(), "第三批更新构件应记录操作用户 updateBy");
            assertEquals(loginUsername(), updatedDisease2.getUpdateBy(), "第三批更新病害应记录操作用户 updateBy");
            assertEquals(loginUsername(), replacedAtt.getUpdateBy(), "第三批替换附件应记录操作用户 updateBy");
            assertEquals(loginUsername(), updatedManual.getUpdateBy(), "第三批更新人工判定应记录操作用户 updateBy");
            SyncLog batch3Log = syncLogMapper.selectBySyncUuid(lastSyncUuid);
            assertNotNull(batch3Log, "第三批同步应写入 bi_sync_log");
            assertEquals(userId, batch3Log.getUserId(), "第三批 bi_sync_log 应记录操作用户 userId");
            assertEquals(1, batch3Log.getStatus(), "第三批同步日志状态应为成功(1)");
            assertTrue(batch3Log.getRemark() != null && batch3Log.getRemark().contains("成功 5，失败 0"),
                    "第三批 bi_sync_log remark 应记录成功/失败条数: " + batch3Log.getRemark());
            timer.end("5项更新(含照片重拍替换不翻倍)与4项删除/级联/重算断言全部通过");

            timer.begin("第三批·步骤13 下载重建 user.db 校验更新与删除同步结果");
            downloadToFile(res3DbUrl, appDb);
            try (Connection c = open(appDb)) {
                // 删除项不在新库中
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_attachment WHERE offline_uuid = ?", attUuids.get(0)),
                        "重建 user.db 不应再包含已删附件#1");
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_disease WHERE offline_uuid = ?", diseaseUuids.get(2)),
                        "重建 user.db 不应再包含已删病害#3");
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_disease_detail WHERE offline_uuid = ?", detailUuids.get(2)),
                        "重建 user.db 不应再包含级联删除的详情#3");
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_attachment WHERE offline_uuid = ?", attUuids.get(4)),
                        "重建 user.db 不应再包含级联删除的附件#5");
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_assess_absent_mark WHERE offline_uuid = ?", p + "absent"),
                        "重建 user.db 不应再包含已删应设未设标记");
                assertEquals(0, queryCount(c, "SELECT COUNT(*) FROM bi_object WHERE offline_uuid = ?", u2s2),
                        "重建 user.db 不应再包含逻辑删除的空 SPAN 节点 u2s2");
                // 更新项与计数回端一致，且 is_offline_data=0
                assertEquals(1, queryCount(c, "SELECT COUNT(*) FROM bi_element WHERE offline_uuid = ? AND name = ? AND code = ? AND is_offline_data = 0",
                        elemUuid, updatedElementName, updatedElementCode),
                        "重建 user.db 中构件应已更新且 is_offline_data=0");
                assertEquals(1, queryCount(c, "SELECT COUNT(*) FROM bi_disease WHERE offline_uuid = ? AND attachment_count = 1 AND is_offline_data = 0",
                        diseaseUuids.get(0)),
                        "重建 user.db 中病害#1 attachment_count 应为 1 且 is_offline_data=0");
                assertEquals(1, queryCount(c, "SELECT COUNT(*) FROM bi_disease WHERE offline_uuid = ? AND description = ? AND attachment_count = 2 AND is_offline_data = 0",
                        diseaseUuids.get(1), updatedDiseaseDesc),
                        "重建 user.db 中病害#2 应已更新、attachment_count=2 且 is_offline_data=0");
                assertEquals(1, queryCount(c, "SELECT COUNT(*) FROM bi_attachment WHERE offline_uuid = ? AND minio_id = ? AND name = ? AND is_offline_data = 0",
                        attUuids.get(1), replacedMinioId, replacedPhotoName),
                        "重建 user.db 中附件#2 应已切换为替换后的 minio_id/name 且 is_offline_data=0");
                assertEquals(1, queryCount(c, "SELECT COUNT(*) FROM bi_assess_manual_input WHERE offline_uuid = ? AND efi = ? AND is_offline_data = 0",
                        p + "manual", updatedEfi),
                        "重建 user.db 中人工判定 EFI 应已更新为 2 且 is_offline_data=0");
            }
            timer.end("重建 user.db 已验证全部更新/删除同步且 is_offline_data=0");

            log.info("[E2E][步骤13说明] 开发指南步骤13（下载校验 → 关DB → 备份旧库三件套 → 原子替换 → integrity_check → 失败回滚）由客户端 App 执行，本测试已校验服务端返回 url。");
        } finally {
            timer.printSummary();
        }

        // 注：5230 评定计算引擎与四张结果表已从当前分支清理，本测试仅覆盖 App 三批离线同步（含离线更新与删除）+ 附件预上传 + 人工判定落库。
    }

    /** 记录 E2E 各步骤耗时并输出汇总表，便于定位超过 2 分钟用例的性能瓶颈。 */
    private static class StepTimer {
        private static class Record {
            final String step;
            final long elapsedMs;
            final String detail;
            Record(String step, long elapsedMs, String detail) {
                this.step = step;
                this.elapsedMs = elapsedMs;
                this.detail = detail;
            }
        }

        private final String name;
        private final long totalStartNs = System.nanoTime();
        private final List<Record> records = new ArrayList<>();
        private String currentStep;
        private long currentStartNs;

        StepTimer(String name) {
            this.name = name;
            log.info("========== [{}] 开始执行 ==========", name);
        }

        void begin(String step) {
            if (currentStep != null) {
                end("未显式结束");
            }
            currentStep = step;
            currentStartNs = System.nanoTime();
            log.info("[{}] ▶ 开始 | {}", name, step);
        }

        void end(String detail) {
            if (currentStep == null) {
                return;
            }
            long ms = (System.nanoTime() - currentStartNs) / 1_000_000L;
            records.add(new Record(currentStep, ms, detail == null ? "" : detail));
            log.info("[{}] ✔ 完成 | {} | 耗时={} ms{}", name, currentStep, ms,
                    detail == null || detail.isEmpty() ? "" : " | " + detail);
            currentStep = null;
        }

        void printSummary() {
            if (currentStep != null) {
                long ms = (System.nanoTime() - currentStartNs) / 1_000_000L;
                records.add(new Record(currentStep + " (中断)", ms, "未完成"));
                currentStep = null;
            }
            long totalMs = Math.max(1L, (System.nanoTime() - totalStartNs) / 1_000_000L);
            StringBuilder sb = new StringBuilder();
            sb.append("\n========== [").append(name).append("] 各步骤耗时汇总（总计 ")
                    .append(totalMs).append(" ms） ==========\n");
            for (int i = 0; i < records.size(); i++) {
                Record r = records.get(i);
                double pct = (r.elapsedMs * 100.0) / totalMs;
                sb.append(String.format("  %2d. %-58s %8d ms (%5.1f%%)%s%n",
                        i + 1, r.step, r.elapsedMs, pct,
                        r.detail.isEmpty() ? "" : " | " + r.detail));
            }
            sb.append("=================================================================================");
            log.info(sb.toString());
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
    }

    // ---------- common.db 模板与字典读取辅助 ----------

    private static String commonDbUrl() {
        return envOrDefault("APP_E2E_COMMON_DB_URL", DEFAULT_COMMON_DB_URL);
    }

    private long loadTemplateRootId(Connection cc, String nodeCode) throws SQLException {
        try (PreparedStatement ps = cc.prepareStatement(
                "SELECT id FROM bi_template_object WHERE node_code = ? AND node_type = 'ROOT' LIMIT 1")) {
            ps.setString(1, nodeCode);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "common.db 中未找到桥型模板根节点: " + nodeCode);
                return rs.getLong("id");
            }
        }
    }

    /** 按 BFS 顺序读取指定模板根节点下的所有 LAYER/PART 子节点。 */
    private List<TemplateNode> loadTemplateDescendants(Connection cc, long rootId) throws SQLException {
        List<TemplateNode> result = new ArrayList<>();
        List<Long> frontier = new ArrayList<>(Collections.singletonList(rootId));
        while (!frontier.isEmpty()) {
            List<Long> nextFrontier = new ArrayList<>();
            for (Long parentId : frontier) {
                try (PreparedStatement ps = cc.prepareStatement(
                        "SELECT id, parent_id, name, node_code, node_type, props, gamma, omega, is_main_component "
                                + "FROM bi_template_object WHERE parent_id = ? ORDER BY order_num, id")) {
                    ps.setLong(1, parentId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            TemplateNode node = new TemplateNode();
                            node.id = rs.getLong("id");
                            node.parentId = rs.getLong("parent_id");
                            node.name = rs.getString("name");
                            node.nodeCode = rs.getString("node_code");
                            node.nodeType = rs.getString("node_type");
                            node.props = rs.getString("props");
                            double gammaVal = rs.getDouble("gamma");
                            node.gamma = rs.wasNull() ? null : BigDecimal.valueOf(gammaVal);
                            int omegaVal = rs.getInt("omega");
                            node.omega = rs.wasNull() ? null : omegaVal;
                            int mainVal = rs.getInt("is_main_component");
                            node.isMainComponent = rs.wasNull() ? null : mainVal;
                            result.add(node);
                            nextFrontier.add(node.id);
                        }
                    }
                }
            }
            frontier = nextFrontier;
        }
        return result;
    }

    /** 从 common.db 查询目标 PART 模板节点绑定的 LEAF_OBJECT 及其允许关联的前 N 个病害类型。 */
    private List<LeafObjectDiseaseChoice> loadAllowedLeafObjectDiseases(Connection cc, long templateObjectId, int limit)
            throws SQLException {
        String sql = "SELECT lo.id AS lo_id, lo.code AS lo_code, lo.name AS lo_name, "
                + "dt.id AS dt_id, dt.code AS dt_code, dt.name AS dt_name "
                + "FROM bi_template_object_leaf_object tolo "
                + "JOIN bi_leaf_object lo ON lo.id = tolo.leaf_object_id "
                + "JOIN bi_lo_disease_type lodt ON lodt.leaf_object_id = lo.id "
                + "JOIN bi_disease_type dt ON dt.id = lodt.disease_type_id "
                + "WHERE tolo.template_object_id = ? "
                + "ORDER BY lo.id, dt.id LIMIT ?";
        List<LeafObjectDiseaseChoice> choices = new ArrayList<>();
        try (PreparedStatement ps = cc.prepareStatement(sql)) {
            ps.setLong(1, templateObjectId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LeafObjectDiseaseChoice choice = new LeafObjectDiseaseChoice();
                    choice.leafObjectId = rs.getLong("lo_id");
                    choice.leafObjectCode = rs.getString("lo_code");
                    choice.leafObjectName = rs.getString("lo_name");
                    choice.diseaseTypeId = rs.getLong("dt_id");
                    choice.diseaseTypeCode = rs.getString("dt_code");
                    choice.diseaseTypeName = rs.getString("dt_name");
                    choices.add(choice);
                }
            }
        }
        assertFalse(choices.isEmpty(),
                "common.db 中 template_object_id=" + templateObjectId + " 未配置可关联的 LEAF_OBJECT 病害类型");
        return choices;
    }

    private static class TemplateNode {
        long id;
        long parentId;
        String name;
        String nodeCode;
        String nodeType;
        String props;
        BigDecimal gamma;
        Integer omega;
        Integer isMainComponent;
    }

    private static class LeafObjectDiseaseChoice {
        long leafObjectId;
        String leafObjectCode;
        String leafObjectName;
        long diseaseTypeId;
        String diseaseTypeCode;
        String diseaseTypeName;
    }

    // ---------- App 端模拟辅助 ----------

    /** 云端建桥时创建的评定单元（ROOT 下挂 UNIT 节点，现场再指定桥型模板）。 */
    private BiObject newBiUnit(String uuid, Long rootId, String name) {
        BiObject unit = new BiObject();
        unit.setName(name);
        unit.setParentId(rootId);
        unit.setNodeType("UNIT");
        unit.setOfflineUuid(uuid);
        unit.setStatus("0");
        biObjectMapper.insertBiObject(unit);
        return unit;
    }

    private Map<String, Object> objectRow(String uuid, String parent, String nodeType, String name,
                                          String bridgeType, Integer spanNo) {
        Map<String, Object> m = mapOf(
                "offline_uuid", uuid, "parent_uuid", parent == null ? "" : parent,
                "name", name, "node_type", nodeType, "status", "0",
                "is_offline_data", 1, "offline_deleted", 0);
        if (bridgeType != null) m.put("bridge_type", bridgeType);
        if (spanNo != null) m.put("span_no", spanNo);
        return m;
    }

    private Map<String, Object> templateObjectRow(String uuid, String parentUuid, TemplateNode tn) {
        Map<String, Object> m = mapOf(
                "offline_uuid", uuid, "parent_uuid", parentUuid,
                "name", tn.name, "node_type", tn.nodeType,
                "template_object_id", tn.id,
                "status", "0", "is_offline_data", 1, "offline_deleted", 0);
        if (tn.props != null) m.put("props_json", tn.props);
        if (tn.omega != null) m.put("omega", tn.omega);
        if (tn.gamma != null) m.put("gamma", tn.gamma);
        if (tn.isMainComponent != null) m.put("is_main_component", tn.isMainComponent);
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

    private String loginUsername() {
        // 登录账号可用环境变量覆盖（远程 bi 库用 APP_E2E_USER=qx；docker bi_test 用默认 znjc_test_1）
        return envOrDefault("APP_E2E_USER", "znjc_test_1");
    }

    private String token() throws Exception {
        MvcResult login = mockMvc.perform(post("/jwt/login")
                        .param("username", loginUsername())
                        .param("password", envOrDefault("APP_E2E_PASS", "123456")))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                login.getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode tokenNode = json.get("token");
        assertNotNull(tokenNode, "登录返回缺少token: " + json);
        return tokenNode.asText();
    }

    /** 调真实 Controller 触发生成用户级 user.db 并上传 MinIO，返回 data.url。 */
    private String generateUserSqlite(String token, Long userId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v2/user/{id}/sqlite", userId)
                        .header("Authorization", token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "触发生成 user.db 失败: " + json);
        String url = json.path("data").path("url").asText();
        assertTrue(!url.isEmpty(), "生成 user.db 返回缺少 data.url: " + json);
        return url;
    }

    /** 调真实 Controller 获取用户级 user.db 下载地址；若尚未生成或无 url 则返回 null。 */
    private String getUserSqliteUrlOrNull(String token, Long userId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v2/user/{id}/sqlite", userId)
                        .header("Authorization", token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        if (json.path("code").asInt(-1) != 0) {
            return null;
        }
        String url = json.path("data").path("url").asText();
        return (url == null || url.isEmpty()) ? null : url;
    }

    /** 从 MinIO 下载 SQLite 文件（common.db / user.db）到本地临时文件，并校验 HTTP 200 且非空。 */
    private void downloadToFile(String fileUrl, Path target) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(fileUrl).openConnection();
        conn.setRequestMethod("GET");
        int code = conn.getResponseCode();
        assertEquals(200, code, "下载 SQLite 失败, url=" + fileUrl + ", HTTP=" + code);
        try (InputStream in = conn.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            conn.disconnect();
        }
        assertTrue(Files.size(target) > 0, "下载的 SQLite 文件为空: " + fileUrl);
    }

    private JsonNode upload(String token, Map<String, Object> payload) throws Exception {
        lastSyncUuid = UUID.randomUUID().toString();
        payload.put("syncUuid", lastSyncUuid);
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

    /** 走 MockMvc + JWT 调真实控制器 /api/v2/sync/attachment/query（≤500/片回查已传清单），返回 data 数组。 */
    private JsonNode queryAttachments(String token, List<String> uploadUuids) throws Exception {
        Map<String, Object> body = Collections.singletonMap("uploadUuids", uploadUuids);
        MvcResult result = mockMvc.perform(post("/api/v2/sync/attachment/query")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "query 请求失败: " + json);
        return json.path("data");
    }

    /** 走 MockMvc + JWT 调真实控制器 /api/v2/sync/attachment/oss/presign，批量返回 data 数组。 */
    private JsonNode presignBatch(String token, List<Map<String, Object>> items) throws Exception {
        Map<String, Object> body = Collections.singletonMap("items", items);
        MvcResult result = mockMvc.perform(post("/api/v2/sync/attachment/oss/presign")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "presign 请求失败: " + json);
        return json.path("data");
    }

    /** 走 MockMvc + JWT 调真实控制器 /api/v2/sync/attachment/oss/confirm，批量返回 data.items 数组。 */
    private JsonNode confirmBatch(String token, List<Map<String, Object>> items) throws Exception {
        Map<String, Object> body = Collections.singletonMap("items", items);
        MvcResult result = mockMvc.perform(post("/api/v2/sync/attachment/oss/confirm")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, json.path("code").asInt(-1), "confirm 请求失败: " + json);
        return json.path("data").path("items");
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

    /** 生成可解码且内容各不相同的测试 JPEG 字节（按序号填充不同背景色，避免哈希完全一致）。 */
    private byte[] jpegBytes(int seq) throws Exception {
        BufferedImage img = new BufferedImage(1280, 960, BufferedImage.TYPE_INT_RGB);
        int rgb = ((seq * 47) & 0xFF) << 16 | ((seq * 83) & 0xFF) << 8 | ((seq * 131) & 0xFF);
        for (int y = 0; y < img.getHeight(); y += 8) {
            for (int x = 0; x < img.getWidth(); x += 8) {
                img.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private Connection open(Path db) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
    }

    private int queryCount(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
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

    private void executeUpdate(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            assertEquals(1, ps.executeUpdate(), "本地 SQLite 更新应恰好命中 1 行: " + sql);
        }
    }

    private void markOfflineDeleted(Connection c, String table, String offlineUuid) throws SQLException {
        String sql = "UPDATE " + table + " SET offline_deleted = 1, is_offline_data = 1 WHERE offline_uuid = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, offlineUuid);
            assertEquals(1, ps.executeUpdate(), "本地 SQLite 标记离线删除应恰好命中 1 行: " + table + "/" + offlineUuid);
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
