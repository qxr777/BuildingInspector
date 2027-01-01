package edu.whut.cs.bi.api.controller;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.enums.OperatorType;
import com.ruoyi.common.utils.StringUtils;
import edu.whut.cs.bi.api.dto.OssConfirmRequestDto;
import edu.whut.cs.bi.api.dto.OssPresignRequestDto;
import edu.whut.cs.bi.api.service.OssV2AttachmentService;
import edu.whut.cs.bi.biz.domain.dto.UploadQueryDto;
import edu.whut.cs.bi.biz.domain.vo.SqliteVo;
import edu.whut.cs.bi.biz.domain.vo.UploadItemResultVo;
import edu.whut.cs.bi.biz.service.impl.SqliteService;
import edu.whut.cs.bi.biz.service.IFileMapService;
import edu.whut.cs.bi.biz.service.ISyncAttachmentService;
import org.springframework.web.multipart.MultipartFile;
import edu.whut.cs.bi.biz.domain.FileMap;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import edu.whut.cs.bi.biz.service.ISyncUploadService;
import java.util.Map;
import javax.annotation.Resource;

/**
 * API接口 V2
 */
@Slf4j
@RestController
@RequestMapping("/api/v2")
@Api("API接口 V2")
public class ApiControllerV2 {

    @Autowired
    private SqliteService sqliteService;

    @Autowired
    private ISyncUploadService syncUploadService;

    @Resource
    private IFileMapService fileMapService;

    @Resource
    private ISyncAttachmentService syncAttachmentService;

    @Resource
    private OssV2AttachmentService ossV2AttachmentService;

    @Value("${bi.sync.attachment.max-batch-size:20}")
    private int maxBatchSize;

    @Value("${oss.v2-attachment.max-presign-batch-size:50}")
    private int maxPresignBatchSize;

    /**
     * 获取用户的离线 SQLite 数据库文件下载地址 (3张核心表)
     */
    @GetMapping("/user/{id}/sqlite")
    @ResponseBody
    @ApiOperation("获取用户级SQLite下载地址")
    public AjaxResult getUserSqliteUrl(@PathVariable("id") Long userId) {
        try {
            SqliteVo sqliteInfo = sqliteService.getUserSqliteUrl(userId);
            if (sqliteInfo == null) {
                return AjaxResult.error("用户级 SQLite 文件未生成或不存在，请稍候再试");
            }
            return AjaxResult.success("获取成功", sqliteInfo);
        } catch (Exception e) {
            log.error("获取用户 SQLite 文件失败, userId: {}", userId, e);
            return AjaxResult.error("获取 SQLite 文件失败: " + e.getMessage());
        }
    }

    /**
     * 触发为用户生成 SQLite 离线包
     */
    @Log(title = "生成用户级SQLite离线包", businessType = BusinessType.EXPORT, operatorType = OperatorType.MOBILE)
    @PostMapping("/user/{id}/sqlite")
    @ResponseBody
    @ApiOperation("手动触发生成用户级SQLite")
    public AjaxResult generateUserSqlite(@PathVariable("id") Long userId) {
        SqliteVo sqliteInfo = sqliteService.generateUserSqliteSync(userId);
        if (sqliteInfo != null) {
            return AjaxResult.success("已成功生成离线包并获取地址", sqliteInfo);
        }
        return AjaxResult.error("离线包生成失败");
    }

    /**
     * 生成通用基础 SQLite 离线包 (包含模板、病害类型、标度等)
     */
    @PostMapping("/common/sqlite")
    @ResponseBody
    @ApiOperation("获取/生成通用基础SQLite")
    public AjaxResult generateCommonSqlite() {
        try {
            SqliteVo sqliteInfo = sqliteService.generateCommonBaseSqlite();
            if (sqliteInfo == null) {
                return AjaxResult.error("通用基础 SQLite 生成失败");
            }
            return AjaxResult.success("获取成功", sqliteInfo);
        } catch (Exception e) {
            log.error("获取通用基础 SQLite 文件失败", e);
            return AjaxResult.error("生成基础数据包失败：" + e.getMessage());
        }
    }

