package edu.whut.cs.bi.api;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.framework.shiro.realm.UserRealm;
import com.ruoyi.system.service.ISysMenuService;
import com.ruoyi.system.service.ISysRoleService;
import edu.whut.cs.bi.api.controller.ApiControllerV2;
import edu.whut.cs.bi.api.service.AppBridgeCardService;
import edu.whut.cs.bi.api.service.AppBuildingService;
import org.apache.shiro.mgt.DefaultSecurityManager;
import org.apache.shiro.spring.security.interceptor.AuthorizationAttributeSourceAdvisor;
import org.apache.shiro.subject.SimplePrincipalCollection;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiControllerV2PermissionTest {
    private static final String API = "/api/v2/building";
    private static final String LIST = "biz:building:list";
    private static final String ADD = "biz:building:add";
    private static final String REMOVE = "biz:building:remove";
    private static final String VIEW = "biz:building:view";
    private static final String EDIT = "biz:property:edit";
    private final ISysMenuService menus = mock(ISysMenuService.class);
    private final AppBuildingService buildings = mock(AppBuildingService.class);
    private final AppBridgeCardService cards = mock(AppBridgeCardService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        // 使用普通用户和实际 Shiro 授权拦截器，隔离数据库和业务写入。
        UserRealm realm = new UserRealm();
        ReflectionTestUtils.setField(realm, "menuService", menus);
        ReflectionTestUtils.setField(realm, "roleService", mock(ISysRoleService.class));
        DefaultSecurityManager manager = new DefaultSecurityManager(realm);
        SysUser user = new SysUser();
        user.setUserId(42L);
        ThreadContext.bind(new Subject.Builder(manager)
                .principals(new SimplePrincipalCollection(user, realm.getName()))
                .authenticated(true).buildSubject());

        AuthorizationAttributeSourceAdvisor advisor = new AuthorizationAttributeSourceAdvisor();
        advisor.setSecurityManager(manager);
        ProxyFactory proxy = new ProxyFactory(new ApiControllerV2(buildings, cards));
        proxy.addAdvisor(advisor);
        mvc = MockMvcBuilders.standaloneSetup(proxy.getProxy()).build();
    }

    @AfterEach
    void unbind() {
        ThreadContext.unbindSubject();
    }

    static Stream<Arguments> endpoints() {
        return Stream.of(
                Arguments.of(ADD, get(API + "/templates")),
                Arguments.of(LIST, get(API + "/areas")),
                Arguments.of(LIST, get(API + "/lines")),
                Arguments.of(LIST, get(API + "/listByLine").param("line", "G234")),
                Arguments.of(ADD, post(API).contentType(APPLICATION_JSON)
                        .content("{\"area\":\"1\",\"line\":\"G234\",\"name\":\"西河桥\",\"children\":[{\"name\":\"西河桥\",\"templateId\":11}]}")),
                Arguments.of(ADD, post(API + "/1/children").contentType(APPLICATION_JSON)
                        .content("{\"children\":[{\"name\":\"左幅\",\"templateId\":11}]}")),
                Arguments.of(ADD, post(API + "/1/children/update").contentType(APPLICATION_JSON)
                        .content("{\"children\":[{\"id\":2,\"name\":\"左幅\"}]}")),
                Arguments.of(REMOVE, get(API + "/1/deleteCheck")),
                Arguments.of(REMOVE, post(API + "/1/delete")),
                Arguments.of(VIEW, get(API + "/1/property")),
                Arguments.of(EDIT, post(API + "/1/property/create")),
                Arguments.of(EDIT, post(API + "/1/property").contentType(APPLICATION_JSON).content("[]")),
                Arguments.of(VIEW, get(API + "/1/cardPhoto")),
                Arguments.of(EDIT, multipart(API + "/1/cardPhoto").file("file", new byte[]{1}).param("kind", "front")),
                Arguments.of(EDIT, post(API + "/1/cardPhoto/delete").param("kind", "front")));
    }

    @ParameterizedTest
    @MethodSource("endpoints")
    void requiresOnlyTheMatchingPermission(String required, RequestBuilder request) throws Exception {
        Set<String> others = new HashSet<>(Set.of(LIST, ADD, REMOVE, VIEW, EDIT));
        others.remove(required);
        expectDenied(request, others);
        if (!LIST.equals(required)) {
            expectDenied(request, Set.of(LIST));
        }

        when(menus.selectPermsByUserId(42L)).thenReturn(Set.of(required));
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }

    private void expectDenied(RequestBuilder request, Set<String> permissions) throws Exception {
        when(menus.selectPermsByUserId(42L)).thenReturn(permissions);
        mvc.perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.msg").value("没有操作权限"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(buildings, cards);
    }
}
