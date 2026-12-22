package edu.whut.cs.bi.api.service;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.core.domain.entity.SysDictData;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.system.mapper.SysDictDataMapper;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.service.IBiObjectService;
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
    private final AppBridgeCardService cards;

    public record Line(String line, String name) {}
    // 仅支持一层子桥。拒绝客户端传入 isLeaf、parentId、数量或嵌套子桥等额外字段。
    public record Child(String name) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的子桥字段：" + key);
        }
    }
    public record CreateRequest(String line, String name, List<Child> children) {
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
    public record Bridge(Long id, String name, String line, String isLeaf, List<Bridge> children) {
        Bridge(Building b) {
            this(b.getId(), b.getName(), b.getLine(), b.getIsLeaf(), new ArrayList<>());
        }
    }

    private Map<String, String> lineNames() {
        Map<String, String> labels = new LinkedHashMap<>();
        for (SysDictData d : dictionaries.selectDictDataByType("bi_buildeing_line")) {
            if (d.getDictValue() != null && d.getDictLabel() != null && !d.getDictLabel().isBlank()) {
                labels.putIfAbsent(d.getDictValue(), d.getDictLabel());
            }
        }
        return labels;
    }

    public List<Line> lines() {
        Map<String, String> labels = lineNames();
        return appMapper.selectUsedLines().stream()
                .map(code -> new Line(code, labels.getOrDefault(code, code)))
                .sorted(Comparator.comparing(Line::name, Collator.getInstance(Locale.CHINA)).thenComparing(Line::line))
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
        String input = required(request == null ? null : request.line(), "请输入线路名称");
        String name = required(request.name(), "请输入桥梁名称");
        List<String> children = childNames(name, request.children());

        Map<String, String> labels = lineNames();
        String code = labels.containsKey(input) ? input : labels.entrySet().stream()
                .filter(e -> input.equals(e.getValue())).map(Map.Entry::getKey).findFirst().orElse(input);
        String user = ShiroUtils.getLoginName();
        Building parent = new Building();
        parent.setName(name);
        parent.setLine(code);
        parent.setRouteName(labels.getOrDefault(code, code));
        insert(parent, 0L, 0, user);
        Bridge result = new Bridge(parent);
        result.children().addAll(insertChildren(parent, children, 0, user));
        return result;
    }

    @Transactional
    public List<Bridge> appendChildren(Long id, AppendRequest request) {
        if (request == null || request.children() == null || request.children().isEmpty()) {
            throw new ServiceException("请至少添加一座子桥");
        }
        // 先锁父桥，再读取构件序号。同一组合桥的追加和整组删除按顺序执行。
        Building parent = appMapper.lockBuilding(id);
        if (parent == null) {
            throw new ServiceException("未找到该桥梁");
        }
        if (!"0".equals(parent.getIsLeaf())) {
            throw new ServiceException("只能给组合桥追加子桥");
        }
        if (parent.getLine() == null || parent.getLine().isBlank()) {
            throw new ServiceException("组合桥缺少线路，无法追加子桥");
        }
        List<String> names = childNames(parent.getName(), request.children());
        Long rootId = parent.getRootObjectId();
        Integer order = rootId == null || rootId <= 0 ? null : appMapper.maxChildOrder(rootId);
        if (order == null) {
            throw new ServiceException("组合桥缺少有效构件根节点，无法追加子桥");
        }
        return insertChildren(parent, names, order, ShiroUtils.getLoginName());
    }

    private static List<String> childNames(String parentName, List<Child> children) {
        if (children == null) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Child child : children) {
            String name = required(child == null ? null : child.name(), "请输入子桥名称");
            if (name.equals(parentName) || !names.add(name)) {
                throw new ServiceException("该片区线路桥梁已存在");
            }
        }
        return new ArrayList<>(names);
    }

    private List<Bridge> insertChildren(Building parent, List<String> names, int order, String user) {
        List<Bridge> added = new ArrayList<>();
        for (String name : names) {
            Building child = new Building();
            child.setName(name);
            child.setLine(parent.getLine());
            insert(child, parent.getRootObjectId(), ++order, user);
            added.add(new Bridge(child));
        }
        return added;
    }

    private void insert(Building bridge, long parentObjectId, int order, String user) {
        if (appMapper.findDuplicate(bridge.getLine(), bridge.getName()) != null) {
            throw new ServiceException("该片区线路桥梁已存在");
        }

        // App 不指定构件模板。桥幅也需要独立根节点，父子关系保存在 bi_object.parent_id。
        BiObject root = new BiObject();
        root.setName(bridge.getName());
        root.setParentId(parentObjectId);
        root.setOrderNum(order);
        root.setStatus("0");
        root.setCreateBy(user);
        if (objects.insertBiObject(root) != 1 || root.getId() == null) {
            throw new ServiceException("创建桥梁构件根节点失败");
        }
        bridge.setRootObjectId(root.getId());
        bridge.setIsLeaf(parentObjectId == 0L ? "0" : "1");
        bridge.setStatus("0");
        bridge.setCreateBy(user);
        bridge.setCreateTime(new Date());
        if (parentObjectId == 0L) {
            bridge.setRootPropertyId(cards.createEmptyCard(bridge.getName(), bridge.getRouteName(), user));
        }
        if (buildings.insertBuilding(bridge) != 1 || bridge.getId() == null) {
            throw new ServiceException("新增桥梁失败");
        }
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

    private static String required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ServiceException(message);
        }
        return value.strip();
    }
}