    /**
     * 上传同步离线端采集的数据 JSON 包
     */
    @Log(title = "离线数据同步上传", businessType = BusinessType.OTHER, operatorType = OperatorType.MOBILE, isSaveRequestData = false, isSaveResponseData = false)
    @PostMapping("/sync/upload")
    @ResponseBody
    @ApiOperation("离线数据同步上传")
    public AjaxResult syncUpload(@RequestBody Map<String, Object> dataMap) {
        try {
            edu.whut.cs.bi.biz.domain.vo.SyncResultVo result = syncUploadService.syncUpload(dataMap);
            
            // 闭环覆盖方案：同步成功后同步生成用户级 SQLite 并直接返回给 App 端
            try {
                Long userId = com.ruoyi.common.utils.ShiroUtils.getUserId();
                if (userId != null) {
                    log.info("同步上传成功，即刻生成用户 {} 的 SQLite 离线包", userId);
                    SqliteVo sqliteInfo = sqliteService.generateUserSqliteSync(userId);
                    if (sqliteInfo != null) {
                        sqliteInfo.setSyncSuccessCount(result.getSuccessCount());
                        sqliteInfo.setSyncFailureCount(result.getFailureCount());
                        sqliteInfo.setSyncErrors(result.getErrors());
                        String msg = result.getFailureCount() > 0
                                ? "同步部分完成，存在 " + result.getFailureCount() + " 条失败记录，请先处理后再覆盖本地库"
                                : "同步完成";
                        return AjaxResult.success(msg, sqliteInfo);
                    } else {
                        return AjaxResult.error("离线包生成失败，未能获取下载地址");
                    }
                }
            } catch (Exception se) {
                log.warn("同步触发 SQLite 生成失败: {}", se.getMessage());
                return AjaxResult.error("同步上传成功，但重新打包数据库时发生异常: " + se.getMessage());
            }

            return AjaxResult.success("同步完成，但未识别到当前用户", result);
        } catch (Exception e) {
            log.error("离线数据上传同步失败", e);
            return AjaxResult.error("离线数据上传并同步处理异常: " + e.getMessage());
        }
    }

    /**
     * 离线图片/附件预上传（兼容双模式）
     * App端在同步JSON前，先上传所有图片，获取对应的 serverId (minioId)。
     *
     * <p>不带 uploadUuid：旧版兼容模式，响应 data 为裸 minioId(Integer)，不登记、不生成缩略图。</p>
     * <p>带 uploadUuid：幂等增强模式，同 uuid 重传返回既有结果（status=exists，零重复流量），
     * 服务端同步生成缩略图，响应 data 为 {@link UploadItemResultVo}。</p>
     */
    @PostMapping("/sync/attachment")
    @ResponseBody
    @ApiOperation("离线附件预上传")
    public AjaxResult uploadSyncAttachment(@RequestParam("file") MultipartFile file,
                                           @RequestParam(value = "uploadUuid", required = false) String uploadUuid) {
        try {
            if (StringUtils.isEmpty(uploadUuid)) {
                // 旧版 App 兼容路径：行为与历史完全一致
                FileMap fileMap = fileMapService.handleFileUpload(file);
                if (fileMap != null) {
                    return AjaxResult.success("上传成功", fileMap.getId());
                }
                return AjaxResult.error("上传失败，未获取到文件记录");
            }
            UploadItemResultVo item = syncAttachmentService.preUpload(uploadUuid, file);
            if (UploadItemResultVo.STATUS_FAILED.equals(item.getStatus())) {
                return AjaxResult.error("附件上传失败: " + item.getError());
            }
            return AjaxResult.success("上传成功", item);
        } catch (Exception e) {
            log.error("同步附件上传失败", e);
            return AjaxResult.error("附件上传异常: " + e.getMessage());
        }
    }

