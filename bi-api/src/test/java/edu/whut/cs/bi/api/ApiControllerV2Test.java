package edu.whut.cs.bi.api;

import com.ruoyi.common.core.domain.entity.SysDictData;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.framework.jwt.filter.JwtFilter;
import com.ruoyi.system.mapper.SysDictDataMapper;
import edu.whut.cs.bi.api.controller.ApiController;
import edu.whut.cs.bi.api.controller.ApiControllerV2;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.api.service.AppBridgeCardService;
import edu.whut.cs.bi.api.service.AppBuildingService;
import edu.whut.cs.bi.api.service.AppCardPhotoService;
import edu.whut.cs.bi.biz.config.MinioConfig;
import edu.whut.cs.bi.biz.controller.FileMapController;
import edu.whut.cs.bi.biz.domain.*;
import edu.whut.cs.bi.biz.mapper.AttachmentMapper;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.PropertyMapper;
import edu.whut.cs.bi.biz.service.AttachmentService;
import edu.whut.cs.bi.biz.service.IBiObjectService;
import edu.whut.cs.bi.biz.service.IBiTemplateObjectService;
import edu.whut.cs.bi.biz.service.IBuildingService;
import edu.whut.cs.bi.biz.service.IFileMapService;
import edu.whut.cs.bi.biz.service.IPropertyService;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiControllerV2Test {
    private static final String API = "/api/v2/building";
    private static final String CREATE = """
            {"area":"武汉","line":"国道234","name":"大桥","children":[{"name":"右幅","templateId":11},{"name":"左幅","templateId":11}]}
            """;
    private final AppBuildingMapper app = mock(AppBuildingMapper.class);
    private final BuildingMapper buildings = mock(BuildingMapper.class);
    private final IBiObjectService objects = mock(IBiObjectService.class);
    private final IBuildingService buildingService = mock(IBuildingService.class);
    private final IBiTemplateObjectService templates = mock(IBiTemplateObjectService.class);
    private final PropertyMapper properties = mock(PropertyMapper.class);
    private final AttachmentMapper attachments = mock(AttachmentMapper.class);
    private final AttachmentService attachmentService = mock(AttachmentService.class);
    private final IFileMapService files = mock(IFileMapService.class);
    private final List<Building> bridges = new ArrayList<>();
    private final List<BiObject> roots = new ArrayList<>();
    private final List<Property> card = new ArrayList<>();
    private final List<Attachment> photos = new ArrayList<>();
    private ApiControllerV2 controller;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        Subject subject = mock(Subject.class);
        SysUser user = new SysUser();
        user.setLoginName("tester");
        when(subject.getPrincipal()).thenReturn(user);
        ThreadContext.bind(subject);

        SysDictDataMapper dict = mock(SysDictDataMapper.class);
        SysDictData line = new SysDictData();
        line.setDictLabel("国道234");
        line.setDictValue("G234");
        SysDictData area = new SysDictData();
        area.setDictLabel("武汉");
        area.setDictValue("1");
        when(dict.selectDictDataByType("bi_buildeing_line")).thenReturn(List.of(line));
        when(dict.selectDictDataByType("bi_building_area")).thenReturn(List.of(area));
        when(objects.insertBiObject(any())).thenAnswer(call -> {
            BiObject root = call.getArgument(0);
            root.setId(100L + roots.size());
            roots.add(root);
            return 1;
        });
        when(buildingService.createLeafComponentTree(anyString(), anyLong(), any(), anyInt())).thenAnswer(call -> {
            BiObject root = new BiObject();
            root.setId(100L + roots.size());
            root.setName(call.getArgument(0));
            root.setParentId(call.getArgument(2));
            root.setOrderNum(call.getArgument(3));
            roots.add(root);
            return root.getId();
        });
        when(buildings.insertBuilding(any())).thenAnswer(call -> {
            Building bridge = call.getArgument(0);
            bridge.setId(1L + bridges.size());
            bridges.add(bridge);
            return 1;
        });
        when(buildings.selectBuildingById(anyLong())).thenAnswer(call -> find(call.getArgument(0)));
        when(buildings.updateBuilding(any())).thenAnswer(call -> {
            Building update = call.getArgument(0);
            Building current = find(update.getId());
            if (current == null) {
                return 0;
            }
            if (update.getRootPropertyId() != null) {
                current.setRootPropertyId(update.getRootPropertyId());
            }
            if (update.getName() != null) {
                current.setName(update.getName());
            }
            return 1;
        });
        when(app.lockBuilding(anyLong())).thenAnswer(call -> find(call.getArgument(0)));
        when(app.findDuplicate(any(), anyString(), anyString(), any())).thenReturn(null);
        when(app.updateBuildingName(anyLong(), anyString(), eq("tester"))).thenAnswer(call -> {
            Building current = find(call.getArgument(0));
            if (current == null) {
                return 0;
            }
            current.setName(call.getArgument(1));
            return 1;
        });
        when(properties.insertProperty(any())).thenAnswer(call -> addNode(call.getArgument(0)));
        when(app.insertCardFields(anyList())).thenAnswer(call -> {
            List<Property> fields = call.getArgument(0);
            fields.forEach(this::addNode);
            return fields.size();
        });
        when(properties.selectPropertyList(any())).thenAnswer(call -> card);
        when(app.updateCardValues(anyList(), eq("tester"))).thenAnswer(call -> call.getArgument(0, List.class).size());
        when(attachments.selectBySubjectId(anyLong())).thenAnswer(call -> photos.stream()
                .filter(a -> a.getSubjectId().equals(call.getArgument(0))).toList());
        doAnswer(call -> {
            Attachment a = call.getArgument(0);
            a.setId(a.getMinioId());
            photos.add(a);
            return null;
        }).when(attachmentService).insertAttachment(any());
        when(attachments.deleteById(anyLong())).thenAnswer(call ->
                photos.removeIf(a -> a.getId().equals(call.getArgument(0))) ? 1 : 0);
        MinioConfig minio = mock(MinioConfig.class);
        when(minio.getUrl()).thenReturn("https://images/");
        when(minio.getBucketName()).thenReturn("bucket");
        AppCardPhotoService photoService = new AppCardPhotoService(attachments, attachmentService, files, minio,
                mock(ApplicationEventPublisher.class));
        AppBridgeCardService cards = new AppBridgeCardService(app, buildings, properties, photoService, dict);
        AppBuildingService service = new AppBuildingService(app, buildings, dict, objects, buildingService, templates, cards);
        controller = new ApiControllerV2(service, cards);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void unbind() {
        ThreadContext.unbindSubject();
    }

    private Building find(Long id) {
        return bridges.stream().filter(b -> b.getId().equals(id)).findFirst().orElse(null);
    }

    private int addNode(Property node) {
        node.setId(200L + card.size());
        card.add(node);
        return 1;
    }

    private Property field(String name) {
        return card.stream().filter(p -> name.equals(p.getName())).findFirst().orElseThrow();
    }

    private void createGroup() throws Exception {
        mvc.perform(post(API).contentType(APPLICATION_JSON).content(CREATE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.area").value("1"))
                .andExpect(jsonPath("$.data.line").value("G234"))
                .andExpect(jsonPath("$.data.isLeaf").value("0"))
                .andExpect(jsonPath("$.data.children[0].name").value("右幅"))
                .andExpect(jsonPath("$.data.children[1].isLeaf").value("1"));
    }

    private void createCard() throws Exception {
        mvc.perform(post(API + "/1/property/create")).andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void listsAvailableTemplatesForEvaluationUnits() throws Exception {
        BiTemplateObject beam = new BiTemplateObject();
        beam.setId(11L);
        beam.setName("梁桥");
        beam.setOrderNum(1);
        when(templates.selectBiTemplateObjectList(any())).thenReturn(List.of(beam));
        mvc.perform(get(API + "/templates")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].id").value(11))
                .andExpect(jsonPath("$.data[0].name").value("梁桥"));
    }

    @Test
    void legacyAndV2CardRoutesCoexistWithoutSharingChildCardRules() throws Exception {
        createGroup();
        Building child = find(2L);
        child.setRootPropertyId(999L);
        Property legacyCard = new Property();
        legacyCard.setName("历史子桥卡片");
        ApiController legacy = new ApiController();
        IBuildingService legacyBuildings = mock(IBuildingService.class);
        IPropertyService legacyProperties = mock(IPropertyService.class);
        when(legacyBuildings.selectBuildingById(2L)).thenReturn(child);
        when(legacyProperties.selectPropertyTree(999L)).thenReturn(legacyCard);
        ReflectionTestUtils.setField(legacy, "buildingService", legacyBuildings);
        ReflectionTestUtils.setField(legacy, "propertyService", legacyProperties);
        ReflectionTestUtils.setField(legacy, "fileMapController", mock(FileMapController.class));
        MockMvc both = MockMvcBuilders.standaloneSetup(legacy, controller).build();

        both.perform(get("/api/building/2/property"))
                .andExpect(handler().handlerType(ApiController.class))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.property.name").value("历史子桥卡片"));
        both.perform(get("/api/v2/building/2/property"))
                .andExpect(handler().handlerType(ApiControllerV2.class))
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.msg").value("请使用组合桥 ID 读写桥梁卡片"));
        both.perform(post("/api/building/2/property").contentType(APPLICATION_JSON).content("[]"))
                .andExpect(status().isMethodNotAllowed());
        both.perform(post("/api/building/1/children")).andExpect(status().isNotFound());
    }

    @Test
    void missingTokenReturnsHttp401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", API + "/lines");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(new JwtFilter().onPreHandle(request, response, null));
        assertEquals(401, response.getStatus());
    }

    @Test
    void createRequiresEvaluationUnitsAndDoesNotCreateCard() throws Exception {
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"line":"G234","name":"大桥","children":[{"name":"大桥","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("请选择片区"));
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"武汉","line":"乡道","name":"桥"}
                """)).andExpect(jsonPath("$.msg").value("请至少添加一座子桥"));
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"1","line":"G234","name":"大桥","children":[]}
                """)).andExpect(jsonPath("$.msg").value("请至少添加一座子桥"));
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"1","line":"G234","name":"大桥","templateId":11,"children":[{"name":"大桥","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("请求参数格式不正确"));
        createGroup();
        assertEquals("1", find(1L).getArea());
        assertEquals("1", find(2L).getArea());
        assertNull(find(1L).getRootPropertyId());
        mvc.perform(get(API + "/1/property")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.property").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.images.newfront[0]").value(""));
        verify(properties, never()).selectPropertyList(any());
    }

    @Test
    void createCardPrefillsNamesAndAllowsSameNameAsGroup() throws Exception {
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"1","line":"G234","name":"大桥","children":[{"name":"大桥","templateId":11}]}
                """)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.children[0].name").value("大桥"));
        createCard();
        assertEquals(card.get(0).getId(), find(1L).getRootPropertyId());
        assertEquals("国道234", field("路线名称").getValue());
        assertEquals("大桥", field("桥梁名称").getValue());
        mvc.perform(get(API + "/1/property")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.property.name").value("大桥"))
                .andExpect(jsonPath("$.data.images.newfront[1]").value(""))
                .andExpect(jsonPath("$.data.images.newside[0]").value(""));
        mvc.perform(post(API + "/1/property/create")).andExpect(jsonPath("$.data").value(card.get(0).getId().intValue()));
        verify(app, times(1)).insertCardFields(anyList());
    }

    @Test
    void childrenHaveObjectParentAndCannotReadOrWriteCards() throws Exception {
        createGroup();
        assertEquals(0L, roots.get(0).getParentId());
        for (int i = 1; i <= 2; i++) {
            assertEquals(roots.get(0).getId(), roots.get(i).getParentId());
            assertEquals(roots.get(i).getId(), bridges.get(i).getRootObjectId());
            assertNull(bridges.get(i).getRootPropertyId());
        }
        verify(app, never()).insertCardFields(anyList());
        find(2L).setRootPropertyId(999L);
        mvc.perform(get(API + "/2/property")).andExpect(jsonPath("$.code").value(500));
        mvc.perform(post(API + "/2/property").contentType(APPLICATION_JSON).content("[]"))
                .andExpect(jsonPath("$.code").value(500));
        verify(properties, never()).selectPropertyList(any());
    }

    @Test
    void invalidOrDuplicateBridgesNeverGetCreated() throws Exception {
        for (String body : List.of("""
                {"area":"1","line":"G234","name":"甲","children":[{"name":"乙","templateId":11},{"name":"乙","templateId":11}]}
                """, """
                {"area":"1","line":"G234","name":"甲","children":[null]}
                """, """
                {"area":"1","line":"G234","name":"甲","isLeaf":"1"}
                """, """
                {"area":"1","line":"G234","name":"甲","evaluationUnitCount":2}
                """)) {
            mvc.perform(post(API).contentType(APPLICATION_JSON).content(body)).andExpect(jsonPath("$.code").value(500));
        }
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"1","line":"G234","name":"甲","children":[{"name":"乙"}]}
                """)).andExpect(jsonPath("$.msg").value("请选择桥梁类型"));
        when(app.findDuplicate(eq("1"), eq("G234"), eq("甲"), any())).thenReturn(15L);
        mvc.perform(post(API).contentType(APPLICATION_JSON).content("""
                {"area":"武汉","line":"国道234","name":"甲","children":[{"name":"乙","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("该片区线路桥梁已存在"));
        verify(buildingService, never()).createLeafComponentTree(any(), any(), any(), anyInt());
    }

    @Test
    void appendRequiresTemplateAndDoesNotReplaceCard() throws Exception {
        createGroup();
        createCard();
        Long cardId = find(1L).getRootPropertyId();
        when(app.maxChildOrder(100L)).thenReturn(2, 5);
        mvc.perform(post(API + "/1/children").contentType(APPLICATION_JSON).content("""
                {"children":[{"name":" 匝道 ","templateId":11}]}
                """)).andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.msg").value("追加成功"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].name").value("匝道"))
                .andExpect(jsonPath("$.data[0].area").value("1"));
        assertEquals("1", find(4L).getArea());
        assertEquals(cardId, find(1L).getRootPropertyId());
        verify(app, times(1)).insertCardFields(anyList());
    }

    @Test
    void appendRejectsInvalidBodyAndNamesBeforeWriting() throws Exception {
        createGroup();
        String path = API + "/1/children";
        for (String body : List.of("", "{}", "{\"children\":null}", "{\"children\":[]}")) {
            mvc.perform(post(path).contentType(APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(500)).andExpect(jsonPath("$.msg").value("请至少添加一座子桥"));
        }
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                {"children":[{"name":"  ","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("请输入子桥名称"));
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                {"children":[{"name":"新幅"}]}
                """)).andExpect(jsonPath("$.msg").value("请选择桥梁类型"));
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                {"children":[{"name":"新幅","templateId":11},{"name":" 新幅 ","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("该片区线路桥梁已存在"));
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                {"templateId":11,"children":[{"name":"新幅","templateId":11}]}
                """)).andExpect(jsonPath("$.msg").value("请求参数格式不正确"));
        assertEquals(3, bridges.size());
    }

    @Test
    void appendRequiresExistingGroupWithLineAndLiveRoot() throws Exception {
        createGroup();
        String body = """
                {"children":[{"name":"新幅","templateId":11}]}
                """;
        mvc.perform(post(API + "/99/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("未找到该桥梁"));
        mvc.perform(post(API + "/2/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("只能给组合桥追加子桥"));
        when(app.maxChildOrder(100L)).thenReturn(null);
        mvc.perform(post(API + "/1/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("组合桥缺少有效构件根节点，无法追加子桥"));
        find(1L).setRootObjectId(0L);
        mvc.perform(post(API + "/1/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("组合桥缺少有效构件根节点，无法追加子桥"));
        find(1L).setArea(" ");
        mvc.perform(post(API + "/1/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("组合桥缺少片区，无法追加子桥"));
        find(1L).setArea("1");
        find(1L).setLine(" ");
        mvc.perform(post(API + "/1/children").contentType(APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.msg").value("组合桥缺少线路，无法追加子桥"));
        assertEquals(3, bridges.size());
    }

    @Test
    void renameUpdatesOnlySelectedUnitsAndAllowsParentName() throws Exception {
        createGroup();
        when(buildings.selectAllChildBridges(100L)).thenReturn(bridges.subList(1, 3));
        mvc.perform(post(API + "/1/children/update").contentType(APPLICATION_JSON).content("""
                {"children":[{"id":2,"name":"大桥"}]}
                """)).andExpect(jsonPath("$.code").value(0));
        assertEquals("大桥", find(2L).getName());
        mvc.perform(post(API + "/1/children/update").contentType(APPLICATION_JSON).content("""
                {"children":[{"id":9,"name":"匝道"}]}
                """)).andExpect(jsonPath("$.msg").value("只能修改该组合桥下的评定单元"));
        mvc.perform(post(API + "/2/children/update").contentType(APPLICATION_JSON).content("""
                {"children":[{"id":2,"name":"匝道"}]}
                """)).andExpect(jsonPath("$.msg").value("只能修改该组合桥下的评定单元"));
    }

    @Test
    void filtersByLineAndNestsChildrenEvenWhenParentSortsLast() throws Exception {
        createGroup();
        mvc.perform(get(API + "/areas")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].area").value("1"))
                .andExpect(jsonPath("$.data[0].name").value("武汉"));
        when(app.selectUsedLines()).thenReturn(List.of("G234"));
        mvc.perform(get(API + "/lines")).andExpect(jsonPath("$.data[0].name").value("国道234"));
        mvc.perform(get(API + "/listByLine")).andExpect(jsonPath("$.msg").value("请输入线路名称"));
        find(2L).setParentId(1L);
        when(app.selectByLine("G234", true)).thenReturn(List.of(find(2L), find(1L)));
        mvc.perform(get(API + "/listByLine").param("line", "G234").param("exact", "true"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].children[0].id").value(2));
        mvc.perform(get(API + "/listByLine").param("line", "国道"));
        verify(app).selectByLine("国道", false);
    }

    @Test
    void deleteCheckReportsFlagsAndLastUnitCannotBeRemoved() throws Exception {
        createGroup();
        when(buildings.selectAllChildBridges(100L)).thenReturn(bridges.subList(1, 3));
        when(app.findActiveTask(anyList())).thenReturn(null);
        when(app.findPhoto(anyList())).thenReturn(null);
        when(app.findComponent(anyList())).thenReturn(8L);
        when(app.findDisease(anyList())).thenReturn(null);
        when(app.findProjectLink(anyList())).thenReturn(null);
        mvc.perform(get(API + "/1/deleteCheck")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.hasTask").value(false))
                .andExpect(jsonPath("$.data.hasCard").value(false))
                .andExpect(jsonPath("$.data.hasComponents").value(true));
        when(app.selectParent(2L)).thenReturn(find(1L));
        when(app.countChildren(100L)).thenReturn(1);
        mvc.perform(post(API + "/2/delete")).andExpect(jsonPath("$.msg").value("组合桥至少保留一个评定单元"));
        verify(buildings, never()).deleteBuildingByIds(any());
    }

    @Test
    void refusesDeleteBeforeAnyWriteWhenGroupHasTasks() throws Exception {
        createGroup();
        when(buildings.selectAllChildBridges(100L)).thenReturn(bridges.subList(1, 3));
        when(app.findActiveTask(List.of(1L, 2L, 3L))).thenReturn(99L).thenReturn(null);
        mvc.perform(post(API + "/1/delete")).andExpect(jsonPath("$.msg").value("该桥梁已挂载到检测任务，不能删除"));
        verify(buildings, never()).deleteBuildingByIds(any());
        verify(app, never()).deleteObjectTree(any(), any());
        when(buildings.deleteBuildingByIds(any())).thenReturn(3);
        mvc.perform(post(API + "/1/delete")).andExpect(jsonPath("$.code").value(0));
        verify(buildings).deleteBuildingByIds(new String[]{"1", "2", "3"});
        verify(app).deleteObjectTree(100L, "tester");
        mvc.perform(post(API + "/9/delete")).andExpect(jsonPath("$.msg").value("未找到该桥梁"));
        mvc.perform(post(API + "/delete")).andExpect(jsonPath("$.msg").value("请选择要删除的桥梁"));
    }

    @Test
    void saveValidatesEntireRequestAndOnlyWritesChangedText() throws Exception {
        createGroup();
        createCard();
        Long route = field("路线名称").getId();
        String path = API + "/1/property";
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                [{"id":%d,"value":""},{"id":99999,"value":"错误"}]
                """.formatted(route))).andExpect(jsonPath("$.msg").value("存在不属于该桥梁卡片的属性"));
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                [{"id":%d,"value":"错误"}]
                """.formatted(field("桥梁正面照").getId()))).andExpect(jsonPath("$.code").value(500));
        verify(app, never()).updateCardValues(anyList(), any());
        mvc.perform(post(path).contentType(APPLICATION_JSON).content("""
                [{"id":%d,"value":""},{"id":%d,"value":"大桥"}]
                """.formatted(route, field("桥梁名称").getId()))).andExpect(jsonPath("$.data").value(1));
        verify(app).updateCardValues(List.of(field("路线名称")), "tester");
        assertEquals("", field("路线名称").getValue());
        assertEquals("大桥", field("桥梁名称").getValue());
    }

    @Test
    void photoSlotsAreIndependentAndOnlyLeftParentSlotUpdatesCard() throws Exception {
        createGroup();
        createCard();
        when(files.isImageFile("a.jpg")).thenReturn(true);
        List<FileMap> uploaded = new ArrayList<>();
        when(files.handleFileUpload(any())).thenAnswer(call -> {
            FileMap file = new FileMap();
            file.setId(uploaded.size() + 1);
            file.setNewName("ab" + file.getId() + ".jpg");
            uploaded.add(file);
            return file;
        });
        when(files.selectFileMapByIds(anyList())).thenReturn(uploaded);
        String path = API + "/1/cardPhoto";
        String base = "https://images/bucket/ab/ab";
        upload(path, "front", "1");
        mvc.perform(get(path)).andExpect(jsonPath("$.data.newfront[0]").value(""))
                .andExpect(jsonPath("$.data.newfront[1]").value(base + "1.jpg"));
        upload(path, "front", "0");
        upload(path, "front", "0");
        upload(API + "/2/cardPhoto", "front", "0");
        upload(path, "side", "0");
        assertEquals(4, photos.size());
        assertEquals(base + "3.jpg", field("桥梁正面照").getValue());
        assertEquals(base + "5.jpg", field("桥梁立面照").getValue());
        mvc.perform(get(API + "/2/cardPhoto")).andExpect(jsonPath("$.data.newfront[0]").value(base + "4.jpg"));
        mvc.perform(post(path + "/delete").param("kind", "front").param("index", "1"))
                .andExpect(jsonPath("$.code").value(0));
        assertEquals(base + "3.jpg", field("桥梁正面照").getValue());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(path + "/delete").param("kind", "front")).andExpect(jsonPath("$.code").value(0));
        }
        assertEquals("", field("桥梁正面照").getValue());
        mvc.perform(get(API + "/1/property")).andExpect(jsonPath("$.data.images.newfront[0]").value(""))
                .andExpect(jsonPath("$.data.images.newside[0]").value(base + "5.jpg"));
    }

    private void upload(String path, String kind, String index) throws Exception {
        mvc.perform(multipart(path).file(new MockMultipartFile(
                "file", "a.jpg", "image/jpeg", new byte[]{1})).param("kind", kind).param("index", index))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void invalidPhotoParametersReturnChineseErrors() throws Exception {
        createGroup();
        String path = API + "/1/cardPhoto";
        mvc.perform(multipart(path)).andExpect(jsonPath("$.msg").value("请选择要上传的照片"));
        mvc.perform(post(path + "/delete").param("kind", "wrong")).andExpect(jsonPath("$.msg").value("照片类型不正确"));
        mvc.perform(post(path + "/delete").param("kind", "side").param("index", "x"))
                .andExpect(jsonPath("$.msg").value("照片位置不正确"));
        verifyNoInteractions(files, attachments);
    }
}
