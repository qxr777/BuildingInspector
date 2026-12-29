package edu.whut.cs.bi.api.service;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.core.domain.entity.SysDictData;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.system.mapper.SysDictDataMapper;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.BiTemplateObject;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.service.IBiObjectService;
import edu.whut.cs.bi.biz.service.IBiTemplateObjectService;
import edu.whut.cs.bi.biz.service.IBuildingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Collator;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AppBuildingService {
    private final AppBuildingMapper appMapper;
    private final BuildingMapper buildings;
    private final SysDictDataMapper dictionaries;
    private final IBiObjectService objects;
    private final IBuildingService buildingService;
    private final IBiTemplateObjectService templates;
    private final AppBridgeCardService cards;

    public record Line(String line, String name) {}
    public record Area(String area, String name) {}
    public record Template(Long id, String name) {}
    public record DeleteCheck(boolean hasTask, boolean hasCard, boolean hasPhotos, boolean hasComponents,
                              boolean hasDiseases, boolean hasProjects) {}

    // 仅支持一层评定单元。拒绝客户端传入 isLeaf、parentId、数量或嵌套子桥等额外字段。
    public record Child(String name, Long templateId) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的子桥字段：" + key);
        }
    }
    public record RenameChild(Long id, String name) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的评定单元字段：" + key);
        }
    }
    public record CreateRequest(String area, String line, String name, List<Child> children) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的桥梁字段：" + key);
        }
    }
    public record AppendRequest(List<Child> children) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的追加字段：" + key);
        }
    }
    public record RenameRequest(List<RenameChild> children) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的改名字段：" + key);
        }
    }
    public record Bridge(Long id, String name, String area, String line, String isLeaf, List<Bridge> children) {
        Bridge(Building b) {
            this(b.getId(), b.getName(), b.getArea(), b.getLine(), b.getIsLeaf(), new ArrayList<>());
        }
    }

    private Map<String, String> dictNames(String type) {
        Map<String, String> labels = new LinkedHashMap<>();
        List<SysDictData> rows = dictionaries.selectDictDataByType(type);
        if (rows == null) {
            return labels;
        }
        for (SysDictData d : rows) {
            if (d.getDictValue() != null && d.getDictLabel() != null && !d.getDictLabel().isBlank()) {
                labels.putIfAbsent(d.getDictValue(), d.getDictLabel());
            }
        }
        return labels;
    }

    private Map<String, String> lineNames() {
        return dictNames("bi_buildeing_line");
    }

    private Map<String, String> areaNames() {
        return dictNames("bi_building_area");
    }

    private static String dictCode(String input, Map<String, String> labels) {
        return labels.containsKey(input) ? input : labels.entrySet().stream()
                .filter(e -> input.equals(e.getValue())).map(Map.Entry::getKey).findFirst().orElse(input);
    }

    public List<Area> areas() {
        return areaNames().entrySet().stream()
                .map(e -> new Area(e.getKey(), e.getValue()))
                .toList();
    }

    public List<Line> lines() {
        Map<String, String> labels = lineNames();
        return appMapper.selectUsedLines().stream()
                .map(code -> new Line(code, labels.getOrDefault(code, code)))
                .sorted(Comparator.comparing(Line::name, Collator.getInstance(Locale.CHINA)).thenComparing(Line::line))
                .toList();
    }

    public List<Template> templates() {
        BiTemplateObject query = new BiTemplateObject();
        query.setParentId(0L);
        query.setStatus("0");
        return templates.selectBiTemplateObjectList(query).stream()
                .filter(item -> item.getId() != null && item.getName() != null && !item.getName().isBlank())
                .sorted(Comparator.comparing(BiTemplateObject::getOrderNum, Comparator.nullsLast(Integer::compareTo))
                        .thenComparing(BiTemplateObject::getId))
                .map(item -> new Template(item.getId(), item.getName()))
                .toList();
    }

    public List<Bridge> listByLine(String line, boolean exact) {
        List<Building> rows = appMapper.selectByLine(required(line, "请输入线路名称"), exact);
        Map<Long, Bridge> nodes = new HashMap<>();
        for (Building row : rows) {
            nodes.put(row.getId(), new Bridge(row));
        }
        List<Bridge> roots = new ArrayList<>();
        for (Building row : rows) {
            Bridge parent = nodes.get(row.getParentId());
            (parent == null ? roots : parent.children()).add(nodes.get(row.getId()));
        }
        return roots;
    }

    @Transactional
    public Bridge create(CreateRequest request) {
        String areaInput = required(request == null ? null : request.area(), "请选择片区");
        String input = required(request.line(), "请输入线路名称");
        String name = required(request.name(), "请输入桥梁名称");
        List<Child> children = requireChildren(request.children(), "请至少添加一座子桥");

        Map<String, String> labels = lineNames();
        String area = dictCode(areaInput, areaNames());
        String code = dictCode(input, labels);
        String user = ShiroUtils.getLoginName();
        validateChildren(children);
        Building parent = new Building();
        parent.setName(name);
        parent.setArea(area);
        parent.setLine(code);
        parent.setRouteName(labels.getOrDefault(code, code));
        insertGroup(parent, user);
        Bridge result = new Bridge(parent);
        result.children().addAll(insertChildren(parent, children, 0, user));
        return result;
    }

    @Transactional
    public List<Bridge> appendChildren(Long id, AppendRequest request) {
        List<Child> children = requireChildren(request == null ? null : request.children(), "请至少添加一座子桥");
        validateChildren(children);
        // 先锁父桥，再读取构件序号。同一组合桥的追加和整组删除按顺序执行。
        Building parent = appMapper.lockBuilding(id);
        if (parent == null) {
            throw new ServiceException("未找到该桥梁");
        }
        if (!"0".equals(parent.getIsLeaf())) {
            throw new ServiceException("只能给组合桥追加子桥");
        }
        if (parent.getArea() == null || parent.getArea().isBlank()) {
            throw new ServiceException("组合桥缺少片区，无法追加子桥");
        }
        if (parent.getLine() == null || parent.getLine().isBlank()) {
            throw new ServiceException("组合桥缺少线路，无法追加子桥");
        }
        Long rootId = parent.getRootObjectId();
        Integer order = rootId == null || rootId <= 0 ? null : appMapper.maxChildOrder(rootId);
        if (order == null) {
            throw new ServiceException("组合桥缺少有效构件根节点，无法追加子桥");
        }
        return insertChildren(parent, children, order, ShiroUtils.getLoginName());
    }

    @Transactional
    public void renameChildren(Long id, RenameRequest request) {
        if (request == null || request.children() == null || request.children().isEmpty()) {
            throw new ServiceException("请选择要修改的评定单元");
        }
        Building parent = appMapper.lockBuilding(id);
        if (parent == null) {
            throw new ServiceException("未找到该桥梁");
        }
        if (!"0".equals(parent.getIsLeaf())) {
            throw new ServiceException("只能修改该组合桥下的评定单元");
        }
        Map<Long, Building> current = new LinkedHashMap<>();
        if (parent.getRootObjectId() != null) {
            for (Building child : buildings.selectAllChildBridges(parent.getRootObjectId())) {
                current.put(child.getId(), child);
            }
        }
        Map<Long, String> names = new LinkedHashMap<>();
        Set<String> batch = new HashSet<>();
        for (RenameChild child : request.children()) {
            if (child == null || child.id() == null) {
                throw new ServiceException("请选择要修改的评定单元");
            }
            String name = required(child.name(), "请输入评定单元名称");
            Building existing = current.get(child.id());
            if (existing == null) {
                throw new ServiceException("只能修改该组合桥下的评定单元");
            }
            if (!batch.add(name)) {
                throw new ServiceException("该片区线路桥梁已存在");
            }
            names.put(child.id(), name);
        }
        String user = ShiroUtils.getLoginName();
        for (Map.Entry<Long, String> entry : names.entrySet()) {
            Building child = current.get(entry.getKey());
            String name = entry.getValue();
            if (name.equals(child.getName())) {
                continue;
            }
            ensureNameAvailable(parent.getArea(), parent.getLine(), name, List.of(child.getId(), parent.getId()));
            if (appMapper.updateBuildingName(child.getId(), name, user) != 1) {
                throw new ServiceException("修改评定单元失败");
            }
            if (child.getRootObjectId() != null) {
                BiObject root = new BiObject();
                root.setId(child.getRootObjectId());
                root.setName(name);
                objects.updateBiObject(root);
            }
        }
    }

    public DeleteCheck deleteCheck(Long id) {
        if (id == null) {
            throw new ServiceException("请选择要删除的桥梁");
        }
        Building bridge = buildings.selectBuildingById(id);
        if (bridge == null) {
            throw new ServiceException("未找到该桥梁");
        }
        List<Building> scope = scope(bridge);
        List<Long> ids = scope.stream().map(Building::getId).toList();
        List<Long> rootIds = scope.stream().map(Building::getRootObjectId).filter(Objects::nonNull).toList();
        boolean hasCard = scope.stream().anyMatch(cards::hasBusinessData);
        return new DeleteCheck(
                appMapper.findActiveTask(ids) != null,
                hasCard,
                appMapper.findPhoto(ids) != null,
                !rootIds.isEmpty() && appMapper.findComponent(rootIds) != null,
                appMapper.findDisease(ids) != null,
                appMapper.findProjectLink(ids) != null
        );
    }

    @Transactional
    public void delete(Long id) {
        if (id == null) {
            throw new ServiceException("请选择要删除的桥梁");
        }
        Building bridge = appMapper.lockBuilding(id);
        if (bridge == null) {
            throw new ServiceException("未找到该桥梁");
        }
        List<Long> ids = new ArrayList<>();
        ids.add(id);
        if ("0".equals(bridge.getIsLeaf()) && bridge.getRootObjectId() != null) {
            for (Building child : buildings.selectAllChildBridges(bridge.getRootObjectId())) {
                ids.add(child.getId());
            }
        } else if ("1".equals(bridge.getIsLeaf())) {
            Building parent = appMapper.selectParent(id);
            if (parent != null && parent.getRootObjectId() != null
                    && Optional.ofNullable(appMapper.countChildren(parent.getRootObjectId())).orElse(0) <= 1) {
                throw new ServiceException("组合桥至少保留一个评定单元");
            }
        }
        if (appMapper.findActiveTask(ids) != null) {
            throw new ServiceException("该桥梁已挂载到检测任务，不能删除");
        }
        // 原有管理端删除方法会同时删除任务。App 仅逻辑删除桥和构件树。
        if (buildings.deleteBuildingByIds(ids.stream().map(String::valueOf).toArray(String[]::new)) != ids.size()) {
            throw new ServiceException("删除桥梁失败");
        }
        if (bridge.getRootObjectId() != null) {
            appMapper.deleteObjectTree(bridge.getRootObjectId(), ShiroUtils.getLoginName());
        }
    }

    private List<Building> scope(Building bridge) {
        List<Building> scope = new ArrayList<>();
        scope.add(bridge);
        if ("0".equals(bridge.getIsLeaf()) && bridge.getRootObjectId() != null) {
            scope.addAll(buildings.selectAllChildBridges(bridge.getRootObjectId()));
        }
        return scope;
    }

    private static List<Child> requireChildren(List<Child> children, String emptyMessage) {
        if (children == null || children.isEmpty()) {
            throw new ServiceException(emptyMessage);
        }
        return children;
    }

    private static void validateChildren(List<Child> children) {
        Set<String> names = new LinkedHashSet<>();
        for (Child child : children) {
            String name = required(child == null ? null : child.name(), "请输入子桥名称");
            if (child.templateId() == null) {
                throw new ServiceException("请选择桥梁类型");
            }
            if (!names.add(name)) {
                throw new ServiceException("该片区线路桥梁已存在");
            }
        }
    }

    private List<Bridge> insertChildren(Building parent, List<Child> children, int order, String user) {
        List<Bridge> added = new ArrayList<>();
        for (Child child : children) {
            String name = child.name().strip();
            Building created = new Building();
            created.setName(name);
            created.setArea(parent.getArea());
            created.setLine(parent.getLine());
            created.setTemplateId(child.templateId());
            insertLeaf(created, parent, ++order, user);
            added.add(new Bridge(created));
        }
        return added;
    }

    private void insertGroup(Building bridge, String user) {
        ensureNameAvailable(bridge.getArea(), bridge.getLine(), bridge.getName(), List.of());
        BiObject root = new BiObject();
        root.setName(bridge.getName());
        root.setParentId(0L);
        root.setOrderNum(0);
        root.setStatus("0");
        root.setCreateBy(user);
        if (objects.insertBiObject(root) != 1 || root.getId() == null) {
            throw new ServiceException("创建桥梁构件根节点失败");
        }
        bridge.setRootObjectId(root.getId());
        bridge.setIsLeaf("0");
        bridge.setStatus("0");
        bridge.setCreateBy(user);
        bridge.setCreateTime(new Date());
        if (buildings.insertBuilding(bridge) != 1 || bridge.getId() == null) {
            throw new ServiceException("新增桥梁失败");
        }
    }

    private void insertLeaf(Building bridge, Building parent, int order, String user) {
        // 评定单元允许与所属组合桥同名，但不能与同线路其他桥梁或同组其他评定单元重名。
        ensureNameAvailable(bridge.getArea(), bridge.getLine(), bridge.getName(), List.of(parent.getId()));
        Long rootId;
        try {
            rootId = buildingService.createLeafComponentTree(bridge.getName(), bridge.getTemplateId(),
                    parent.getRootObjectId(), order);
        } catch (RuntimeException ex) {
            if (ex.getMessage() != null && ex.getMessage().startsWith("未找到指定模版")) {
                throw new ServiceException("未找到指定模版!");
            }
            throw ex;
        }
        if (rootId == null) {
            throw new ServiceException("创建桥梁构件根节点失败");
        }
        bridge.setRootObjectId(rootId);
        bridge.setIsLeaf("1");
        bridge.setStatus("0");
        bridge.setCreateBy(user);
        bridge.setCreateTime(new Date());
        if (buildings.insertBuilding(bridge) != 1 || bridge.getId() == null) {
            throw new ServiceException("新增桥梁失败");
        }
    }

    private void ensureNameAvailable(String area, String line, String name, List<Long> excludeIds) {
        if (appMapper.findDuplicate(area, line, name, excludeIds) != null) {
            throw new ServiceException("该片区线路桥梁已存在");
        }
    }

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ServiceException(message);
        }
        return value.strip();
    }
}