    /**
     * 离线附件批量幂等预上传（推荐新版 App 使用）。
     *
     * <p>multipart/form-data：{@code files} 1..maxBatchSize 个文件 part，{@code uploadUuids}
     * 与 files 等长、按下标对齐（建议 App 交错 append）。请求级错误（files 为空、两数组数量
     * 不等、超限）整请求返回错误；逐文件成败收敛在 data.items[]，单项失败不影响同批其他项。</p>
     */
    @PostMapping("/sync/attachment/batch")
    @ResponseBody
    @ApiOperation("离线附件批量幂等预上传")
    public AjaxResult uploadSyncAttachments(@RequestParam("files") MultipartFile[] files,
                                            @RequestParam(value = "uploadUuids", required = false) String[] uploadUuids) {
        if (files == null || files.length == 0) {
            return AjaxResult.error("files 不能为空");
        }
        if (uploadUuids == null || uploadUuids.length != files.length) {
            return AjaxResult.error("uploadUuids 必须与 files 数量一致并按下标对齐");
        }
        if (files.length > maxBatchSize) {
            return AjaxResult.error("单批文件数超过上限: " + maxBatchSize);
        }
        try {
            return AjaxResult.success("批量预上传完成",
                    syncAttachmentService.preUploadBatch(uploadUuids, files));
        } catch (Exception e) {
            log.error("同步附件批量上传失败", e);
            return AjaxResult.error("附件批量上传异常: " + e.getMessage());
        }
    }

    /**
     * 按 uploadUuid 批量回查已传附件（同步前跳过已传 / 上传响应丢失后零流量恢复）。
     * 请求体：{"uploadUuids":["..."]}，单次 ≤500；未登记的键返回 uploaded=false。
     */
    @PostMapping("/sync/attachment/query")
    @ResponseBody
    @ApiOperation("按uploadUuid批量回查已传附件")
    public AjaxResult querySyncAttachments(@RequestBody(required = false) UploadQueryDto query) {
        if (query == null || query.getUploadUuids() == null || query.getUploadUuids().isEmpty()) {
            return AjaxResult.error("uploadUuids 不能为空");
        }
        if (query.getUploadUuids().size() > 500) {
            return AjaxResult.error("单次查询不能超过500个");
        }
        try {
            return AjaxResult.success("查询成功", syncAttachmentService.queryUploaded(query.getUploadUuids()));
        } catch (Exception e) {
            log.error("同步附件回查失败", e);
            return AjaxResult.error("附件回查异常: " + e.getMessage());
        }
    }


    /**
     * V2 增量附件直传阿里云 OSS：批量申请预签名 PUT URL（存量 MinIO 不受影响）。
     * 请求体：{"items":[{"uploadUuid":"...","fileName":"a.jpg","contentType":"image/jpeg","fileSize":812345}]}
     */
    @Log(title = "OSS附件直传预签名", businessType = BusinessType.OTHER, operatorType = OperatorType.MOBILE, isSaveResponseData = false)
    @PostMapping("/sync/attachment/oss/presign")
    @ResponseBody
    @ApiOperation("批量申请阿里云OSS直传预签名URL")
    public AjaxResult presignOssAttachments(@RequestBody(required = false) OssPresignRequestDto request) {
        if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
            return AjaxResult.error("items 不能为空");
        }
        if (request.getItems().size() > maxPresignBatchSize) {
            return AjaxResult.error("单批申请数量超过上限: " + maxPresignBatchSize);
        }
        try {
            return AjaxResult.success("签发成功", ossV2AttachmentService.presignBatch(request.getItems()));
        } catch (Exception e) {
            log.error("OSS 预签名申请失败", e);
            return AjaxResult.error("OSS 预签名申请异常: " + e.getMessage());
        }
    }

    /**
     * V2 增量附件直传阿里云 OSS：批量确认直传完成并登记 bi_file_map / bi_file_upload_registry。
     * 请求体：{"items":[{"uploadUuid":"...","objectKey":"v2-attachment/...","fileName":"a.jpg"}]}
     */
    @Log(title = "OSS附件直传确认", businessType = BusinessType.INSERT, operatorType = OperatorType.MOBILE)
    @PostMapping("/sync/attachment/oss/confirm")
    @ResponseBody
    @ApiOperation("批量确认阿里云OSS直传完成")
    public AjaxResult confirmOssAttachments(@RequestBody(required = false) OssConfirmRequestDto request) {
        if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
            return AjaxResult.error("items 不能为空");
        }
        if (request.getItems().size() > maxPresignBatchSize) {
            return AjaxResult.error("单批确认数量超过上限: " + maxPresignBatchSize);
        }
        try {
            return AjaxResult.success("确认完成", ossV2AttachmentService.confirmBatch(request.getItems()));
        } catch (Exception e) {
            log.error("OSS 直传确认失败", e);
            return AjaxResult.error("OSS 直传确认异常: " + e.getMessage());
        }
    }
}
