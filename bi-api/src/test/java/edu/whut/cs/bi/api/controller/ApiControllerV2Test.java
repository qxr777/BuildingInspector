package edu.whut.cs.bi.api.controller;

import com.ruoyi.common.core.domain.AjaxResult;
import edu.whut.cs.bi.biz.domain.dto.UploadQueryDto;
import edu.whut.cs.bi.biz.domain.vo.SqliteVo;
import edu.whut.cs.bi.biz.domain.vo.UploadStatusVo;
import edu.whut.cs.bi.biz.service.ISyncAttachmentService;
import edu.whut.cs.bi.biz.service.impl.SqliteService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApiControllerV2Test {

    @InjectMocks
    private ApiControllerV2 apiControllerV2;

    @Mock
    private SqliteService sqliteService;

    @Mock
    private ISyncAttachmentService syncAttachmentService;

    @Test
    void testGetUserSqliteUrl_Success() {
        SqliteVo vo = new SqliteVo();
        vo.setUrl("http://localhost:9000/bucket/bb/user.db");

        doReturn(vo).when(sqliteService).getUserSqliteUrl(11L);

        AjaxResult result = apiControllerV2.getUserSqliteUrl(11L);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("获取成功", result.get(AjaxResult.MSG_TAG));
        assertSame(vo, result.get(AjaxResult.DATA_TAG));
    }

    @Test
    void testGenerateUserSqlite_Success() {
        SqliteVo vo = new SqliteVo();
        vo.setUrl("http://test.url");
        doReturn(vo).when(sqliteService).generateUserSqliteSync(20L);

        AjaxResult result = apiControllerV2.generateUserSqlite(20L);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("已成功生成离线包并获取地址", result.get(AjaxResult.MSG_TAG));
        assertSame(vo, result.get(AjaxResult.DATA_TAG));
        verify(sqliteService, times(1)).generateUserSqliteSync(20L);
    }

    @Test
    void testGenerateCommonSqlite_Success() {
        SqliteVo vo = new SqliteVo();
        vo.setUrl("http://localhost:9000/bucket/cc/common.db");
        vo.setTimestamp(new Date());
        vo.setSize("10MB");

        doReturn(vo).when(sqliteService).generateCommonBaseSqlite();

        AjaxResult result = apiControllerV2.generateCommonSqlite();

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertEquals("获取成功", result.get(AjaxResult.MSG_TAG));
        assertSame(vo, result.get(AjaxResult.DATA_TAG));
    }

    @Test
    void testGenerateCommonSqlite_Null() {
        doReturn(null).when(sqliteService).generateCommonBaseSqlite();

        AjaxResult result = apiControllerV2.generateCommonSqlite();

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertEquals("通用基础 SQLite 生成失败", result.get(AjaxResult.MSG_TAG));
    }

    @Test
    void testGenerateCommonSqlite_Exception() {
        doThrow(new RuntimeException("io error")).when(sqliteService).generateCommonBaseSqlite();

        AjaxResult result = apiControllerV2.generateCommonSqlite();

        assertEquals(500, result.get(AjaxResult.CODE_TAG));
        assertTrue(String.valueOf(result.get(AjaxResult.MSG_TAG)).contains("生成基础数据包失败"));
    }

    // ==================== 附件上传状态回查 ====================

    @Test
    void testQueryAttachments_NullBody() {
        assertEquals(500, apiControllerV2.querySyncAttachments(null).get(AjaxResult.CODE_TAG));
    }

    @Test
    void testQueryAttachments_Empty() {
        UploadQueryDto dto = new UploadQueryDto();
        dto.setUploadUuids(Collections.emptyList());
        assertEquals(500, apiControllerV2.querySyncAttachments(dto).get(AjaxResult.CODE_TAG));
    }

    @Test
    void testQueryAttachments_TooMany() {
        UploadQueryDto dto = new UploadQueryDto();
        dto.setUploadUuids(Arrays.asList(new String[501]));
        assertEquals(500, apiControllerV2.querySyncAttachments(dto).get(AjaxResult.CODE_TAG));
    }

    @Test
    void testQueryAttachments_Success() {
        List<String> uuids = Collections.singletonList("0123456789abcdef0123456789abcdef");
        List<UploadStatusVo> statuses = Collections.singletonList(new UploadStatusVo());
        when(syncAttachmentService.queryUploaded(uuids)).thenReturn(statuses);

        UploadQueryDto dto = new UploadQueryDto();
        dto.setUploadUuids(uuids);
        AjaxResult result = apiControllerV2.querySyncAttachments(dto);

        assertEquals(0, result.get(AjaxResult.CODE_TAG));
        assertSame(statuses, result.get(AjaxResult.DATA_TAG));
    }
}
