package edu.whut.cs.bi.api.service;

import com.aliyun.oss.OSS;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.ObjectMetadata;
import edu.whut.cs.bi.api.dto.OssConfirmRequestDto;
import edu.whut.cs.bi.api.dto.OssPresignRequestDto;
import edu.whut.cs.bi.api.vo.OssPresignItemVo;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.domain.FileUploadRegistry;
import edu.whut.cs.bi.biz.domain.vo.BatchUploadResultVo;
import edu.whut.cs.bi.biz.domain.vo.UploadItemResultVo;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.mapper.FileUploadRegistryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OssV2AttachmentServiceTest {

    @InjectMocks
    private OssV2AttachmentService service;

    @Mock
    private FileUploadRegistryMapper registryMapper;

    @Mock
    private FileMapMapper fileMapMapper;

    @Mock
    private OSS mockPublicOss;

    @Mock
    private OSS mockBackendOss;

    private OssV2AttachmentService spyService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "endpoint", "http://localhost:9001");
        ReflectionTestUtils.setField(service, "internalEndpoint", "http://localhost:9001");
        ReflectionTestUtils.setField(service, "useInternalEndpoint", true);
        ReflectionTestUtils.setField(service, "bucketName", "test-bucket");
        ReflectionTestUtils.setField(service, "objectPrefix", "v2-attachment/");
        ReflectionTestUtils.setField(service, "publicUrlPrefix", "http://localhost:9001/test-bucket");
        ReflectionTestUtils.setField(service, "presignExpireSeconds", 900L);
        ReflectionTestUtils.setField(service, "maxFileBytes", 20971520L);
        spyService = spy(service);
    }

    @Test
    void testPresignBatch_IdempotentExistsAndNewAndInvalidAndDuplicate() throws Exception {
        String existingUuid = "4f8a5d2c9b7e4f1a8c3d6e5b0a2947d1";
        String newUuid = "9c2b1e0a7d4f41b2a8c3d6e5b0a2947d";

        FileUploadRegistry reg = new FileUploadRegistry();
        reg.setUploadUuid(existingUuid);
        reg.setFileMapId(100L);
        reg.setThumbFileMapId(null);

        FileMap existingMap = new FileMap();
        existingMap.setId(100);
        existingMap.setNewName("oss://v2-attachment/" + existingUuid + ".jpg");

        when(registryMapper.selectByUploadUuid(existingUuid)).thenReturn(reg);
        when(fileMapMapper.selectFileMapById(100L)).thenReturn(existingMap);
        when(registryMapper.selectByUploadUuid(newUuid)).thenReturn(null);
        doReturn(mockPublicOss).when(spyService).getPublicOssClient();
        when(mockPublicOss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class)))
                .thenReturn(new URL("http://localhost:9001/test-bucket/v2-attachment/" + newUuid + ".jpg?sig=1"));

        OssPresignRequestDto.Item i1 = new OssPresignRequestDto.Item();
        i1.setUploadUuid(existingUuid);
        i1.setFileName("a.jpg");

        OssPresignRequestDto.Item i2 = new OssPresignRequestDto.Item();
        i2.setUploadUuid(newUuid);
        i2.setFileName("b.jpg");
        i2.setContentType("image/jpeg");

        OssPresignRequestDto.Item i3 = new OssPresignRequestDto.Item();
        i3.setUploadUuid(newUuid); // duplicate
        i3.setFileName("b2.jpg");

        OssPresignRequestDto.Item i4 = new OssPresignRequestDto.Item();
        i4.setUploadUuid("bad-uuid");
        i4.setFileName("c.jpg");

        List<OssPresignItemVo> results = spyService.presignBatch(Arrays.asList(i1, i2, i3, i4));

        assertEquals(4, results.size());
        assertEquals(OssPresignItemVo.STATUS_EXISTS, results.get(0).getStatus());
        assertEquals(100L, results.get(0).getMinioId());
        assertTrue(results.get(0).getPublicUrl().contains(existingUuid + ".jpg"));

        assertEquals(OssPresignItemVo.STATUS_PRESIGNED, results.get(1).getStatus());
        assertEquals("v2-attachment/" + newUuid + ".jpg", results.get(1).getObjectKey());
        assertNotNull(results.get(1).getUploadUrl());

        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(2).getStatus());
        assertTrue(results.get(2).getError().contains("重复"));

        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(3).getStatus());
        assertTrue(results.get(3).getError().contains("非法"));
    }

    @Test
    void testConfirmBatch_HappyPathWritesOssPrefix() {
        String uuid = "11112222333344445555666677778888";
        String key = "v2-attachment/" + uuid + ".jpg";

        ObjectMetadata meta = mock(ObjectMetadata.class);
        when(meta.getContentLength()).thenReturn(204800L);
        when(meta.getContentType()).thenReturn("image/jpeg");

        doReturn(mockBackendOss).when(spyService).getBackendOssClient();
        when(mockBackendOss.doesObjectExist("test-bucket", key)).thenReturn(true);
        when(mockBackendOss.getObjectMetadata("test-bucket", key)).thenReturn(meta);
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);
        when(fileMapMapper.insertFileMap(any(FileMap.class))).thenAnswer(inv -> {
            FileMap fm = inv.getArgument(0);
            fm.setId(555);
            return 1;
        });

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(key);
        item.setFileName("crack.jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));
        assertEquals(1, batch.getSuccessCount());
        assertEquals(0, batch.getFailureCount());
        UploadItemResultVo out = batch.getItems().get(0);
        assertEquals(UploadItemResultVo.STATUS_SUCCESS, out.getStatus());
        assertEquals(555L, out.getMinioId());
        assertNull(out.getThumbMinioId());

        ArgumentCaptor<FileMap> fmCap = ArgumentCaptor.forClass(FileMap.class);
        verify(fileMapMapper).insertFileMap(fmCap.capture());
        assertEquals("oss://" + key, fmCap.getValue().getNewName());
        assertEquals("jpg", fmCap.getValue().getFileType());
    }

    @Test
    void testConfirmBatch_RejectsPathTraversalAndMismatchedUuid() {
        String uuid = "aaaa2222333344445555666677778888";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);

        OssConfirmRequestDto.Item badKey = new OssConfirmRequestDto.Item();
        badKey.setUploadUuid(uuid);
        badKey.setObjectKey("v2-attachment/../secret.jpg");
        badKey.setFileName("secret.jpg");

        OssConfirmRequestDto.Item wrongOwner = new OssConfirmRequestDto.Item();
        wrongOwner.setUploadUuid("cccc2222333344445555666677778888");
        wrongOwner.setObjectKey("v2-attachment/" + uuid + ".jpg");
        wrongOwner.setFileName("other.jpg");

        when(registryMapper.selectByUploadUuid("cccc2222333344445555666677778888")).thenReturn(null);

        BatchUploadResultVo batch = spyService.confirmBatch(Arrays.asList(badKey, wrongOwner));
        assertEquals(2, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("不合法"));
        assertTrue(batch.getItems().get(1).getError().contains("不匹配"));
    }

    @Test
    void testConfirmBatch_DuplicateKeyCompensatesAndReturnsWinner() {
        String uuid = "bbbb2222333344445555666677778888";
        String key = "v2-attachment/" + uuid + ".jpg";

        ObjectMetadata meta = mock(ObjectMetadata.class);
        when(meta.getContentLength()).thenReturn(1024L);
        when(meta.getContentType()).thenReturn("image/jpeg");

        doReturn(mockBackendOss).when(spyService).getBackendOssClient();
        when(mockBackendOss.doesObjectExist("test-bucket", key)).thenReturn(true);
        when(mockBackendOss.getObjectMetadata("test-bucket", key)).thenReturn(meta);

        FileUploadRegistry winner = new FileUploadRegistry();
        winner.setUploadUuid(uuid);
        winner.setFileMapId(777L);
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null, winner);
        when(fileMapMapper.insertFileMap(any(FileMap.class))).thenAnswer(inv -> {
            FileMap fm = inv.getArgument(0);
            fm.setId(888);
            return 1;
        });
        when(registryMapper.insertFileUploadRegistry(any(FileUploadRegistry.class)))
                .thenThrow(new DuplicateKeyException("dup"));

        FileMap winnerMap = new FileMap();
        winnerMap.setId(777);
        when(fileMapMapper.selectFileMapById(777L)).thenReturn(winnerMap);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(key);
        item.setFileName("dup.jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));
        assertEquals(1, batch.getExistsCount());
        assertEquals(777L, batch.getItems().get(0).getMinioId());
        verify(fileMapMapper).deleteFileMapById(eq(888L));
    }

    // ==================== 补齐分支：presign ====================

    @Test
    void testPresignBatch_NullAndEmptyItems_ReturnEmpty() {
        assertTrue(spyService.presignBatch(null).isEmpty());
        assertTrue(spyService.presignBatch(Collections.emptyList()).isEmpty());
    }

    @Test
    void testPresignBatch_NullItem_FailedWithoutTouchingRegistry() {
        List<OssPresignItemVo> results = spyService.presignBatch(Collections.singletonList(null));

        assertEquals(1, results.size());
        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(0).getStatus());
        assertTrue(results.get(0).getError().contains("请求项不能为空"));
    }

    @Test
    void testPresignBatch_Disabled_FailedForUnregisteredUuid() {
        // 注意：spy() 会复制字段，必须改 spy 实例而非原 service
        ReflectionTestUtils.setField(spyService, "enabled", false);
        String uuid = "11112222333344445555666677778888";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);

        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setFileName("a.jpg");

        List<OssPresignItemVo> results = spyService.presignBatch(Collections.singletonList(item));

        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(0).getStatus());
        assertTrue(results.get(0).getError().contains("OSS V2 直传未启用"));
        assertNull(results.get(0).getUploadUrl());
    }

    @Test
    void testPresignBatch_FileSizeOverLimit_FailedBeforeSigning() {
        String uuid = "11112222333344445555666677778888";

        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setFileName("huge.jpg");
        item.setFileSize(20971521L); // 20MB + 1

        List<OssPresignItemVo> results = spyService.presignBatch(Collections.singletonList(item));

        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(0).getStatus());
        assertTrue(results.get(0).getError().contains("超出单文件大小限制"));
    }

    @Test
    void testPresignBatch_RegistryHitButFileMapMissing_HardFailed() {
        String uuid = "11112222333344445555666677778888";
        FileUploadRegistry reg = new FileUploadRegistry();
        reg.setUploadUuid(uuid);
        reg.setFileMapId(404L);
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(reg);
        when(fileMapMapper.selectFileMapById(404L)).thenReturn(null);

        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setFileName("a.jpg");

        List<OssPresignItemVo> results = spyService.presignBatch(Collections.singletonList(item));

        assertEquals(OssPresignItemVo.STATUS_FAILED, results.get(0).getStatus());
        assertTrue(results.get(0).getError().contains("登记状态不一致"));
        assertNull(results.get(0).getMinioId());
    }

    @Test
    void testPresignBatch_NormalizesUuidAndSignsExpectedObjectKey() throws Exception {
        // 带横线 + 大写：服务端必须归一化为 32 位小写 hex 后再生成 objectKey
        String rawUuid = "4F8A5D2C-9B7E-4F1A-8C3D-6E5B0A2947D1";
        String normalized = "4f8a5d2c9b7e4f1a8c3d6e5b0a2947d1";

        when(registryMapper.selectByUploadUuid(normalized)).thenReturn(null);
        doReturn(mockPublicOss).when(spyService).getPublicOssClient();
        when(mockPublicOss.generatePresignedUrl(any(GeneratePresignedUrlRequest.class)))
                .thenReturn(new URL("http://localhost:9001/test-bucket/v2-attachment/" + normalized + ".jpg?sig=1"));

        OssPresignRequestDto.Item item = new OssPresignRequestDto.Item();
        item.setUploadUuid(rawUuid);
        item.setFileName("现场照片.JPG");
        item.setContentType("image/jpeg");

        List<OssPresignItemVo> results = spyService.presignBatch(Collections.singletonList(item));

        assertEquals(1, results.size());
        assertEquals(OssPresignItemVo.STATUS_PRESIGNED, results.get(0).getStatus());
        assertEquals(normalized, results.get(0).getUploadUuid());
        assertEquals("v2-attachment/" + normalized + ".jpg", results.get(0).getObjectKey());
        assertEquals("http://localhost:9001/test-bucket/v2-attachment/" + normalized + ".jpg",
                results.get(0).getPublicUrl());
        assertNotNull(results.get(0).getExpiresAt());

        ArgumentCaptor<GeneratePresignedUrlRequest> reqCap =
                ArgumentCaptor.forClass(GeneratePresignedUrlRequest.class);
        verify(mockPublicOss).generatePresignedUrl(reqCap.capture());
        assertEquals("test-bucket", reqCap.getValue().getBucketName());
        assertEquals("v2-attachment/" + normalized + ".jpg", reqCap.getValue().getKey());
        assertNotNull(reqCap.getValue().getExpiration());
    }

    // ==================== 补齐分支：confirm ====================

    @Test
    void testConfirmBatch_NullAndEmptyItems_ReturnEmptyBatch() {
        assertEquals(0, spyService.confirmBatch(null).getTotal());
        assertEquals(0, spyService.confirmBatch(Collections.emptyList()).getTotal());
    }

    @Test
    void testConfirmBatch_NullItem_Failed() {
        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(null));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("请求项不能为空"));
    }

    @Test
    void testConfirmBatch_DuplicateUuidInBatch_SecondRejected() {
        ReflectionTestUtils.setField(spyService, "enabled", false);
        String uuid = "11112222333344445555666677778888";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);

        OssConfirmRequestDto.Item first = new OssConfirmRequestDto.Item();
        first.setUploadUuid(uuid);
        first.setObjectKey("v2-attachment/" + uuid + ".jpg");
        OssConfirmRequestDto.Item second = new OssConfirmRequestDto.Item();
        second.setUploadUuid(uuid);
        second.setObjectKey("v2-attachment/" + uuid + ".jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Arrays.asList(first, second));

        assertEquals(2, batch.getFailureCount());
        assertTrue(batch.getItems().get(1).getError().contains("批内 uploadUuid 重复"));
    }

    @Test
    void testConfirmBatch_Disabled_Failed() {
        ReflectionTestUtils.setField(spyService, "enabled", false);
        String uuid = "11112222333344445555666677778888";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey("v2-attachment/" + uuid + ".jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("OSS V2 直传未启用"));
    }

    @Test
    void testConfirmBatch_ObjectNotExist_Failed() {
        String uuid = "11112222333344445555666677778888";
        String key = "v2-attachment/" + uuid + ".jpg";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);
        doReturn(mockBackendOss).when(spyService).getBackendOssClient();
        when(mockBackendOss.doesObjectExist("test-bucket", key)).thenReturn(false);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(key);

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("未找到该对象"));
    }

    @Test
    void testConfirmBatch_EmptyObject_Failed() {
        String uuid = "11112222333344445555666677778888";
        String key = "v2-attachment/" + uuid + ".jpg";
        ObjectMetadata meta = mock(ObjectMetadata.class);
        when(meta.getContentLength()).thenReturn(0L);

        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);
        doReturn(mockBackendOss).when(spyService).getBackendOssClient();
        when(mockBackendOss.doesObjectExist("test-bucket", key)).thenReturn(true);
        when(mockBackendOss.getObjectMetadata("test-bucket", key)).thenReturn(meta);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(key);

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("OSS 对象为空"));
    }

    @Test
    void testConfirmBatch_ActualSizeOverLimit_Failed() {
        String uuid = "11112222333344445555666677778888";
        String key = "v2-attachment/" + uuid + ".jpg";
        ObjectMetadata meta = mock(ObjectMetadata.class);
        // 以 OSS 元数据为准：声明 1KB 也会被实际 21MB 拦下
        when(meta.getContentLength()).thenReturn(22020096L);

        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);
        doReturn(mockBackendOss).when(spyService).getBackendOssClient();
        when(mockBackendOss.doesObjectExist("test-bucket", key)).thenReturn(true);
        when(mockBackendOss.getObjectMetadata("test-bucket", key)).thenReturn(meta);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey(key);
        item.setFileSize(1024L);

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("超出单文件大小限制"));
    }

    @Test
    void testConfirmBatch_ObjectKeyOutsidePrefix_Failed() {
        String uuid = "11112222333344445555666677778888";
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(null);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey("bridge-upload/1956_2026.zip"); // V1 私有桶目录，禁止跨目录登记

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("不在允许的 V2 附件目录内"));
    }

    @Test
    void testConfirmBatch_RegistryHitButFileMapMissing_HardFailed() {
        String uuid = "11112222333344445555666677778888";
        FileUploadRegistry reg = new FileUploadRegistry();
        reg.setUploadUuid(uuid);
        reg.setFileMapId(404L);
        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(reg);
        when(fileMapMapper.selectFileMapById(404L)).thenReturn(null);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey("v2-attachment/" + uuid + ".jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getFailureCount());
        assertTrue(batch.getItems().get(0).getError().contains("登记状态不一致"));
    }

    @Test
    void testConfirmBatch_AlreadyRegistered_ReturnsExistsWithoutTouchingOss() {
        String uuid = "11112222333344445555666677778888";
        FileUploadRegistry reg = new FileUploadRegistry();
        reg.setUploadUuid(uuid);
        reg.setFileMapId(288L);
        reg.setThumbFileMapId(null);
        FileMap existing = new FileMap();
        existing.setId(288);
        existing.setNewName("oss://v2-attachment/" + uuid + ".jpg");

        when(registryMapper.selectByUploadUuid(uuid)).thenReturn(reg);
        when(fileMapMapper.selectFileMapById(288L)).thenReturn(existing);

        OssConfirmRequestDto.Item item = new OssConfirmRequestDto.Item();
        item.setUploadUuid(uuid);
        item.setObjectKey("v2-attachment/" + uuid + ".jpg");

        BatchUploadResultVo batch = spyService.confirmBatch(Collections.singletonList(item));

        assertEquals(1, batch.getExistsCount());
        assertEquals(0, batch.getFailureCount());
        assertEquals(UploadItemResultVo.STATUS_EXISTS, batch.getItems().get(0).getStatus());
        assertEquals(288L, batch.getItems().get(0).getMinioId());
        // 幂等命中不得再访问 OSS，也不得新增登记行
        verify(mockBackendOss, times(0)).doesObjectExist(any(String.class), any(String.class));
        verify(registryMapper, times(0)).insertFileUploadRegistry(any(FileUploadRegistry.class));
    }
}
