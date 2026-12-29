package edu.whut.cs.bi.api.service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.api.vo.PropertyTreeVo;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Property;
import com.ruoyi.system.mapper.SysDictDataMapper;
import com.ruoyi.common.core.domain.entity.SysDictData;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.PropertyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AppBridgeCardService {
    private static final String NO_CARD = "未找到该桥梁的桥梁卡片";
    // 对齐现有桥梁模板和任务列表使用的属性名称。
    private static final List<List<String>> SECTIONS = List.of(
            List.of("行政识别数据", "桥梁所处行政区划代码", "路线编号", "路线名称", "路线等级", "桥梁编号", "桥梁名称",
                    "桥位桩号", "功能类型", "被跨越道路（通道）名称", "被跨越道路（通道）桩号", "设计荷载", "桥梁坡度",
                    "桥梁平曲线半径", "建成时间", "设计单位", "施工单位", "监理单位", "业主单位", "管养单位"),
            List.of("桥梁技术指标", "桥梁全长(m)", "桥面总宽(m)", "车道宽度(m)", "人行道宽度(m)", "护栏或防撞墙高度(m)",
                    "中央分隔带宽度(m)", "桥面标准净空(m)", "桥面实际净空(m)", "桥下通航等级及标准净空", "桥下实际净空(m)",
                    "引道总宽(m)", "引道线形或曲线半径", "设计洪水频率及其水位", "历史洪水位", "设计地震动峰值加速度系数", "桥面高程(m)"),
            List.of("桥梁结构信息", "跨径组合", "结构体系", "主梁", "主拱圈", "桥塔", "拱上建筑", "主缆", "斜拉索", "吊杆",
                    "系杆", "桥面铺装", "伸缩缝", "人行道、路缘", "栏杆、护栏", "照明、标志", "桥台", "桥墩", "锥坡、护坡",
                    "翼墙、耳墙", "基础", "锚碇", "支座", "桥梁防撞设施", "航标及排水系统", "调治构造物"),
            List.of("桥梁档案资料", "设计图纸", "设计文件", "竣工图纸", "施工文件", "验收文件", "行政审批文件", "定期检查资料",
                    "特殊检查资料", "历次维修、加固资料", "其他档案", "档案形式", "建档时间"),
            List.of("桥梁检测评定历史", "评定时间1", "检测类别1", "评定结果1", "处治对策1", "下次检测时间1",
                    "评定时间2", "检测类别2", "评定结果2", "处治对策2", "下次检测时间2",
                    "评定时间3", "检测类别3", "评定结果3", "处治对策3", "下次检测时间3"),
            List.of("养护处治记录", "时间（段）", "处治类别", "处治原因", "处治范围", "工程费用(万元)", "经费来源", "处治质量评定",
                    "建设单位", "设计单位", "施工单位", "监理单位"),
            List.of("其他", "需要说明的事项", "桥梁正面照", "桥梁立面照", "桥梁工程师", "填卡人", "填卡日期")
    );

    private final AppBuildingMapper appMapper;
    private final BuildingMapper buildings;
    private final PropertyMapper properties;
    private final AppCardPhotoService photos;
    private final SysDictDataMapper dictionaries;

    public record Edit(Long id, String value) {}

    @Transactional
    public Long createEmptyCard(String name, String lineName, String user) {
        Property root = node(name, null, 1, user);
        insertNode(root);
        List<Property> fields = new ArrayList<>();
        int order = 1;
        for (List<String> section : SECTIONS) {
            Property group = node(section.get(0), root, order++, user);
            insertNode(group);
            for (int i = 1; i < section.size(); i++) {
                Property field = node(section.get(i), group, i, user);
                if ("路线名称".equals(field.getName())) {
                    field.setValue(lineName);
                } else if ("桥梁名称".equals(field.getName())) {
                    field.setValue(name);
                }
                fields.add(field);
            }
        }
        if (appMapper.insertCardFields(fields) != fields.size()) {
            throw new ServiceException("创建桥梁卡片失败");
        }
        return root.getId();
    }

    private static Property node(String name, Property parent, int order, String user) {
        Property node = new Property();
        node.setName(name);
        node.setOrderNum(order);
        node.setCreateBy(user);
        node.setCreateTime(new Date());
        node.setAncestors(parent == null ? "0" : parent.getAncestors() + "," + parent.getId());
        if (parent != null) {
            node.setParentId(parent.getId());
        }
        return node;
    }

    private void insertNode(Property node) {
        if (properties.insertProperty(node) != 1 || node.getId() == null) {
            throw new ServiceException("创建桥梁卡片失败");
        }
    }

    @Transactional(readOnly = true)
    public PropertyTreeVo get(Long id) {
        Building bridge = requireBuilding(buildings.selectBuildingById(id));
        requireGroup(bridge);
        PropertyTreeVo result = new PropertyTreeVo();
        result.setImages(photos.images(id));
        if (bridge.getRootPropertyId() == null || bridge.getRootPropertyId() <= 0) {
            return result;
        }
        try {
            result.setProperty(loadCard(bridge.getRootPropertyId()).get(bridge.getRootPropertyId()));
        } catch (ServiceException ex) {
            if (!NO_CARD.equals(ex.getMessage())) {
                throw ex;
            }
        }
        return result;
    }

    @Transactional
    public Long create(Long id) {
        Building bridge = requireBuilding(appMapper.lockBuilding(id));
        requireGroup(bridge);
        if (bridge.getRootPropertyId() != null && bridge.getRootPropertyId() > 0) {
            try {
                loadCard(bridge.getRootPropertyId());
                return bridge.getRootPropertyId();
            } catch (ServiceException ex) {
                if (!NO_CARD.equals(ex.getMessage())) {
                    throw ex;
                }
            }
        }
        String user = ShiroUtils.getLoginName();
        Long rootId = createEmptyCard(bridge.getName(), lineName(bridge.getLine()), user);
        Building update = new Building();
        update.setId(bridge.getId());
        update.setRootPropertyId(rootId);
        update.setUpdateBy(user);
        update.setUpdateTime(new Date());
        if (buildings.updateBuilding(update) != 1) {
            throw new ServiceException("创建桥梁卡片失败");
        }
        syncLeftPhotos(bridge.getId(), rootId);
        return rootId;
    }

    public boolean hasBusinessData(Building bridge) {
        if (bridge == null || bridge.getRootPropertyId() == null || bridge.getRootPropertyId() <= 0) {
            return false;
        }
        try {
            for (Property field : loadCard(bridge.getRootPropertyId()).values()) {
                if (!field.getChildren().isEmpty() || field.getId().equals(bridge.getRootPropertyId())) {
                    continue;
                }
                if ("路线名称".equals(field.getName()) || "桥梁名称".equals(field.getName())) {
                    continue;
                }
                if (field.getValue() != null && !field.getValue().isBlank()) {
                    return true;
                }
            }
            return false;
        } catch (ServiceException ex) {
            return false;
        }
    }

    @Transactional
    public int save(Long id, List<Edit> edits) {
        Building bridge = requireBuilding(appMapper.lockBuilding(id));
        Map<Long, Property> nodes = loadCard(cardRoot(bridge));
        Map<Long, String> values = new LinkedHashMap<>();
        for (Edit edit : edits) {
            Property field = edit == null ? null : nodes.get(edit.id());
            if (field == null) {
                throw new ServiceException("存在不属于该桥梁卡片的属性");
            }
            if (field.getId().equals(bridge.getRootPropertyId()) || !field.getChildren().isEmpty()
                    || AppCardPhotoService.isPhotoField(field.getName())) {
                throw new ServiceException("只能提交卡片中的可编辑文字属性");
            }
            values.put(edit.id(), Objects.toString(edit.value(), ""));
        }
        List<Property> changed = new ArrayList<>();
        values.forEach((key, value) -> {
            Property field = nodes.get(key);
            if (!value.equals(field.getValue())) {
                field.setValue(value);
                changed.add(field);
            }
        });
        return update(changed);
    }

    private int update(List<Property> changed) {
        if (changed.isEmpty()) {
            return 0;
        }
        int count = appMapper.updateCardValues(changed, ShiroUtils.getLoginName());
        if (count != changed.size()) {
            throw new ServiceException("桥梁卡片已变更，请重新查询后提交");
        }
        return count;
    }

    private static Building requireBuilding(Building bridge) {
        if (bridge == null) {
            throw new ServiceException("未找到该桥梁");
        }
        return bridge;
    }

    private static void requireGroup(Building bridge) {
        if (!"0".equals(bridge.getIsLeaf())) {
            throw new ServiceException("请使用组合桥 ID 读写桥梁卡片");
        }
    }

    private static Long cardRoot(Building bridge) {
        requireGroup(bridge);
        return bridge.getRootPropertyId();
    }

    private String lineName(String line) {
        if (line == null || line.isBlank()) {
            return "";
        }
        for (SysDictData item : dictionaries.selectDictDataByType("bi_buildeing_line")) {
            if (line.equals(item.getDictValue()) && item.getDictLabel() != null && !item.getDictLabel().isBlank()) {
                return item.getDictLabel();
            }
        }
        return line;
    }

    private void syncLeftPhotos(Long buildingId, Long rootId) {
        Map<String, List<String>> images = photos.images(buildingId);
        List<Property> changed = new ArrayList<>();
        for (Property field : loadCard(rootId).values()) {
            if (!field.getChildren().isEmpty() || field.getId().equals(rootId)) {
                continue;
            }
            String url = null;
            if (AppCardPhotoService.matchesLeftField(field.getName(), "front")) {
                url = images.get("newfront").get(0);
            } else if (AppCardPhotoService.matchesLeftField(field.getName(), "side")) {
                url = images.get("newside").get(0);
            }
            if (url != null && !url.isBlank() && !url.equals(field.getValue())) {
                field.setValue(url);
                changed.add(field);
            }
        }
        update(changed);
    }

    // 一次查询整棵树，查询和提交使用同一套属性归属判断。禁止空根 ID 触发全表查询。
    private Map<Long, Property> loadCard(Long rootId) {
        if (rootId == null || rootId <= 0) {
            throw new ServiceException(NO_CARD);
        }
        Property query = new Property();
        query.setId(rootId);
        Map<Long, Property> nodes = new HashMap<>();
        for (Property node : properties.selectPropertyList(query)) {
            node.setChildren(new ArrayList<>());
            node.setValue(Objects.toString(node.getValue(), ""));
            nodes.put(node.getId(), node);
        }
        if (!nodes.containsKey(rootId)) {
            throw new ServiceException(NO_CARD);
        }
        for (Property node : nodes.values()) {
            Property parent = nodes.get(node.getParentId());
            if (parent != null && !node.getId().equals(rootId)) {
                parent.getChildren().add(node);
            }
        }
        Comparator<Property> order = Comparator.comparing(Property::getOrderNum, Comparator.nullsLast(Integer::compareTo))
                .thenComparing(Property::getId);
        nodes.values().forEach(node -> node.getChildren().sort(order));
        return nodes;
    }

    @Transactional(readOnly = true)
    public Map<String, List<String>> images(Long id) {
        requireBuilding(buildings.selectBuildingById(id));
        return photos.images(id);
    }

    @Transactional
    public String upload(Long id, String kind, String index, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ServiceException("请选择要上传的照片");
        }
        return changePhoto(id, kind, index, file);
    }

    @Transactional
    public void deletePhoto(Long id, String kind, String index) {
        changePhoto(id, kind, index, null);
    }

    private String changePhoto(Long id, String kind, String index, MultipartFile file) {
        Building bridge = requireBuilding(appMapper.lockBuilding(id));
        // 照片按桥独立存储。子桥不能通过照片接口改写父桥卡片。
        List<Property> fields = new ArrayList<>();
        if ("0".equals(bridge.getIsLeaf()) && "0".equals(index) && bridge.getRootPropertyId() != null) {
            for (Property field : loadCard(bridge.getRootPropertyId()).values()) {
                if (field.getChildren().isEmpty() && !field.getId().equals(bridge.getRootPropertyId())
                        && AppCardPhotoService.matchesLeftField(field.getName(), kind)) {
                    fields.add(field);
                }
            }
        }
        String url = photos.replace(id, kind, index, file);
        fields.removeIf(field -> url.equals(field.getValue()));
        fields.forEach(field -> field.setValue(url));
        update(fields);
        return url;
    }
}
