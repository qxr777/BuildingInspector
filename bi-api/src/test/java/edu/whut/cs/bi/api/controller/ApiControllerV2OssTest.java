package edu.whut.cs.bi.api.controller;

import com.ruoyi.common.core.domain.AjaxResult;
import edu.whut.cs.bi.api.dto.OssConfirmRequestDto;
import edu.whut.cs.bi.api.dto.OssPresignRequestDto;
import edu.whut.cs.bi.api.service.OssV2AttachmentService;
import edu.whut.cs.bi.api.vo.OssPresignItemVo;
import edu.whut.cs.bi.biz.domain.vo.BatchUploadResultVo;
import edu.whut.cs.bi.biz.domain.vo.UploadItemResultVo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * V2 阿里云 OSS 直传控制器层契约测试（presign / confirm）。
 *
 * <p>覆盖请求级校验（空体、空 items、超批上限）与响应信封，验证越界请求不会触达
 * {@link OssV2AttachmentService}，异常被收敛为 code=500 而非抛出。
 */
@ExtendWith(MockitoExtension.class)
class ApiControllerV2OssTest {

    @InjectMocks
    private ApiControllerV2 apiControllerV2;

    @Mock
    private OssV2AttachmentService ossV2AttachmentService;

    @BeforeEach
    void setUp() {
        // @Value 字段在单测中无 Spring 注入，显式设置单批上限
        ReflectionTestUtils.setField(apiControllerV2, "maxPresignBatchSize", 50);
    }

    private OssPresignRequestDto.Item presignItem(String uuid) {
        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setFileName("crack.jpg");
        item.setContentType("image/jpeg");
        item.setFileSize(812345L);
        return item;
    }

    private OssConfirmRequestDto.Item confirmItem(String uuid, String objectKey) {
        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(objectKey);
        item.setFileName("crack.jpg");
        return item;
    }

    private OssPresignRequestDto presignRequest(OssPresignRequestDto.Item... items) {
        OssPresignRequestDto dto = new OssPresignRequestDto();
        dto.setItems(Arrays.asList(items));
        return dto;
    }

    private OssConfirmRequestDto confirmRequest(OssConfirmRequestDto.Item... items) {
        OssConfirmRequestDto dto = new OssConfirmRequestDto();
        dto.setItems(Arrays.asList(items));
        return dto;
    }

    // ==================== presign ====================

