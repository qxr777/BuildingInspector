package edu.whut.cs.bi.api.dto;

import lombok.Data;

import java.util.List;

/**
 * V2 阿里云 OSS 直传完成确认批量请求。
 */
@Data
public class OssConfirmRequestDto {

    private List<Item> items;

    @Data
    public static class Item {
        /** 32位小写去横线 UUID，幂等键 */
        private String uploadUuid;
        /** presign 接口返回的 OSS objectKey */
        private String objectKey;
        /** 原始文件名（记录至 bi_file_map.oldName） */
        private String fileName;
        /** MIME 类型（可选，服务端会以 OSS 元数据为准） */
        private String contentType;
        /** 文件大小（字节，可选，服务端会以 OSS 元数据为准） */
        private Long fileSize;
    }
}
