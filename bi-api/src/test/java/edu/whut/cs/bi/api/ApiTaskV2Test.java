package edu.whut.cs.bi.api;

import com.ruoyi.common.core.domain.entity.SysUser;
import edu.whut.cs.bi.api.controller.ApiTaskV2Controller;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.api.service.AppTaskService;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Project;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.ProjectMapper;
import edu.whut.cs.bi.biz.service.ITaskService;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class ApiTaskV2Test {
    private final ProjectMapper projects = mock(ProjectMapper.class);
    private final BuildingMapper buildings = mock(BuildingMapper.class);
    private final AppBuildingMapper app = mock(AppBuildingMapper.class);
    private final ITaskService tasks = mock(ITaskService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        Subject subject = mock(Subject.class);
        SysUser user = new SysUser();
        user.setLoginName("tester");
        when(subject.getPrincipal()).thenReturn(user);
        ThreadContext.bind(subject);
        when(app.findTaskInProject(any(), any())).thenReturn(null);
        mvc = MockMvcBuilders.standaloneSetup(new ApiTaskV2Controller(
                new AppTaskService(projects, buildings, app, tasks))).build();
    }

    @AfterEach
    void unbind() {
        ThreadContext.unbindSubject();
    }

    @Test
    void createsTaskOnlyForEvaluationUnit() throws Exception {
        Project project = new Project();
        project.setId(3001L);
        project.setDelFlag("0");
        Building unit = new Building();
        unit.setId(1002L);
        unit.setIsLeaf("1");
        when(projects.selectProjectById(3001L)).thenReturn(project);
        when(buildings.selectBuildingById(1002L)).thenReturn(unit);
        when(tasks.insertTask(any())).thenReturn(1);

        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingId":1002}
                """)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.projectId").value(3001))
                .andExpect(jsonPath("$.data.buildingId").value(1002));

        Building group = new Building();
        group.setId(1001L);
        group.setIsLeaf("0");
        when(buildings.selectBuildingById(1001L)).thenReturn(group);
        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingId":1001}
                """)).andExpect(jsonPath("$.msg").value("请选择评定单元或单桥"));

        when(app.findTaskInProject(3001L, 1002L)).thenReturn(9L);
        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingId":1002}
                """)).andExpect(jsonPath("$.msg").value("该桥梁已在当前检测项目中"));
    }

    @Test
    void rejectsMissingProjectOrBuilding() throws Exception {
        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.msg").value("请选择检测项目"));
        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("{\"projectId\":1}"))
                .andExpect(jsonPath("$.msg").value("请选择桥梁"));
        mvc.perform(post("/api/v2/task").contentType(APPLICATION_JSON).content("{\"projectId\":1,\"buildingId\":2}"))
                .andExpect(jsonPath("$.msg").value("未找到该检测项目"));
    }

    @Test
    void createsTasksInBatchAndRollsBackWhenAnyBridgeIsInvalid() throws Exception {
        Project project = new Project();
        project.setId(3001L);
        project.setDelFlag("0");
        Building first = new Building();
        first.setId(1002L);
        first.setIsLeaf("1");
        Building second = new Building();
        second.setId(1003L);
        second.setIsLeaf("1");
        when(projects.selectProjectById(3001L)).thenReturn(project);
        when(buildings.selectBuildingById(1002L)).thenReturn(first);
        when(buildings.selectBuildingById(1003L)).thenReturn(second);
        when(tasks.insertTask(any())).thenReturn(1);

        mvc.perform(post("/api/v2/task/batch").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingIds":[1002,1003]}
                """)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.projectId").value(3001))
                .andExpect(jsonPath("$.data.createdCount").value(2))
                .andExpect(jsonPath("$.data.buildingIds[0]").value(1002))
                .andExpect(jsonPath("$.data.buildingIds[1]").value(1003));
        verify(tasks, times(2)).insertTask(any());

        mvc.perform(post("/api/v2/task/batch").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingIds":[]}
                """)).andExpect(jsonPath("$.msg").value("请选择桥梁"));

        Building group = new Building();
        group.setId(1001L);
        group.setIsLeaf("0");
        when(buildings.selectBuildingById(1001L)).thenReturn(group);
        mvc.perform(post("/api/v2/task/batch").contentType(APPLICATION_JSON).content("""
                {"projectId":3001,"buildingIds":[1002,1001]}
                """)).andExpect(jsonPath("$.msg").value("请选择评定单元或单桥"));
    }
}
