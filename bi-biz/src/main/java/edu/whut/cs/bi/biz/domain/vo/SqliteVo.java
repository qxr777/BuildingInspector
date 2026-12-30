package edu.whut.cs.bi.biz.domain.vo;

import lombok.Data;
import java.io.Serializable;
import java.util.Date;
import java.util.List;

/**
 * SQLite 同步信息 VO
 */
@Data
public class SqliteVo implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 下载地址 */
    private String url;

    /** 生成时间（时间戳） */
    private Date timestamp;

    /** 包大小 */
    private String size;

    /** 本次同步成功记录数（仅 /api/v2/sync/upload 填充） */
    private Integer syncSuccessCount;

    /** 本次同步失败记录数（仅 /api/v2/sync/upload 填充；>0 时 App 禁止覆盖本地 user.db） */
    private Integer syncFailureCount;

    /** 本次同步逐行错误详情（仅 /api/v2/sync/upload 填充） */
    private List<SyncResultVo.SyncError> syncErrors;
}