    @Test
    @DisplayName("OSS-CTL-001: presign 请求体缺失 → 500，且不触达服务层")
    void testPresign_NullBody() {
        AjaxResult result = apiControllerV2.presignOssAttachments(null);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-002: presign items 为 null → 500")
    void testPresign_NullItems() {
        AjaxResult result = apiControllerV2.presignOssAttachments(new OssPresignRequestDto());

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-003: presign items 为空数组 → 500")
    void testPresign_EmptyItems() {
        AjaxResult result = apiControllerV2.presignOssAttachments(presignRequest());

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-004: presign 超过单批上限 → 500，且不触达服务层")
    void testPresign_OverLimit() {
        ReflectionTestUtils.setField(apiControllerV2, "maxPresignBatchSize", 1);
        OssPresignRequestDto dto = presignRequest(
                presignItem("11112222333344445555666677778888"),
                presignItem("99998888777766665555444433332222"));

        AjaxResult result = apiControllerV2.presignOssAttachments(dto);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("单批申请数量超过上限"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-005: presign 恰好等于单批上限 → 放行")
    void testPresign_ExactlyAtLimit() {
        ReflectionTestUtils.setField(apiControllerV2, "maxPresignBatchSize", 2);
        OssPresignRequestDto dto = presignRequest(
                presignItem("11112222333344445555666677778888"),
                presignItem("99998888777766665555444433332222"));
        List<OssPresignItemVo> signed = Arrays.asList(
                OssPresignItemVo.presigned("11112222333344445555666677778888",
                        "v2-attachment/11112222333344445555666677778888.jpg", "http://oss/put?sig=1",
                        "http://oss/v2-attachment/11112222333344445555666677778888.jpg", 1L),
                OssPresignItemVo.failed("99998888777766665555444433332222", "OSS V2 直传未启用"));
        when(ossV2AttachmentService.presignBatch(dto.getItems())).thenReturn(signed);

        AjaxResult result = apiControllerV2.presignOssAttachments(dto);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("签发成功", result.get(AjaxResult.MSG_TAG));
        assertSame(signed, result.get(AjaxResult.DATA_TAG));
    }

    @Test
    @DisplayName("OSS-CTL-006: presign 成功 → code=0 且逐项结果原样透传")
    void testPresign_Success() {
        OssPresignRequestDto dto = presignRequest(presignItem("11112222333344445555666677778888"));
        List<OssPresignItemVo> signed = Collections.singletonList(
                OssPresignItemVo.presigned("11112222333344445555666677778888",
                        "v2-attachment/11112222333344445555666677778888.jpg", "http://oss/put?sig=1",
                        "http://oss/v2-attachment/11112222333344445555666677778888.jpg", 1735689600000L));
        when(ossV2AttachmentService.presignBatch(dto.getItems())).thenReturn(signed);

        AjaxResult result = apiControllerV2.presignOssAttachments(dto);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("签发成功", result.get(AjaxResult.MSG_TAG));
        assertSame(signed, result.get(AjaxResult.DATA_TAG));
        verify(ossV2AttachmentService, times(1)).presignBatch(dto.getItems());
    }

    @Test
    @DisplayName("OSS-CTL-007: presign 服务层抛异常 → 收敛为 code=500，不向外抛出")
    void testPresign_ServiceThrows() {
        OssPresignRequestDto dto = presignRequest(presignItem("11112222333344445555666677778888"));
        when(ossV2AttachmentService.presignBatch(anyList()))
                .thenThrow(new IllegalStateException("OSS V2 配置不完整"));

        AjaxResult result = apiControllerV2.presignOssAttachments(dto);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("OSS 预签名申请异常"));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("OSS V2 配置不完整"));
    }

    // ==================== confirm ====================

    @Test
    @DisplayName("OSS-CTL-008: confirm 请求体缺失 → 500，且不触达服务层")
    void testConfirm_NullBody() {
        AjaxResult result = apiControllerV2.confirmOssAttachments(null);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-009: confirm items 为空数组 → 500")
    void testConfirm_EmptyItems() {
        AjaxResult result = apiControllerV2.confirmOssAttachments(confirmRequest());

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("items 不能为空"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-010: confirm 超过单批上限 → 500，且不触达服务层")
    void testConfirm_OverLimit() {
        ReflectionTestUtils.setField(apiControllerV2, "maxPresignBatchSize", 1);
        OssConfirmRequestDto dto = confirmRequest(
                confirmItem("11112222333344445555666677778888", "v2-attachment/11112222333344445555666677778888.jpg"),
                confirmItem("99998888777766665555444433332222", "v2-attachment/99998888777766665555444433332222.jpg"));

        AjaxResult result = apiControllerV2.confirmOssAttachments(dto);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("单批确认数量超过上限"));
        verifyNoInteractions(ossV2AttachmentService);
    }

    @Test
    @DisplayName("OSS-CTL-011: confirm 成功 → code=0 且 BatchUploadResultVo 原样透传")
    void testConfirm_Success() {
        String uuid = "11112222333344445555666677778888";
        OssConfirmRequestDto dto = confirmRequest(confirmItem(uuid, "v2-attachment/" + uuid + ".jpg"));
        BatchUploadResultVo batch = new BatchUploadResultVo();
        batch.addItem(UploadItemResultVo.success(uuid, 288L, null, false));
        when(ossV2AttachmentService.confirmBatch(dto.getItems())).thenReturn(batch);

        AjaxResult result = apiControllerV2.confirmOssAttachments(dto);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("确认完成", result.get(AjaxResult.MSG_TAG));
        assertSame(batch, result.get(AjaxResult.DATA_TAG));
        verify(ossV2AttachmentService, times(1)).confirmBatch(dto.getItems());
    }

    @Test
    @DisplayName("OSS-CTL-012: confirm 服务层抛异常 → 收敛为 code=500")
    void testConfirm_ServiceThrows() {
        String uuid = "11112222333344445555666677778888";
        OssConfirmRequestDto dto = confirmRequest(confirmItem(uuid, "v2-attachment/" + uuid + ".jpg"));
        when(ossV2AttachmentService.confirmBatch(anyList()))
                .thenThrow(new RuntimeException("内网 endpoint 不可达"));

        AjaxResult result = apiControllerV2.confirmOssAttachments(dto);

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("OSS 直传确认异常"));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("内网 endpoint 不可达"));
    }
}
