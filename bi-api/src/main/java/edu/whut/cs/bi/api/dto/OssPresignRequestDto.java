package edu.whut.cs.bi.api.dto;

import lombok.Data;

import java.util.List;

/**
 * V2 阿里云 OSS 预签名直传批量申请请求。
 */
@Data
public class OssPresignRequestDto {

    private List<Item> items;

    @Data
    public static class Item {
        /** 32位小写去横线 UUID，幂等键 */
        private String uploadUuid;
        /** 原始文件名（仅用于提取后缀与记录 oldName） */
        private String fileName;
        /** MIME 类型（如 image/jpeg） */
        private String contentType;
        /** 文件大小（字节，可选，仅用于前置上限校验） */
        private Long fileSize;
    }
}
