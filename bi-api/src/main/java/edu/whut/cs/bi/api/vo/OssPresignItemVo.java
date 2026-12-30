package edu.whut.cs.bi.api.vo;

import lombok.Data;

/**
 * V2 阿里云 OSS 预签名申请单项结果。
 */
@Data
public class OssPresignItemVo {

    public static final String STATUS_PRESIGNED = "presigned";
    public static final String STATUS_EXISTS = "exists";
    public static final String STATUS_FAILED = "failed";

    private String uploadUuid;
    /** presigned | exists | failed */
    private String status;
    /** OSS objectKey（status=presigned 时返回） */
    private String objectKey;
    /** 预签名 PUT 直传地址（status=presigned 时返回） */
    private String uploadUrl;
    /** 上传完成后的公网访问地址 */
    private String publicUrl;
    /** 预签名过期时间戳（毫秒） */
    private Long expiresAt;
    /** 幂等命中时返回既有 bi_file_map.id */
    private Long minioId;
    /** 幂等命中时返回既有缩略图 bi_file_map.id（OSS 直传场景通常为 null，可用 OSS 图片处理参数） */
    private Long thumbMinioId;
    /** 失败原因（status=failed 时有值） */
    private String error;

    public static OssPresignItemVo presigned(String uploadUuid, String objectKey,
                                             String uploadUrl, String publicUrl, Long expiresAt) {
        OssPresignItemVo vo = new OssPresignItemVo();
        vo.setUploadUuid(uploadUuid);
        vo.setStatus(STATUS_PRESIGNED);
        vo.setObjectKey(objectKey);
        vo.setUploadUrl(uploadUrl);
        vo.setPublicUrl(publicUrl);
        vo.setExpiresAt(expiresAt);
        return vo;
    }

    public static OssPresignItemVo exists(String uploadUuid, Long minioId, Long thumbMinioId, String publicUrl) {
        OssPresignItemVo vo = new OssPresignItemVo();
        vo.setUploadUuid(uploadUuid);
        vo.setStatus(STATUS_EXISTS);
        vo.setMinioId(minioId);
        vo.setThumbMinioId(thumbMinioId);
        vo.setPublicUrl(publicUrl);
        return vo;
    }

    public static OssPresignItemVo failed(String uploadUuid, String error) {
        OssPresignItemVo vo = new OssPresignItemVo();
        vo.setUploadUuid(uploadUuid);
        vo.setStatus(STATUS_FAILED);
        vo.setError(error);
        return vo;
    }
}
