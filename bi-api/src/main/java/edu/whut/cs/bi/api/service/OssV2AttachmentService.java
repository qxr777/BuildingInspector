package edu.whut.cs.bi.api.service;

import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.ObjectMetadata;
import com.ruoyi.common.utils.DateUtils;
import com.ruoyi.common.utils.ShiroUtils;
import edu.whut.cs.bi.api.dto.OssConfirmRequestDto;
import edu.whut.cs.bi.api.dto.OssPresignRequestDto;
import edu.whut.cs.bi.api.vo.OssPresignItemVo;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.domain.FileUploadRegistry;
import edu.whut.cs.bi.biz.domain.vo.BatchUploadResultVo;
import edu.whut.cs.bi.biz.domain.vo.UploadItemResultVo;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.mapper.FileUploadRegistryMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FilenameUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * V2 增量附件直传阿里云 OSS 服务（存量 MinIO 保留不动，零 MySQL schema 改动）。
 *
 * <p>约定：OSS 直传登记的 {@code bi_file_map.newName} 以 {@value #OSS_NEW_NAME_PREFIX} 开头
 * （如 {@code oss://v2-attachment/4f8a5d2c...jpg}），与存量 MinIO 文件（无前缀哈希文件名）严格区分。</p>
 */
@Slf4j
@Service
public class OssV2AttachmentService {

    public static final String OSS_NEW_NAME_PREFIX = "oss://";

    private static final Pattern UPLOAD_UUID_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

    @Autowired
    private FileUploadRegistryMapper registryMapper;

    @Autowired
    private FileMapMapper fileMapMapper;

    @Value("${oss.v2-attachment.enabled:false}")
    private boolean enabled;

    @Value("${oss.v2-attachment.endpoint:https://oss-cn-beijing.aliyuncs.com}")
    private String endpoint;

    @Value("${oss.v2-attachment.internal-endpoint:https://oss-cn-beijing-internal.aliyuncs.com}")
    private String internalEndpoint;

    @Value("${oss.v2-attachment.use-internal-endpoint:true}")
    private boolean useInternalEndpoint;

    @Value("${oss.v2-attachment.bucket-name:bi-upload-large}")
    private String bucketName;

    @Value("${oss.v2-attachment.object-prefix:v2-attachment/}")
    private String objectPrefix;

    @Value("${oss.v2-attachment.public-url-prefix:}")
    private String publicUrlPrefix;

    @Value("${oss.v2-attachment.presign-expire-seconds:900}")
    private long presignExpireSeconds;

    @Value("${oss.v2-attachment.access-key-id:}")
    private String accessKeyId;

    @Value("${oss.v2-attachment.access-key-secret:}")
    private String accessKeySecret;

    @Value("${bi.sync.attachment.max-file-bytes:20971520}")
    private long maxFileBytes;

    private volatile OSS publicOssClient;
    private volatile OSS backendOssClient;

    /**
     * 批量申请阿里云 OSS 预签名 PUT 直传 URL。
     */
    public List<OssPresignItemVo> presignBatch(List<OssPresignRequestDto.Item> items) {
        List<OssPresignItemVo> results = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            return results;
        }
        Set<String> seen = new HashSet<>();
        for (OssPresignRequestDto.Item item : items) {
            if (item == null) {
                results.add(OssPresignItemVo.failed(null, "请求项不能为空"));
                continue;
            }
            String uploadUuid = normalizeUploadUuid(item.getUploadUuid());
            if (uploadUuid == null) {
                results.add(OssPresignItemVo.failed(safeTrim(item.getUploadUuid()), "uploadUuid 非法（需为32位UUID）"));
                continue;
            }
            if (!seen.add(uploadUuid)) {
                results.add(OssPresignItemVo.failed(uploadUuid, "批内 uploadUuid 重复"));
                continue;
            }
            if (item.getFileSize() != null && item.getFileSize() > maxFileBytes) {
                results.add(OssPresignItemVo.failed(uploadUuid, "超出单文件大小限制"));
                continue;
            }

            // 幂等快路径：已登记且原图记录存在时直接返回 exists，App 跳过直传
            FileUploadRegistry hit = registryMapper.selectByUploadUuid(uploadUuid);
            if (hit != null) {
                FileMap existing = fileMapMapper.selectFileMapById(hit.getFileMapId());
                if (existing == null) {
                    results.add(OssPresignItemVo.failed(uploadUuid, "服务端登记状态不一致，请联系管理员"));
                    continue;
                }
                results.add(OssPresignItemVo.exists(uploadUuid, hit.getFileMapId(),
                        hit.getThumbFileMapId(), resolvePublicUrl(existing.getNewName())));
                continue;
            }

            if (!enabled) {
                results.add(OssPresignItemVo.failed(uploadUuid, "OSS V2 直传未启用，请检查 oss.v2-attachment.enabled 配置"));
                continue;
            }

            try {
                String sanitizedName = sanitizeOriginalName(item.getFileName());
                String ext = FilenameUtils.getExtension(sanitizedName).toLowerCase();
                String objectKey = buildObjectKey(uploadUuid, ext);
                Date expiration = new Date(System.currentTimeMillis() + Math.max(60L, presignExpireSeconds) * 1000L);

                GeneratePresignedUrlRequest req = new GeneratePresignedUrlRequest(bucketName, objectKey, HttpMethod.PUT);
                req.setExpiration(expiration);
                if (hasText(item.getContentType())) {
                    req.setContentType(item.getContentType().trim());
                }
                URL signedUrl = getPublicOssClient().generatePresignedUrl(req);
                results.add(OssPresignItemVo.presigned(
                        uploadUuid, objectKey, signedUrl.toString(), buildPublicUrl(objectKey), expiration.getTime()));
            } catch (Exception e) {
                log.error("生成 OSS 预签名 PUT URL 失败: uploadUuid={}", uploadUuid, e);
                results.add(OssPresignItemVo.failed(uploadUuid,
                        e.getMessage() == null ? "生成预签名 URL 失败" : e.getMessage()));
            }
        }
        return results;
    }

    /**
     * 批量确认阿里云 OSS 直传完成，写入 bi_file_map 与 bi_file_upload_registry。
     */
    public BatchUploadResultVo confirmBatch(List<OssConfirmRequestDto.Item> items) {
        BatchUploadResultVo result = new BatchUploadResultVo();
        if (items == null || items.isEmpty()) {
            return result;
        }
        Set<String> seen = new HashSet<>();
        for (OssConfirmRequestDto.Item item : items) {
            if (item == null) {
                result.addItem(UploadItemResultVo.failed(null, "请求项不能为空"));
                continue;
            }
            String uploadUuid = normalizeUploadUuid(item.getUploadUuid());
            if (uploadUuid == null) {
                result.addItem(UploadItemResultVo.failed(safeTrim(item.getUploadUuid()), "uploadUuid 非法（需为32位UUID）"));
                continue;
            }
            if (!seen.add(uploadUuid)) {
                result.addItem(UploadItemResultVo.failed(uploadUuid, "批内 uploadUuid 重复"));
                continue;
            }
            result.addItem(confirmSingle(uploadUuid, item));
        }
        return result;
    }

    private UploadItemResultVo confirmSingle(String uploadUuid, OssConfirmRequestDto.Item item) {
        // 幂等快路径
        FileUploadRegistry hit = registryMapper.selectByUploadUuid(uploadUuid);
        if (hit != null) {
            if (fileMapMapper.selectFileMapById(hit.getFileMapId()) == null) {
                return UploadItemResultVo.failed(uploadUuid, "服务端登记状态不一致，请联系管理员");
            }
            return UploadItemResultVo.success(uploadUuid, hit.getFileMapId(), hit.getThumbFileMapId(), true);
        }

        if (!enabled) {
            return UploadItemResultVo.failed(uploadUuid, "OSS V2 直传未启用，请检查 oss.v2-attachment.enabled 配置");
        }

        String objectKey;
        try {
            objectKey = validateObjectKey(item.getObjectKey(), uploadUuid);
        } catch (IllegalArgumentException e) {
            return UploadItemResultVo.failed(uploadUuid, e.getMessage());
        }

        // 校验 OSS 对象确实存在，并以 OSS 元数据为准检查大小
        long actualSize;
        String actualContentType;
        try {
            OSS client = getBackendOssClient();
            if (!client.doesObjectExist(bucketName, objectKey)) {
                return UploadItemResultVo.failed(uploadUuid, "OSS 中未找到该对象，请先完成直传");
            }
            ObjectMetadata metadata = client.getObjectMetadata(bucketName, objectKey);
            actualSize = metadata != null ? metadata.getContentLength() : 0L;
            actualContentType = metadata != null ? metadata.getContentType() : item.getContentType();
        } catch (Exception e) {
            log.error("校验 OSS 对象元数据失败: uploadUuid={}, objectKey={}", uploadUuid, objectKey, e);
            return UploadItemResultVo.failed(uploadUuid, "校验 OSS 对象失败: " + e.getMessage());
        }

        if (actualSize <= 0) {
            return UploadItemResultVo.failed(uploadUuid, "OSS 对象为空");
        }
        if (actualSize > maxFileBytes) {
            return UploadItemResultVo.failed(uploadUuid, "超出单文件大小限制");
        }

        String originalName = sanitizeOriginalName(item.getFileName());
        String ext = FilenameUtils.getExtension(originalName).toLowerCase();

        FileMap fileMap = new FileMap();
        fileMap.setOldName(originalName);
        fileMap.setNewName(OSS_NEW_NAME_PREFIX + objectKey);
        fileMap.setFileType(ext);
        fileMap.setCreateTime(DateUtils.getNowDate());
        fileMap.setCreateBy(safeLoginName());
        try {
            fileMapMapper.insertFileMap(fileMap);
        } catch (Exception e) {
            log.error("写入 bi_file_map 失败: uploadUuid={}, objectKey={}", uploadUuid, objectKey, e);
            return UploadItemResultVo.failed(uploadUuid, "文件登记失败");
        }
        Long fileMapId = fileMap.getId().longValue();

        FileUploadRegistry registry = new FileUploadRegistry();
        registry.setUploadUuid(uploadUuid);
        registry.setFileMapId(fileMapId);
        registry.setThumbFileMapId(null); // OSS 直传默认使用 OSS 图片处理参数按需生成缩略图
        registry.setOriginalName(truncate(originalName, 255));
        registry.setFileSize(actualSize);
        registry.setContentType(actualContentType);
        registry.setUserId(safeUserId());
        registry.setCreateBy(safeLoginName());
        registry.setCreateTime(new Date());
        try {
            registryMapper.insertFileUploadRegistry(registry);
        } catch (DuplicateKeyException dke) {
            // 并发冲突：删除负方刚写入的 bi_file_map 行（不删 OSS 对象，胜方共用同一 objectKey）
            deleteFileMapQuietly(fileMapId);
            FileUploadRegistry winner = registryMapper.selectByUploadUuid(uploadUuid);
            if (winner != null && fileMapMapper.selectFileMapById(winner.getFileMapId()) != null) {
                return UploadItemResultVo.success(uploadUuid, winner.getFileMapId(),
                        winner.getThumbFileMapId(), true);
            }
            log.error("OSS 确认唯一键冲突但无法读取胜方记录: uploadUuid={}", uploadUuid, dke);
            return UploadItemResultVo.failed(uploadUuid, "并发确认冲突，请重试");
        }

        return UploadItemResultVo.success(uploadUuid, fileMapId, null, false);
    }

    String buildObjectKey(String uploadUuid, String ext) {
        String prefix = normalizePrefix(objectPrefix);
        return prefix + uploadUuid + (hasText(ext) ? "." + ext : "");
    }

    String validateObjectKey(String rawKey, String uploadUuid) {
        if (!hasText(rawKey)) {
            throw new IllegalArgumentException("objectKey 不能为空");
        }
        String key = rawKey.trim();
        if (key.length() > 1024
                || key.startsWith("/")
                || key.contains("\\")
                || key.contains("../")
                || key.contains("/..")
                || containsControlCharacter(key)) {
            throw new IllegalArgumentException("objectKey 格式不合法");
        }
        String prefix = normalizePrefix(objectPrefix);
        if (!prefix.isEmpty() && !key.startsWith(prefix)) {
            throw new IllegalArgumentException("objectKey 不在允许的 V2 附件目录内");
        }
        String expectedBase = prefix + uploadUuid;
        if (!key.equals(expectedBase) && !key.startsWith(expectedBase + ".")) {
            throw new IllegalArgumentException("objectKey 与 uploadUuid 不匹配");
        }
        return key;
    }

    String buildPublicUrl(String objectKey) {
        String base = hasText(publicUrlPrefix) ? stripTrailingSlash(publicUrlPrefix.trim()) : buildDefaultPublicBase();
        return base + "/" + objectKey;
    }

    private String resolvePublicUrl(String newName) {
        if (newName == null) {
            return null;
        }
        if (newName.startsWith(OSS_NEW_NAME_PREFIX)) {
            return buildPublicUrl(newName.substring(OSS_NEW_NAME_PREFIX.length()));
        }
        return null;
    }

    private String buildDefaultPublicBase() {
        String ep = endpoint.trim();
        int schemeIdx = ep.indexOf("://");
        String scheme = schemeIdx >= 0 ? ep.substring(0, schemeIdx + 3) : "https://";
        String host = schemeIdx >= 0 ? ep.substring(schemeIdx + 3) : ep;
        host = stripTrailingSlash(host);
        return scheme + bucketName.trim() + "." + host;
    }

    protected OSS getPublicOssClient() {
        validateConfig();
        OSS client = publicOssClient;
        if (client != null) {
            return client;
        }
        synchronized (this) {
            if (publicOssClient == null) {
                publicOssClient = new OSSClientBuilder().build(endpoint, resolveAccessKeyId(), resolveAccessKeySecret());
            }
            return publicOssClient;
        }
    }

    protected OSS getBackendOssClient() {
        validateConfig();
        String targetEndpoint = useInternalEndpoint && hasText(internalEndpoint) ? internalEndpoint : endpoint;
        if (targetEndpoint.equals(endpoint)) {
            return getPublicOssClient();
        }
        OSS client = backendOssClient;
        if (client != null) {
            return client;
        }
        synchronized (this) {
            if (backendOssClient == null) {
                backendOssClient = new OSSClientBuilder().build(targetEndpoint, resolveAccessKeyId(), resolveAccessKeySecret());
            }
            return backendOssClient;
        }
    }

    private void validateConfig() {
        if (!hasText(endpoint) || !hasText(bucketName)
                || !hasText(resolveAccessKeyId()) || !hasText(resolveAccessKeySecret())) {
            throw new IllegalStateException("OSS V2 配置不完整，请检查 Endpoint、Bucket 与 OSS_ACCESS_KEY_ID/OSS_ACCESS_KEY_SECRET");
        }
    }

    private String resolveAccessKeyId() {
        return hasText(accessKeyId) ? accessKeyId : System.getenv("OSS_ACCESS_KEY_ID");
    }

    private String resolveAccessKeySecret() {
        return hasText(accessKeySecret) ? accessKeySecret : System.getenv("OSS_ACCESS_KEY_SECRET");
    }

    private String normalizeUploadUuid(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase().replace("-", "");
        return UPLOAD_UUID_PATTERN.matcher(normalized).matches() ? normalized : null;
    }

    private String sanitizeOriginalName(String name) {
        if (!hasText(name)) {
            return "photo.jpg";
        }
        String base = FilenameUtils.getName(name.trim());
        return base.isEmpty() ? "photo.jpg" : base;
    }

    private String normalizePrefix(String prefix) {
        if (!hasText(prefix)) {
            return "";
        }
        String normalized = prefix.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.endsWith("/") ? normalized : normalized + "/";
    }

    private String stripTrailingSlash(String value) {
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private boolean containsControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private void deleteFileMapQuietly(Long fileMapId) {
        try {
            fileMapMapper.deleteFileMapById(fileMapId);
        } catch (Exception e) {
            log.error("OSS 确认并发冲突补偿删除 bi_file_map 失败: id={}", fileMapId, e);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private String safeTrim(String raw) {
        return raw == null ? null : raw.trim();
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private String safeLoginName() {
        try {
            return ShiroUtils.getLoginName();
        } catch (Exception e) {
            return null;
        }
    }

    private Long safeUserId() {
        try {
            return ShiroUtils.getUserId();
        } catch (Exception e) {
            return null;
        }
    }

    @PreDestroy
    public void shutdown() {
        if (publicOssClient != null) {
            publicOssClient.shutdown();
        }
        if (backendOssClient != null && backendOssClient != publicOssClient) {
            backendOssClient.shutdown();
        }
    }
}
