package edu.whut.cs.bi.biz.service.impl;

import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.DiseaseDetail;
import edu.whut.cs.bi.biz.domain.Element;
import edu.whut.cs.bi.biz.domain.vo.SyncResultVo;
import edu.whut.cs.bi.biz.mapper.AssessAbsentMarkMapper;
import edu.whut.cs.bi.biz.mapper.AssessManualInputMapper;
import edu.whut.cs.bi.biz.mapper.AssessSingleControlMarkMapper;
import edu.whut.cs.bi.biz.mapper.AttachmentMapper;
import edu.whut.cs.bi.biz.mapper.BiObjectMapper;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.ComponentMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseDetailMapper;
import edu.whut.cs.bi.biz.mapper.DiseaseMapper;
import edu.whut.cs.bi.biz.mapper.ElementMapper;
import edu.whut.cs.bi.biz.mapper.IdMappingMapper;
import edu.whut.cs.bi.biz.mapper.SpanElementPartMapper;
import edu.whut.cs.bi.biz.mapper.SyncLogMapper;
import edu.whut.cs.bi.biz.service.std.evaluation.AssessInputRowValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SyncUploadServiceImpl 核心门禁单测：
 * 1. processBiObjects 5 轮收敛失败必须计入 syncErrors/failureCount（防静默丢节点）
 * 2. processBiObjects 新增非 ROOT 节点禁止空/"0" parentUuid
 * 3. processElements / processDiseaseDetails 非空外键反查失败必须阻断落库
 */
@ExtendWith(MockitoExtension.class)
class SyncUploadServiceImplTest {

    @InjectMocks
    private SyncUploadServiceImpl syncUploadService;

