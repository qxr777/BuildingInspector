package edu.whut.cs.bi.api.controller;

import com.ruoyi.RuoYiApplication;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.domain.entity.SysUser;
import edu.whut.cs.bi.api.dto.OssConfirmRequestDto;
import edu.whut.cs.bi.api.dto.OssPresignRequestDto;
import edu.whut.cs.bi.api.vo.OssPresignItemVo;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.domain.FileUploadRegistry;
import edu.whut.cs.bi.biz.domain.vo.BatchUploadResultVo;
import edu.whut.cs.bi.biz.domain.vo.UploadItemResultVo;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.mapper.FileUploadRegistryMapper;
import edu.whut.cs.bi.biz.service.IFileMapService;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2 阿里云 OSS 直传 E2E（OSS-001~007）：presign → 真实 PUT 阿里云 → confirm → bi_file_map/registry 落库。
 *
 * <p>与 {@code BatchAttachmentUploadE2ETest}（存量 MinIO 通道）互补，本类验证 v2.4 唯一在役的
 * 附件上传路径：预签名签名可用性、Content-Type 签名约束、对象归属校验、幂等重放、
 * {@code oss://} 前缀写入与读流路由。</p>
 *
 * <p><b>运行前置</b>：需 docker MySQL 3307(bi_test) + 真实阿里云 OSS 公共读桶，并注入
 * {@code OSS_ACCESS_KEY_ID} / {@code OSS_ACCESS_KEY_SECRET} / {@code OSS_V2_ATTACHMENT_BUCKET}；
 * 缺失任一项时本类全部用例按 {@code Assumptions} 跳过（不产生假绿）。</p>
 *
 * <p>注意：{@code @Transactional} 只回滚 MySQL，<b>OSS 对象会真实保留</b>（与既有 E2E 一致），
 * 清理需依赖 §11.3 孤儿对账或 OSS 生命周期规则。</p>
 */
@SpringBootTest(classes = RuoYiApplication.class)
@Tag("E2E")
@Transactional
public class OssV2AttachmentE2ETest {

    private static final String CONTENT_TYPE = "image/jpeg";
    /** 固定字节即可：OSS 不校验内容，confirm 只校验对象存在与大小 */
    private static final byte[] PAYLOAD = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08};

    @Autowired
    private ApiControllerV2 controller;
    @Autowired
    private FileMapMapper fileMapMapper;
    @Autowired
    private FileUploadRegistryMapper registryMapper;
    @Autowired
    private IFileMapService fileMapService;

    /** 把部署环境变量桥接为 Spring 属性，避免把密钥写进仓库 */
    @DynamicPropertySource
    static void ossProperties(DynamicPropertyRegistry registry) {
        registry.add("oss.v2-attachment.enabled", () -> "true");
        registry.add("oss.v2-attachment.access-key-id", () -> env("OSS_ACCESS_KEY_ID"));
        registry.add("oss.v2-attachment.access-key-secret", () -> env("OSS_ACCESS_KEY_SECRET"));
        registry.add("oss.v2-attachment.bucket-name", () -> env("OSS_V2_ATTACHMENT_BUCKET"));
        // 默认走公网 endpoint：内网 endpoint 仅在同地域阿里云 ECS 内可用，
        // 本机/CI 跑测试时 confirm 校验与 oss:// 读流都会失败。需内网时设 OSS_V2_USE_INTERNAL=true。
        registry.add("oss.v2-attachment.use-internal-endpoint", () -> envOrDefault("OSS_V2_USE_INTERNAL", "false"));
        // 连远程库跑 E2E 时禁止触发 Quartz 定时任务，避免对共享库产生副作用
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

    @BeforeEach
    void bindSubject() {
        bindShiroSubject();
    }

    /**
     * 仅需要真实阿里云直传的用例调用：缺凭证/桶配置时跳过，避免假绿。
     * 控制器层纯校验用例（E2E-OSS-008）不依赖凭证，可独立执行。
     */
    private void assumeOssReady() {
        Assumptions.assumeTrue(!env("OSS_ACCESS_KEY_ID").isEmpty(),
                "未注入 OSS_ACCESS_KEY_ID，跳过 OSS 直传 E2E");
        Assumptions.assumeTrue(!env("OSS_ACCESS_KEY_SECRET").isEmpty(),
                "未注入 OSS_ACCESS_KEY_SECRET，跳过 OSS 直传 E2E");
        Assumptions.assumeTrue(!env("OSS_V2_ATTACHMENT_BUCKET").isEmpty(),
                "未注入 OSS_V2_ATTACHMENT_BUCKET（须为独立公共读桶），跳过 OSS 直传 E2E");
    }

    @AfterEach
    void unbindShiroSubject() {
        ThreadContext.unbindSubject();
    }

    /** confirm 内部会调 ShiroUtils.getLoginName()/getUserId()，测试线程绑定最小 Subject */
    private void bindShiroSubject() {
        SysUser user = new SysUser();
        user.setLoginName("e2e-oss");
        Subject subject = mock(Subject.class);
        when(subject.getPrincipal()).thenReturn(user);
        ThreadContext.bind(subject);
    }

    private static String freshUuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private OssPresignRequestDto.Item presignItem(String uuid, String fileName) {
        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setFileName(fileName);
        item.setContentType(CONTENT_TYPE);
        item.setFileSize((long) PAYLOAD.length);
        return item;
    }

    private OssConfirmRequestDto.Item confirmItem(String uuid, String objectKey) {
        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(objectKey);
        item.setFileName("e2e-oss.jpg");
        item.setContentType(CONTENT_TYPE);
        return item;
    }

    @SuppressWarnings("unchecked")
    private List<OssPresignItemVo> presign(OssPresignRequestDto.Item... items) {
        OssPresignRequestDto dto = new OssPresignRequestDto();
        dto.setItems(Arrays.asList(items));
        AjaxResult result = controller.presignOssAttachments(dto);
        assertEquals(0, result.get(AjaxResult.CODE_TAG), "presign 应成功: " + result.get(AjaxResult.MSG_TAG));
        return (List<OssPresignItemVo>) result.get(AjaxResult.DATA_TAG);
    }

    private BatchUploadResultVo confirm(OssConfirmRequestDto.Item... items) {
        OssConfirmRequestDto dto = new OssConfirmRequestDto();
        dto.setItems(Arrays.asList(items));
        AjaxResult result = controller.confirmOssAttachments(dto);
        assertEquals(0, result.get(AjaxResult.CODE_TAG), "confirm 应返回信封成功: " + result.get(AjaxResult.MSG_TAG));
        return (BatchUploadResultVo) result.get(AjaxResult.DATA_TAG);
    }

    /** 真实直传：Content-Type 必须与 presign 申请完全一致，否则 OSS 签名校验 403 */
    private int putToOss(String uploadUrl, String contentType) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
        conn.setRequestMethod("PUT");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(PAYLOAD.length);
        if (contentType != null) {
            conn.setRequestProperty("Content-Type", contentType);
        }
        try (OutputStream os = conn.getOutputStream()) {
            os.write(PAYLOAD);
        }
        int code = conn.getResponseCode();
        drain(conn);
        conn.disconnect();
        return code;
    }

    private void drain(HttpURLConnection conn) {
        try (InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in != null) {
                byte[] buf = new byte[1024];
                while (in.read(buf) > 0) {
                    // 丢弃响应体
                }
            }
        } catch (Exception ignored) {
            // 响应体读取失败不影响状态码断言
        }
    }

    @Test
    @DisplayName("E2E-OSS-001: presign → 真实 PUT → confirm，落 oss:// 记录且可读回原字节")
    void testPresignPutConfirm_FullChain() throws Exception {
        assumeOssReady();
        String uuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);
        assertEquals(OssPresignItemVo.STATUS_PRESIGNED, signed.getStatus());
        assertNotNull(signed.getUploadUrl(), "应返回预签名 PUT URL");
        assertEquals("v2-attachment/" + uuid + ".jpg", signed.getObjectKey());
        assertNotNull(signed.getPublicUrl());

        assertEquals(200, putToOss(signed.getUploadUrl(), CONTENT_TYPE), "预签名 URL 直传应返回 200");

        BatchUploadResultVo batch = confirm(confirmItem(uuid, signed.getObjectKey()));
        assertEquals(1, batch.getSuccessCount());
        UploadItemResultVo item = batch.getItems().get(0);
        assertEquals(UploadItemResultVo.STATUS_SUCCESS, item.getStatus());
        assertNotNull(item.getMinioId());
        assertNull(item.getThumbMinioId(), "OSS 直传不生成服务端缩略图");

        FileMap fm = fileMapMapper.selectFileMapById(item.getMinioId());
        assertNotNull(fm);
        assertEquals("oss://" + signed.getObjectKey(), fm.getNewName(), "必须以 oss:// 前缀区分存储");
        assertEquals("jpg", fm.getFileType());

        FileUploadRegistry reg = registryMapper.selectByUploadUuid(uuid);
        assertNotNull(reg, "应写入 bi_file_upload_registry");
        assertEquals(item.getMinioId(), reg.getFileMapId());

        // oss:// 读流路由：经 FileMapServiceImpl 内网 endpoint 读回，字节必须一致
        byte[] downloaded = fileMapService.handleFileDownload(item.getMinioId());
        assertArrayEquals(PAYLOAD, downloaded, "oss:// 记录应能读回原始字节");
    }

    @Test
    @DisplayName("E2E-OSS-002: 同 uploadUuid 再次 presign 命中幂等，返回既有 minioId 且不再需要直传")
    void testPresign_IdempotentHit() throws Exception {
        assumeOssReady();
        String uuid = freshUuid();
        OssPresignItemVo first = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);
        assertEquals(200, putToOss(first.getUploadUrl(), CONTENT_TYPE));
        Long minioId = confirm(confirmItem(uuid, first.getObjectKey())).getItems().get(0).getMinioId();

        OssPresignItemVo second = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);

        assertEquals(OssPresignItemVo.STATUS_EXISTS, second.getStatus());
        assertEquals(minioId, second.getMinioId(), "幂等命中必须返回既有 minioId 供 App 回填");
        assertNull(second.getUploadUrl(), "幂等命中不应再签发直传 URL");
        assertNotNull(second.getPublicUrl());
    }

    @Test
    @DisplayName("E2E-OSS-003: 同 uploadUuid 再次 confirm 命中幂等，不新增 bi_file_map 行")
    void testConfirm_IdempotentHit() throws Exception {
        assumeOssReady();
        String uuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);
        assertEquals(200, putToOss(signed.getUploadUrl(), CONTENT_TYPE));
        Long minioId = confirm(confirmItem(uuid, signed.getObjectKey())).getItems().get(0).getMinioId();

        BatchUploadResultVo replay = confirm(confirmItem(uuid, signed.getObjectKey()));

        assertEquals(1, replay.getExistsCount());
        assertEquals(0, replay.getFailureCount());
        assertEquals(minioId, replay.getItems().get(0).getMinioId());
        FileUploadRegistry reg = registryMapper.selectByUploadUuid(uuid);
        assertNotNull(reg, "登记表应仍存在");
        assertEquals(minioId, reg.getFileMapId(), "幂等重放不得改写登记指向的 file_map");
    }

    @Test
    @DisplayName("E2E-OSS-004: objectKey 与 uploadUuid 不匹配时拒绝登记（防跨附件冒用对象）")
    void testConfirm_ObjectKeyOwnedByAnotherUuid_Rejected() throws Exception {
        assumeOssReady();
        String ownerUuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(ownerUuid, "e2e-oss.jpg")).get(0);
        assertEquals(200, putToOss(signed.getUploadUrl(), CONTENT_TYPE));
        confirm(confirmItem(ownerUuid, signed.getObjectKey()));

        String thiefUuid = freshUuid();
        BatchUploadResultVo batch = confirm(confirmItem(thiefUuid, signed.getObjectKey()));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("不匹配"),
                "应拒绝冒用他人 objectKey: " + batch.getItems().get(0).getError());
        assertNull(registryMapper.selectByUploadUuid(thiefUuid), "不得为冒用者写登记表");
    }

    @Test
    @DisplayName("E2E-OSS-005: 未完成直传就 confirm 时报对象不存在")
    void testConfirm_BeforePut_ObjectNotFound() {
        assumeOssReady();
        String uuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);
        assertEquals(OssPresignItemVo.STATUS_PRESIGNED, signed.getStatus());

        BatchUploadResultVo batch = confirm(confirmItem(uuid, signed.getObjectKey()));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("未找到该对象"),
                "应提示先完成直传: " + batch.getItems().get(0).getError());
    }

    @Test
    @DisplayName("E2E-OSS-006: 直传时 Content-Type 与 presign 申请不一致将被 OSS 签名拒绝")
    void testPut_ContentTypeMismatch_RejectedBySignature() throws Exception {
        assumeOssReady();
        String uuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(uuid, "e2e-oss.jpg")).get(0);

        int code = putToOss(signed.getUploadUrl(), "application/octet-stream");

        assertTrue(code == 403 || code == 400,
                "Content-Type 与签名不一致应被拒绝，实际状态码: " + code);
        // 后果：对象未落 OSS，后续 confirm 必须报对象不存在
        BatchUploadResultVo batch = confirm(confirmItem(uuid, signed.getObjectKey()));
        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("未找到该对象"));
    }

    @Test
    @DisplayName("E2E-OSS-007: 单批混合合法项与非法项，逐项容错且合法项正常落库")
    void testConfirm_MixedBatch_PartialFailure() throws Exception {
        assumeOssReady();
        String okUuid = freshUuid();
        OssPresignItemVo signed = presign(presignItem(okUuid, "e2e-oss.jpg")).get(0);
        assertEquals(200, putToOss(signed.getUploadUrl(), CONTENT_TYPE));

        BatchUploadResultVo batch = confirm(
                confirmItem(okUuid, signed.getObjectKey()),
                confirmItem("not-a-uuid", "v2-attachment/not-a-uuid.jpg"),
                confirmItem(freshUuid(), "v2-attachment/../secret.jpg"));

        assertEquals(1, batch.getSuccessCount());
        assertEquals(2, batch.getFailureCount());
        assertEquals(UploadItemResultVo.STATUS_SUCCESS, batch.getItems().get(0).getStatus());
        assertTrue(batch.getItems().get(1).getError().contains("非法"));
        assertTrue(batch.getItems().get(2).getError().contains("不合法"));
    }

    @Test
    @DisplayName("E2E-OSS-008: 空 items 与超批上限在控制器层直接拒绝，不触达 OSS")
    void testControllerLevelValidation() {
        OssConfirmRequestDto empty = new OssConfirmRequestDto();
        empty.setItems(Collections.emptyList());
        AjaxResult emptyResult = controller.confirmOssAttachments(empty);
        assertEquals(500, emptyResult.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(emptyResult.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));

        OssPresignRequestDto tooMany = new OssPresignRequestDto();
        OssPresignRequestDto.Item[] items = new OssPresignRequestDto.Item[51];
        for (int i = 0; i < items.length; i++) {
            items[i] = presignItem(freshUuid(), "e2e-oss.jpg");
        }
        tooMany.setItems(Arrays.asList(items));
        AjaxResult overResult = controller.presignOssAttachments(tooMany);
        assertEquals(500, overResult.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(overResult.get(AjaxResult.MSG_TAG)).contains("超过上限"));
    }
}
