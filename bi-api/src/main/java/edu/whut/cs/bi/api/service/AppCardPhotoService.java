package edu.whut.cs.bi.api.service;

import com.ruoyi.common.exception.ServiceException;
import edu.whut.cs.bi.biz.config.MinioConfig;
import edu.whut.cs.bi.biz.domain.Attachment;
import edu.whut.cs.bi.biz.domain.FileMap;
import edu.whut.cs.bi.biz.mapper.AttachmentMapper;
import edu.whut.cs.bi.biz.service.AttachmentService;
import edu.whut.cs.bi.biz.service.IFileMapService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class AppCardPhotoService {
    private static final Pattern SLOT = Pattern.compile("^[01]_(newfront|newside)_");
    private static final Set<String> FRONT = Set.of("桥梁正面照", "桥梁正面照0", "左幅桥梁正面照", "正面照");
    private static final Set<String> SIDE = Set.of("桥梁立面照", "桥梁立面照0", "左幅桥梁立面照", "立面照");
    private static final Set<String> OTHER_PHOTOS = Set.of("右幅桥梁正面照", "右幅桥梁立面照", "桥梁正面照1", "桥梁立面照1",
            "桥梁总体照片", "桥梁总体照片2", "桥梁正面照片", "桥梁正面照片2");

    private final AttachmentMapper attachments;
    private final AttachmentService attachmentService;
    private final IFileMapService files;
    private final MinioConfig minio;
    private final ApplicationEventPublisher events;

    static boolean matchesLeftField(String name, String kind) {
        return ("front".equals(kind) ? FRONT : SIDE).contains(name);
    }

    static boolean isPhotoField(String name) {
        return FRONT.contains(name) || SIDE.contains(name) || OTHER_PHOTOS.contains(name);
    }

    private List<Attachment> slots(Long id) {
        return attachments.selectBySubjectId(id).stream()
                .filter(a -> Integer.valueOf(6).equals(a.getType()) && a.getName() != null
                        && SLOT.matcher(a.getName()).find())
                .sorted(Comparator.comparing(Attachment::getId))
                .toList();
    }

    Map<String, List<String>> images(Long id) {
        Map<String, List<String>> images = Map.of("newfront", Arrays.asList("", ""), "newside", Arrays.asList("", ""));
        List<Attachment> slots = slots(id);
        List<Long> ids = slots.stream().map(Attachment::getMinioId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return images;
        }
        Map<Long, String> urls = new HashMap<>();
        for (FileMap file : files.selectFileMapByIds(ids)) {
            if (file.getNewName() != null && file.getNewName().length() >= 2) {
                urls.put(file.getId().longValue(), url(file));
            }
        }
        for (Attachment slot : slots) {
            String[] parts = slot.getName().split("_", 3);
            String url = urls.get(slot.getMinioId());
            if (url != null) {
                images.get(parts[1]).set(Integer.parseInt(parts[0]), url);
            }
        }
        return images;
    }

    private String url(FileMap file) {
        String key = file.getNewName();
        return minio.getUrl().replaceAll("/+$", "") + "/" + minio.getBucketName()
                + "/" + key.substring(0, 2) + "/" + key;
    }

    // 调用方已持有当前桥梁行锁，避免并发请求给同一槽位插入两条附件。
    String replace(Long id, String kind, String index, MultipartFile file) {
        if (!"front".equals(kind) && !"side".equals(kind)) {
            throw new ServiceException("照片类型不正确");
        }
        if (!"0".equals(index) && !"1".equals(index)) {
            throw new ServiceException("照片位置不正确");
        }
        String prefix = index + "_new" + kind + "_";
        List<Attachment> previous = slots(id);
        String url = "";
        if (file != null) {
            if (!files.isImageFile(file.getOriginalFilename())) {
                throw new ServiceException("请选择有效的图片文件");
            }
            FileMap uploaded = files.handleFileUpload(file);
            url = url(uploaded);
            Attachment photo = new Attachment();
            photo.setName(prefix + uploaded.getNewName());
            photo.setSubjectId(id);
            photo.setType(6);
            photo.setMinioId(uploaded.getId().longValue());
            attachmentService.insertAttachment(photo);
            if (photo.getId() == null) {
                throw new ServiceException("保存照片失败");
            }
        }
        for (Attachment old : previous) {
            if (old.getName().startsWith(prefix)) {
                if (attachments.deleteById(old.getId()) != 1) {
                    throw new ServiceException("照片已变更，请重新查询后操作");
                }
                if (old.getMinioId() != null) {
                    events.publishEvent(new RemovedPhoto(old.getMinioId()));
                }
            }
        }
        return url;
    }

    record RemovedPhoto(Long fileId) {}

    // 仅在附件与卡片都提交后清理旧文件，避免事务回滚时旧照片失效。
    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void cleanUp(RemovedPhoto removed) {
        try {
            if (attachments.selectAttachmentByMinio(List.of(removed.fileId())).isEmpty()) {
                files.deleteFileMapById(removed.fileId());
            }
        } catch (RuntimeException ex) {
            log.warn("清理已替换的桥梁照片失败，文件 ID={}", removed.fileId(), ex);
        }
    }
}
