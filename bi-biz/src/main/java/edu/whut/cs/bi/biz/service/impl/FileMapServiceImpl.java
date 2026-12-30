package edu.whut.cs.bi.biz.service.impl;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.utils.DateUtils;
import com.ruoyi.common.utils.PageUtils;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.common.utils.file.MimeTypeUtils;
import edu.whut.cs.bi.biz.domain.Attachment;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.mapper.BiObjectMapper;
import edu.whut.cs.bi.biz.service.AttachmentService;
import edu.whut.cs.bi.biz.service.IBiObjectService;
import io.minio.*;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import edu.whut.cs.bi.biz.mapper.FileMapMapper;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.service.IFileMapService;
import edu.whut.cs.bi.biz.config.MinioConfig;
import com.ruoyi.common.core.text.Convert;
import org.apache.commons.io.FilenameUtils;

import javax.annotation.Resource;
import javax.servlet.ServletOutputStream;

import static com.ruoyi.common.utils.PageUtils.startPage;
import static edu.whut.cs.bi.biz.utils.ThumbPhotoUtils.createThumbnail;

/**
 * 文件管理Service业务层处理
 * 
 * @author zzzz
 * @date 2025-03-29
 */
@Service
@Slf4j
public class FileMapServiceImpl implements IFileMapService {
    @Autowired
    private FileMapMapper fileMapMapper;

    @Autowired
    private MinioClient minioClient;

    @Autowired
    private MinioConfig minioConfig;

    @Resource
    private AttachmentService attachmentService;

    @Autowired
    private BiObjectMapper biObjectMapper;

    @Resource
    private IFileMapService fileMapService;

    private static final String OSS_NEW_NAME_PREFIX = "oss://";

    @Value("${oss.v2-attachment.endpoint:https://oss-cn-beijing.aliyuncs.com}")
    private String ossEndpoint;

    @Value("${oss.v2-attachment.internal-endpoint:https://oss-cn-beijing-internal.aliyuncs.com}")
    private String ossInternalEndpoint;

    @Value("${oss.v2-attachment.use-internal-endpoint:true}")
    private boolean ossUseInternalEndpoint;

    @Value("${oss.v2-attachment.bucket-name:}")
    private String ossBucketName;

    @Value("${oss.v2-attachment.public-url-prefix:}")
    private String ossPublicUrlPrefix;

    /**
     * 查询文件管理
     * 
     * @param id 文件管理主键
     * @return 文件管理
     */
    @Override
    public FileMap selectFileMapById(Long id) {
        return fileMapMapper.selectFileMapById(id);
    }

    /**
     * 查询文件管理列表
     * 
     * @param fileMap 文件管理
     * @return 文件管理
     */
    @Override
    public List<FileMap> selectFileMapList(FileMap fileMap) {
        return fileMapMapper.selectFileMapList(fileMap);
    }

    /**
     * 新增文件管理
     * 
     * @param fileMap 文件管理
     * @return 结果
     */
    @Override
    public int insertFileMap(FileMap fileMap) {
        fileMap.setCreateTime(DateUtils.getNowDate());
        return fileMapMapper.insertFileMap(fileMap);
    }

    /**
     * 修改文件管理
     * 
     * @param fileMap 文件管理
     * @return 结果
     */
    @Override
    public int updateFileMap(FileMap fileMap) {
        fileMap.setUpdateTime(DateUtils.getNowDate());
        return fileMapMapper.updateFileMap(fileMap);
    }

    /**
     * 批量删除文件管理
     * 
     * @param ids 需要删除的文件管理主键
     * @return 结果
     */
    @Override
    public int deleteFileMapByIds(String ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        String[] fileIds = Convert.toStrArray(ids);
        String[] filteredFileIds = Arrays.stream(fileIds)
                .filter(Objects::nonNull) // 先过滤 null 引用，避免空指针
                .filter(str -> !"null".equalsIgnoreCase(str)) // 忽略大小写过滤 "null" 字符串
                .filter(str -> !str.trim().isEmpty())
                .toArray(String[]::new);
        for (String idStr : filteredFileIds) {
            if (idStr == null || idStr.isEmpty() || "null".equals(idStr)) {
                continue;
            }
            Long id = Long.valueOf(idStr);
            FileMap fileMap = fileMapMapper.selectFileMapById(id);
            if (fileMap != null) {
                try {
                    // 从MinIO删除文件
                    String objectName = fileMap.getNewName();
                    if (isOssNewName(objectName)) {
                        log.info("跳过 MinIO 删除，OSS 对象留待生命周期/对账清理: {}", objectName);
                    } else {
                        minioClient.removeObject(RemoveObjectArgs.builder()
                                .bucket(minioConfig.getBucketName())
                                .object(objectName.substring(0,2)+ "/" + objectName)
                                .build());
                    }
                } catch (Exception e) {
                    throw new RuntimeException("删除文件失败", e);
                }
            }
        }
        if(filteredFileIds.length == 0){
            return 0;
        }
        return fileMapMapper.deleteFileMapByIds(List.of(filteredFileIds));
    }