    @Mock
    private BuildingMapper buildingMapper;
    @Mock
    private BiObjectMapper biObjectMapper;
    @Mock
    private ComponentMapper componentMapper;
    @Mock
    private DiseaseMapper diseaseMapper;
    @Mock
    private DiseaseDetailMapper diseaseDetailMapper;
    @Mock
    private AttachmentMapper attachmentMapper;
    @Mock
    private IdMappingMapper idMappingMapper;
    @Mock
    private SyncLogMapper syncLogMapper;
    @Mock
    private ElementMapper elementMapper;
    @Mock
    private SpanElementPartMapper spanElementPartMapper;
    @Mock
    private AssessManualInputMapper assessManualInputMapper;
    @Mock
    private AssessAbsentMarkMapper assessAbsentMarkMapper;
    @Mock
    private AssessSingleControlMarkMapper assessSingleControlMarkMapper;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(syncUploadService, "assessInputRowValidator", new AssessInputRowValidator());
    }

    @Test
    void biObject_unconvergedParentUuid_addsErrorNoInsert() {
        BiObject node = new BiObject();
        node.setOfflineUuid("obj-orphan-1");
        node.setParentUuid("parent-missing-1");
        node.setNodeType("SPAN");
        node.setName("第1跨");

        when(biObjectMapper.selectByOfflineUuid("parent-missing-1")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("objects", Collections.singletonList(node)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals(1, result.getErrors().size());
        assertEquals("BiObject", result.getErrors().get(0).getEntityType());
        assertEquals("obj-orphan-1", result.getErrors().get(0).getOfflineUuid());
        assertTrue(result.getErrors().get(0).getMessage().contains("5 轮收敛失败"));
        verify(biObjectMapper, never()).insertBiObject(any());
    }

    @Test
    void biObject_newNonRootWithZeroParentUuid_rejected() {
        BiObject node = new BiObject();
        node.setOfflineUuid("obj-zero-parent");
        node.setParentUuid("0");
        node.setNodeType("UNIT");
        node.setName("孤儿单元");

        when(biObjectMapper.selectByOfflineUuid("obj-zero-parent")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("objects", Collections.singletonList(node)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("BiObject", result.getErrors().get(0).getEntityType());
        assertTrue(result.getErrors().get(0).getMessage().contains("parentUuid"));
        verify(biObjectMapper, never()).insertBiObject(any());
    }

    @Test
    void biObject_newRootWithEmptyParentUuid_allowed() {
        BiObject root = new BiObject();
        root.setOfflineUuid("obj-root-1");
        root.setParentUuid("");
        root.setNodeType("ROOT");
        root.setName("全桥根");

        when(biObjectMapper.selectByOfflineUuid("obj-root-1")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("objects", Collections.singletonList(root)));

        assertEquals(1, result.getSuccessCount());
        assertEquals(0, result.getFailureCount());
        verify(biObjectMapper).insertBiObject(any(BiObject.class));
    }

    @Test
    void element_unresolvedObjectUuid_addsErrorNoInsert() {
        Element elem = new Element();
        elem.setOfflineUuid("elem-1");
        elem.setObjectUuid("part-missing");
        elem.setName("主梁1");

        when(elementMapper.selectByOfflineUuid("elem-1")).thenReturn(null);
        when(biObjectMapper.selectByOfflineUuid("part-missing")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("elements", Collections.singletonList(elem)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("Element", result.getErrors().get(0).getEntityType());
        verify(elementMapper, never()).insertElement(any());
    }

    @Test
    void element_missingObjectUuid_addsErrorNoInsert() {
        Element elem = new Element();
        elem.setOfflineUuid("elem-missing-obj");
        elem.setName("无归属构件");

        when(elementMapper.selectByOfflineUuid("elem-missing-obj")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("elements", Collections.singletonList(elem)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("Element", result.getErrors().get(0).getEntityType());
        assertTrue(result.getErrors().get(0).getMessage().contains("缺少 objectUuid"));
        verify(elementMapper, never()).insertElement(any());
    }

    @Test
    void disease_unresolvedBuildingUuid_addsErrorNoInsert() {
        edu.whut.cs.bi.biz.domain.Disease disease = new edu.whut.cs.bi.biz.domain.Disease();
        disease.setOfflineUuid("dis-missing-bldg");
        disease.setBuildingUuid("bldg-missing");

        when(diseaseMapper.selectByOfflineUuid("dis-missing-bldg")).thenReturn(null);
        when(buildingMapper.selectByOfflineUuid("bldg-missing")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("diseases", Collections.singletonList(disease)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("Disease", result.getErrors().get(0).getEntityType());
        assertTrue(result.getErrors().get(0).getMessage().contains("buildingUuid"));
        verify(diseaseMapper, never()).insertDisease(any());
    }

    @Test
    void disease_unresolvedObjectUuid_addsErrorNoInsert() {
        edu.whut.cs.bi.biz.domain.Disease disease = new edu.whut.cs.bi.biz.domain.Disease();
        disease.setOfflineUuid("dis-missing-obj");
        disease.setObjectUuid("part-missing");

        when(diseaseMapper.selectByOfflineUuid("dis-missing-obj")).thenReturn(null);
        when(biObjectMapper.selectByOfflineUuid("part-missing")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("diseases", Collections.singletonList(disease)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("Disease", result.getErrors().get(0).getEntityType());
        assertTrue(result.getErrors().get(0).getMessage().contains("objectUuid"));
        verify(diseaseMapper, never()).insertDisease(any());
    }

    @Test
    void disease_delete_cascadesDetailsAndOnlyDiseaseAttachments() {
        edu.whut.cs.bi.biz.domain.Disease req = new edu.whut.cs.bi.biz.domain.Disease();
        req.setOfflineUuid("dis-del-1");
        req.setOfflineDeleted(1);

        edu.whut.cs.bi.biz.domain.Disease existing = new edu.whut.cs.bi.biz.domain.Disease();
        existing.setId(501L);
        existing.setOfflineUuid("dis-del-1");

        edu.whut.cs.bi.biz.domain.Attachment disPhoto = new edu.whut.cs.bi.biz.domain.Attachment();
        disPhoto.setId(901L);
        disPhoto.setType(1);
        edu.whut.cs.bi.biz.domain.Attachment bldgPhoto = new edu.whut.cs.bi.biz.domain.Attachment();
        bldgPhoto.setId(902L);
        bldgPhoto.setType(6);

        when(diseaseMapper.selectByOfflineUuid("dis-del-1")).thenReturn(existing);
        when(attachmentMapper.selectBySubjectId(501L)).thenReturn(java.util.Arrays.asList(disPhoto, bldgPhoto));

        SyncResultVo result = syncUploadService.syncUpload(payload("diseases", Collections.singletonList(req)));

        assertEquals(0, result.getFailureCount());
        verify(diseaseDetailMapper).deleteDiseaseDetailByDiseaseId(501L);
        verify(attachmentMapper).deleteById(901L);
        verify(attachmentMapper, never()).deleteById(902L);
        verify(diseaseMapper).deleteDiseaseById(501L);
    }

    @Test
    void diseaseDetail_unresolvedDiseaseUuid_addsErrorNoInsert() {
        DiseaseDetail detail = new DiseaseDetail();
        detail.setOfflineUuid("detail-1");
        detail.setDiseaseUuid("disease-missing");

        when(diseaseDetailMapper.selectByOfflineUuid("detail-1")).thenReturn(null);
        when(diseaseMapper.selectByOfflineUuid("disease-missing")).thenReturn(null);

        SyncResultVo result = syncUploadService.syncUpload(payload("diseaseDetails", Collections.singletonList(detail)));

        assertEquals(0, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertEquals("DiseaseDetail", result.getErrors().get(0).getEntityType());
        verify(diseaseDetailMapper, never()).insertDiseaseDetail(any());
    }

    private Map<String, Object> payload(String key, Object list) {
        Map<String, Object> map = new HashMap<>();
        map.put(key, list);
        return map;
    }
}
