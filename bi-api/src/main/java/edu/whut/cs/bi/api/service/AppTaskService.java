package edu.whut.cs.bi.api.service;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Project;
import edu.whut.cs.bi.biz.domain.Task;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.ProjectMapper;
import edu.whut.cs.bi.biz.service.ITaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AppTaskService {
    private final ProjectMapper projects;
    private final BuildingMapper buildings;
    private final AppBuildingMapper appMapper;
    private final ITaskService tasks;

    public record CreateRequest(Long projectId, Long buildingId) {
        @JsonAnySetter
        public void unsupported(String key, Object value) {
            throw new IllegalArgumentException("不支持的任务字段：" + key);
        }
    }

    public record Created(Long projectId, Long buildingId) {}

    @Transactional
    public Created create(CreateRequest request) {
        if (request == null || request.projectId() == null) {
            throw new ServiceException("请选择检测项目");
        }
        if (request.buildingId() == null) {
            throw new ServiceException("请选择桥梁");
        }
        Project project = projects.selectProjectById(request.projectId());
        if (project == null || "2".equals(project.getDelFlag()) || "1".equals(project.getDelFlag())) {
            throw new ServiceException("未找到该检测项目");
        }
        Building building = buildings.selectBuildingById(request.buildingId());
        if (building == null) {
            throw new ServiceException("未找到该桥梁");
        }
        if (!"1".equals(building.getIsLeaf())) {
            throw new ServiceException("请选择评定单元或单桥");
        }
        if (appMapper.findTaskInProject(request.projectId(), request.buildingId()) != null) {
            throw new ServiceException("该桥梁已在当前检测项目中");
        }
        Task task = new Task();
        task.setProjectId(request.projectId());
        task.setBuildingId(request.buildingId());
        task.setCreateBy(ShiroUtils.getLoginName());
        if (tasks.insertTask(task) < 1) {
            throw new ServiceException("新建检测任务失败");
        }
        return new Created(request.projectId(), request.buildingId());
    }
}