    /**
     * 删除文件管理信息
     * 
     * @param id 文件管理主键
     * @return 结果
     */
    @Override
    public int deleteFileMapById(Long id) {
        FileMap fileMap = fileMapMapper.selectFileMapById(id);
        if (fileMap != null) {
            try {
                // 从MinIO删除文件
                String objectName = fileMap.getNewName();
                if (isOssNewName(objectName)) {
                    log.info("跳过 MinIO 删除，OSS 对象留待生命周期/对账清理: {}", objectName);
                } else {
                    minioClient.removeObject(RemoveObjectArgs.builder()
                            .bucket(minioConfig.getBucketName())
                            .object(objectName.substring(0,2)+ "/" + objectName)
                            .build());
                }
            } catch (Exception e) {
                throw new RuntimeException("删除文件失败{}", e);
            }
        }
        return fileMapMapper.deleteFileMapById(id);
    }

    @Override
    public FileMap handleFileUpload(MultipartFile file) {
        InputStream fileInputStream = null;
        try {
            String originalFilename = file.getOriginalFilename();
            String extension = FilenameUtils.getExtension(originalFilename);

            // 使用UUID作为新文件名
            String uuid = UUID.randomUUID().toString().replace("-", "");
            // 构建新的文件名，包含路径
            String objectName =  uuid + "." + extension;

            // 获取输入流并确保它会被关闭
            fileInputStream = file.getInputStream();

            // 上传文件到MinIO
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(objectName.substring(0,2)+"/"+objectName)
                    .stream(fileInputStream, file.getSize(), -1)
                    .contentType(file.getContentType())
                    .build());

            // 保存文件信息
            FileMap fileMap = new FileMap();
            fileMap.setOldName(originalFilename);
            fileMap.setNewName(objectName);
            fileMap.setCreateTime(DateUtils.getNowDate());
            fileMap.setCreateBy(ShiroUtils.getLoginName());
            fileMapMapper.insertFileMap(fileMap);

            return fileMap;
        } catch (Exception e) {
            throw new RuntimeException("文件上传失败", e);
        } finally {
            // 确保输入流关闭
            if (fileInputStream != null) {
                try {
                    fileInputStream.close();
                } catch (Exception e) {
                    // 记录关闭流失败但不抛出异常
                }
            }
        }
    }

    /**
     * 直接从文件上传到MinIO，避免重复读取到内存
     */
    @Override
    public FileMap handleFileUploadFromFile(File file, String originalFilename, String loginName) {
        FileInputStream fileInputStream = null;
        try {
            String extension = FilenameUtils.getExtension(originalFilename);

            // 使用UUID作为新文件名
            String uuid = UUID.randomUUID().toString().replace("-", "");
            String objectName = uuid + "." + extension;

            // 直接从文件创建输入流
            fileInputStream = new FileInputStream(file);

            // 上传文件到MinIO
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(objectName.substring(0, 2) + "/" + objectName)
                    .stream(fileInputStream, file.length(), -1)
                    .contentType(MimeTypeUtils.getContentType(extension))
                    .build());

            // 保存文件信息
            FileMap fileMap = new FileMap();
            fileMap.setOldName(originalFilename);
            fileMap.setNewName(objectName);
            fileMap.setCreateTime(DateUtils.getNowDate());
            fileMap.setCreateBy(loginName);
            fileMapMapper.insertFileMap(fileMap);

            return fileMap;
        } catch (Exception e) {
            log.error("上传到MinIO失败: {}", originalFilename, e);
            throw new RuntimeException("文件上传失败", e);
        } finally {
            // 确保输入流关闭
            if (fileInputStream != null) {
                try {
                    fileInputStream.close();
                } catch (Exception e) {
                    log.error("输入流关闭失败");
                }
            }
        }
    }

    @Override
    public List<FileMap> handleBatchFileUpload(MultipartFile[] files) {
        List<FileMap> results = new ArrayList<>();
        for (MultipartFile file : files) {
            results.add(handleFileUpload(file));
        }
        return results;
    }

    /**
     * 从本地文件落 MinIO 并登记 bi_file_map；DB 插入失败时补偿删除已上传对象。
     * 供通道A幂等预上传（原图与服务端缩略图）复用。
     */
    @Override
    public FileMap storeFromFile(File file, String originalFilename, String loginName) {
        String extension = FilenameUtils.getExtension(originalFilename);
        String uuid = UUID.randomUUID().toString().replace("-", "");
        String objectName = uuid + "." + extension;
        String objectKey = objectName.substring(0, 2) + "/" + objectName;

        try (FileInputStream fileInputStream = new FileInputStream(file)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(objectKey)
                    .stream(fileInputStream, file.length(), -1)
                    .contentType(MimeTypeUtils.getContentType(extension))
                    .build());
        } catch (Exception e) {
            log.error("上传到MinIO失败: {}", originalFilename, e);
            throw new RuntimeException("文件上传失败", e);
        }

        FileMap fileMap = new FileMap();
        fileMap.setOldName(originalFilename);
        fileMap.setNewName(objectName);
        fileMap.setCreateTime(DateUtils.getNowDate());
        fileMap.setCreateBy(loginName);
        try {
            fileMapMapper.insertFileMap(fileMap);
        } catch (Exception sqlEx) {
            // putObject 已成功但 DB 登记失败：补偿删除 MinIO 对象，避免无引用孤儿；删除失败仅告警
            try {
                minioClient.removeObject(RemoveObjectArgs.builder()
                        .bucket(minioConfig.getBucketName())
                        .object(objectKey)
                        .build());
            } catch (Exception removeEx) {
                log.error("补偿删除MinIO对象失败，可能产生孤儿对象: {}", objectKey, removeEx);
            }
            throw new RuntimeException("文件登记失败", sqlEx);
        }
        return fileMap;
    }

    @Override
    public byte[] handleFileDownload(Long id) {
        try {
            FileMap fileMap = fileMapMapper.selectFileMapById(id);
            if (fileMap == null) {
                throw new RuntimeException("文件不存在");
            }

            // 使用try-with-resources确保流被关闭
            try (
                    InputStream stream = openFileStream(fileMap.getNewName());
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                // 将InputStream转换为byte数组
                int nRead;
                byte[] data = new byte[16384];
                while ((nRead = stream.read(data, 0, data.length)) != -1) {
                    buffer.write(data, 0, nRead);
                }
                buffer.flush();
                return buffer.toByteArray();
            }
        } catch (Exception e) {
            throw new RuntimeException("文件下载失败", e);
        }
    }

    @Override
    public byte[] handleBatchFileDownload(Long[] ids) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
                ZipOutputStream zos = new ZipOutputStream(baos)) {

            for (Long id : ids) {
                FileMap fileMap = fileMapMapper.selectFileMapById(id);
                if (fileMap == null) {
                    continue;
                }

                // 从MinIO获取文件并确保流被关闭
                try (InputStream stream = openFileStream(fileMap.getNewName())) {

                    // 添加到ZIP
                    ZipEntry entry = new ZipEntry(fileMap.getOldName());
                    zos.putNextEntry(entry);

                    // 复制数据
                    byte[] buffer = new byte[16384];
                    int len;
                    while ((len = stream.read(buffer)) > 0) {
                        zos.write(buffer, 0, len);
                    }
                    zos.closeEntry();
                }
            }
            zos.finish();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("批量下载文件失败", e);
        }
    }

    @Override
    public FileMap copyFile(Long id) {
        InputStream sourceStream = null;
        try {
            // 查询源文件信息
            FileMap sourceFile = fileMapMapper.selectFileMapById(id);
            if (sourceFile == null) {
                throw new RuntimeException("源文件不存在");
            }

            // 从MinIO获取源文件
            sourceStream = minioClient.getObject(GetObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(sourceFile.getNewName().substring(0,2)+"/"+sourceFile.getNewName())
                    .build());

            // 准备新文件信息
            String originalFilename = sourceFile.getOldName();
            String extension = FilenameUtils.getExtension(originalFilename);

            // 修改文件名，添加"副本"后缀
            String filenameWithoutExt = FilenameUtils.removeExtension(originalFilename);
            String newOriginalFilename = filenameWithoutExt + " - 副本." + extension;

            // 使用新的UUID作为复制文件的文件名
            String uuid = UUID.randomUUID().toString().replace("-", "");

            // 构建新的文件名，包含路径
            String newObjectName = uuid + "." + extension;

            // 上传复制的文件到MinIO
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioConfig.getBucketName())
                    .object(newObjectName.substring(0,2)+"/"+uuid+"."+extension)
                    .stream(sourceStream, -1, 10485760)
                    .contentType("application/octet-stream")
                    .build());

            // 获取当前登录用户
            String loginName = ShiroUtils.getLoginName();
            if (loginName == null || loginName.isEmpty()) {
                loginName = "system";
            }

            // 创建新的文件记录
            FileMap newFile = new FileMap();
            newFile.setOldName(newOriginalFilename); // 使用添加了"副本"的文件名
            newFile.setNewName(newObjectName);
            newFile.setCreateTime(DateUtils.getNowDate());
            newFile.setCreateBy(loginName);
            fileMapMapper.insertFileMap(newFile);

            return newFile;
        } catch (Exception e) {
            throw new RuntimeException("复制文件失败", e);
        } finally {
            // 确保输入流关闭
            if (sourceStream != null) {
                try {
                    sourceStream.close();
                } catch (Exception e) {
                    // 记录关闭流失败但不抛出异常
                }
            }
        }
    }

    @Override
    public byte[] handleFileDownloadByNewName(String newName) {
        try (
                InputStream stream = openFileStream(newName);
                ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            // 将InputStream转换为byte数组
            int nRead;
            byte[] data = new byte[16384];
            while ((nRead = stream.read(data, 0, data.length)) != -1) {
                buffer.write(data, 0, nRead);
            }
            buffer.flush();
            return buffer.toByteArray();
        } catch (Exception e) {
            log.error("文件下载失败", e);
            return null;
        }
    }

    public void streamFileDownloadByNewName(String newName, ServletOutputStream outputStream) {
        try (InputStream inputStream = openFileStream(newName)) {

            // 流式复制，使用缓冲区
            byte[] buffer = new byte[8192]; // 8KB缓冲区
            int bytesRead;

            while ((bytesRead = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, bytesRead);
                outputStream.flush(); // 及时刷新输出流
            }

        } catch (Exception e) {
            throw new RuntimeException("文件下载失败", e);
        }
    }

    @Override
    public FileMap selectFileMapByNewName(String newName) {
        // 创建查询条件
        FileMap fileMap = new FileMap();
        fileMap.setNewName(newName);
        List<FileMap> list = fileMapMapper.selectFileMapList(fileMap);

        // 返回第一个匹配的结果
        return list != null && !list.isEmpty() ? list.get(0) : null;
    }

    @Override
    public List<FileMap> selectBiObjectPhotoList(Long biObjectId) {
        List<BiObject> biObjects = biObjectMapper.selectBiObjectAndChildren(biObjectId);
        List<Long> biObjectIds = biObjects.stream().map(biObject -> biObject.getId()).toList();

        List<Map<String, Object>> imageMap = getImage(biObjectIds, "biObject");

        return imageMap.stream()
                .filter(image -> image.get("type").equals(8))
                .map(image -> (FileMap) image.get("fileMap"))
                .toList();
    }

    @Override
    public List<Map<String, Object>> getImage(List<Long> ids, String name) {
        List<Attachment> attachments = attachmentService.getAttachmentBySubjectIds(ids).stream().filter(e->e.getName().startsWith(name)).toList();

        // 转换为前端需要的格式
        List<Map<String, Object>> result = new ArrayList<>();
        for (Attachment attachment : attachments) {
            Map<String, Object> map = new HashMap<>();
            map.put("id", attachment.getId());
            map.put("fileName", attachment.getName().split("_")[1]);
            FileMap fileMap = selectFileMapById(attachment.getMinioId());
            if(fileMap == null) continue;
            String s = fileMap.getNewName();
            String url = buildFileUrl(s);
            fileMap.setAttachmentRemark(attachment.getRemark());
            fileMap.setUrl(url);
            fileMap.setSubjectId(attachment.getSubjectId());
            map.put("fileMap", fileMap);
            // 根据文件后缀判断是否为图片
            if (!isImageFile(attachment.getName()))
                continue;
            map.put("type", attachment.getType());
            result.add(map);
        }
        return result;
    }

    @Override
    public List<Map<String, Object>> getImage(Long id, String name) {
        List<Attachment> attachments = attachmentService.getAttachmentList(id).stream().filter(e->e.getName().startsWith(name)).toList();

        // 转换为前端需要的格式
        List<Map<String, Object>> result = new ArrayList<>();
        for (Attachment attachment : attachments) {
            Map<String, Object> map = new HashMap<>();
            map.put("id", attachment.getId());
            map.put("fileName", attachment.getName().split("_")[1]);
            FileMap fileMap = selectFileMapById(attachment.getMinioId());
            if(fileMap == null) continue;
            String s = fileMap.getNewName();
            String url = buildFileUrl(s);
            fileMap.setUrl(url);
            map.put("fileMap", fileMap);
            // 根据文件后缀判断是否为图片
            if (!isImageFile(attachment.getName()))
                continue;
            map.put("type", attachment.getType());
            result.add(map);
        }
        return result;
    }

    @Override
    public boolean isImageFile(String fileName) {
        if (StringUtils.isBlank(fileName)) {
            return false;
        }
        String extension = fileName.toLowerCase();
        return extension.endsWith(".jpg") ||
                extension.endsWith(".jpeg") ||
                extension.endsWith(".png") ||
                extension.endsWith(".gif") ||
                extension.endsWith(".webp");
    }

    @Override
    public void handleBiObjectAttachment(MultipartFile[] files, Long biObjectId, int type, List<String> informations) {
        if(files == null){
            return;
        }

        for (int i = 0; i < files.length; i++) {
            MultipartFile file = files[i];
            String information = (informations != null && i < informations.size()) ? informations.get(i) : null;
            
            FileMap fileMap = handleFileUpload(file);
            Attachment attachment = new Attachment();

            try {
                // 缩略图
                MultipartFile thumbnailFile = null;
                thumbnailFile = createThumbnail(file, 1024,768, 0.5f);
                FileMap thumbnailFileMap = fileMapService.handleFileUpload(thumbnailFile);
                attachment.setThumbMinioId(Long.valueOf(thumbnailFileMap.getId()));
            } catch (Exception ex) {
                log.error("转化缩略图异常！" + ex.toString());
//                throw new RuntimeException("转化缩略图异常！");
            }

            attachment.setMinioId(Long.valueOf(fileMap.getId()));
            attachment.setName("biObject_"+fileMap.getOldName());
            attachment.setSubjectId(biObjectId);
            attachment.setType(type);
            if (information != null) {
                attachment.setRemark(information);
            }
            attachmentService.insertAttachment(attachment);
        }
    }

    /**
     * 批量查询文件管理
     *
     * @param ids 文件管理主键列表
     * @return 文件管理集合
     */
    @Override
    public List<FileMap> selectFileMapByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }
        return fileMapMapper.selectFileMapByIds(ids);
    }

    /** MinIO 对象 key：与上传时 objectName.substring(0,2)+"/"+objectName 保持一致 */
    private static String toMinioObjectKey(String newName) {
        if (newName == null || newName.length() < 2) {
            return newName;
        }
        return newName.substring(0, 2) + "/" + newName;
    }


    private static boolean isOssNewName(String newName) {
        return newName != null && newName.startsWith(OSS_NEW_NAME_PREFIX);
    }

    private static String extractOssObjectKey(String newName) {
        return newName.substring(OSS_NEW_NAME_PREFIX.length());
    }

    private String buildFileUrl(String newName) {
        if (isOssNewName(newName)) {
            return buildOssUrl(extractOssObjectKey(newName), false);
        }
        return minioConfig.getUrl() + "/" + minioConfig.getBucketName() + "/" + toMinioObjectKey(newName);
    }

    private InputStream openFileStream(String newName) throws Exception {
        if (isOssNewName(newName)) {
            String urlStr = buildOssUrl(extractOssObjectKey(newName), ossUseInternalEndpoint);
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw new IOException("从 OSS 读取文件失败，HTTP " + code + ": " + urlStr);
            }
            return conn.getInputStream();
        }
        return minioClient.getObject(GetObjectArgs.builder()
                .bucket(minioConfig.getBucketName())
                .object(toMinioObjectKey(newName))
                .build());
    }

    private String buildOssUrl(String objectKey, boolean internal) {
        if (!internal && StringUtils.isNotBlank(ossPublicUrlPrefix)) {
            String base = ossPublicUrlPrefix.trim();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + "/" + objectKey;
        }
        String ep = (internal && StringUtils.isNotBlank(ossInternalEndpoint) ? ossInternalEndpoint : ossEndpoint).trim();
        int schemeIdx = ep.indexOf("://");
        String scheme = schemeIdx >= 0 ? ep.substring(0, schemeIdx + 3) : "https://";
        String host = schemeIdx >= 0 ? ep.substring(schemeIdx + 3) : ep;
        while (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }
        if (StringUtils.isBlank(ossBucketName)) {
            throw new IllegalStateException("OSS V2 bucket-name 未配置，请检查 oss.v2-attachment.bucket-name");
        }
        return scheme + ossBucketName.trim() + "." + host + "/" + objectKey;
    }
}
