package edu.whut.cs.bi.api;

import com.ruoyi.common.core.domain.entity.SysDictData;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.mapper.SysDictDataMapper;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.api.service.AppBridgeCardService;
import edu.whut.cs.bi.api.service.AppBuildingService;
import edu.whut.cs.bi.api.service.AppBuildingService.AppendRequest;
import edu.whut.cs.bi.api.service.AppBuildingService.Bridge;
import edu.whut.cs.bi.api.service.AppBuildingService.Child;
import edu.whut.cs.bi.api.service.AppBuildingService.CreateRequest;
import edu.whut.cs.bi.api.service.AppCardPhotoService;
import edu.whut.cs.bi.biz.domain.BiObject;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Property;
import edu.whut.cs.bi.biz.domain.vo.ProjectBuildingVO;
import edu.whut.cs.bi.biz.mapper.BiObjectMapper;
import edu.whut.cs.bi.biz.mapper.BuildingMapper;
import edu.whut.cs.bi.biz.mapper.PropertyMapper;
import edu.whut.cs.bi.biz.service.impl.BiObjectServiceImpl;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import javax.sql.DataSource;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 仅连接显式指定的本机一次性 MySQL 实例。无需启动若依或连接应用数据源。 */
@EnabledIfEnvironmentVariable(named = "BRIDGE_TEST_MYSQL_PORT", matches = "[0-9]+")
class BridgeV2MysqlTest {
    private JdbcTemplate jdbc;
    private AppBuildingService api;

    @BeforeEach
    void setUp() throws Exception {
        String port = System.getenv("BRIDGE_TEST_MYSQL_PORT");
        String db = "bridge_it_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:mysql://127.0.0.1:" + port + "/" + db
                + "?createDatabaseIfNotExist=true&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC";
        DataSource source = new DriverManagerDataSource(url, "root", System.getenv("BRIDGE_TEST_MYSQL_PASSWORD"));
        new ResourceDatabasePopulator(new ClassPathResource("bridge-v2-it.sql")).execute(source);
        jdbc = new JdbcTemplate(source);
        api = service(source);
        bindUser();
    }

    private static void bindUser() {
        Subject subject = mock(Subject.class);
        SysUser user = new SysUser();
        user.setLoginName("bridge-test");
        when(subject.getPrincipal()).thenReturn(user);
        ThreadContext.bind(subject);
    }

    @AfterEach
    void unbindUser() {
        ThreadContext.unbindSubject();
    }

    @Test
    void mixedCollationsRollbackAndTaskGuards() {
        assertTrue(api.lines().isEmpty());
        Bridge parent = api.create(new CreateRequest("国道234", "组合桥", List.of(new Child("B幅"), new Child("A幅"))));
        assertEquals(List.of(new AppBuildingService.Line("G234", "国道234")), api.lines());
        assertEquals("B幅", parent.children().get(0).name());
        Bridge sorted = api.listByLine("国道234", true).get(0);
        assertEquals("A幅", sorted.children().get(0).name());
        assertEquals(List.of(sorted), api.listByLine("道23", false));
        assertTrue(api.listByLine("道23", true).isEmpty());
        Long childId = sorted.children().get(0).id();
        jdbc.update("update bi_building set line='X' where id=?", childId);
        List<Bridge> partial = api.listByLine("X", true);
        assertEquals(1, partial.size());
        assertEquals(parent.id(), partial.get(0).id());
        assertEquals(1, partial.get(0).children().size());
        assertEquals(childId, partial.get(0).children().get(0).id());
        int properties = jdbc.queryForObject("select count(*) from bi_property", Integer.class);
        assertTrue(properties > 0);
        assertEquals("该片区线路桥梁已存在", assertThrows(ServiceException.class, () ->
                api.create(new CreateRequest("G234", "回滚桥", List.of(new Child("C幅"), new Child("B幅"))))).getMessage());
        assertEquals(3, jdbc.queryForObject("select count(*) from bi_building", Integer.class));
        assertEquals(3, jdbc.queryForObject("select count(*) from bi_object", Integer.class));
        assertEquals(properties, jdbc.queryForObject("select count(*) from bi_property", Integer.class));
        for (Long id : List.of(parent.id(), childId)) {
            jdbc.update("insert into bi_task(building_id) values (?)", id);
            assertEquals("该桥梁已挂载到检测任务，不能删除",
                    assertThrows(ServiceException.class, () -> api.delete(parent.id())).getMessage());
            assertEquals(3, jdbc.queryForObject("select count(*) from bi_building where del_flag='0'", Integer.class));
            assertEquals(3, jdbc.queryForObject("select count(*) from bi_object where del_flag='0'", Integer.class));
            assertEquals(properties, jdbc.queryForObject("select count(*) from bi_property", Integer.class));
            assertEquals(1, jdbc.queryForObject("select count(*) from bi_task where del_flag='0'", Integer.class));
            jdbc.update("update bi_task set del_flag='1' where building_id=?", id);
        }
        api.delete(parent.id());
        assertTrue(api.lines().isEmpty());
        assertTrue(api.listByLine("X", true).isEmpty());
        assertEquals(0, jdbc.queryForObject("select count(*) from bi_object where del_flag='0'", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from bi_task", Integer.class));
    }

    @Test
    void appendMaintainsCardOrderingAndAtomicity() {
        Bridge parent = api.create(new CreateRequest("国道234", "空组合桥", List.of()));
        Long cardId = jdbc.queryForObject("select root_property_id from bi_building where id=?", Long.class, parent.id());
        int properties = jdbc.queryForObject("select count(*) from bi_property", Integer.class);
        jdbc.update("insert into bi_task(building_id) values (?)", parent.id());
        List<Bridge> added = api.appendChildren(parent.id(), new AppendRequest(List.of(
                new Child("B幅"), new Child("A幅"), new Child("C幅"))));
        assertEquals(List.of("B幅", "A幅", "C幅"), added.stream().map(Bridge::name).toList());
        assertTrue(added.stream().allMatch(b -> "G234".equals(b.line()) && "1".equals(b.isLeaf())));
        assertEquals(3, api.listByLine("G234", true).get(0).children().size());
        api.delete(added.get(1).id());
        api.appendChildren(parent.id(), new AppendRequest(List.of(new Child("D幅"))));
        assertEquals(List.of(1, 3, 4), jdbc.queryForList(
                "select order_num from bi_object where parent_id > 0 and del_flag='0' order by order_num", Integer.class));

        assertEquals("该片区线路桥梁已存在", assertThrows(ServiceException.class, () ->
                api.appendChildren(parent.id(), new AppendRequest(List.of(new Child("回滚幅"), new Child("B幅"))))).getMessage());
        assertEquals(List.of("B幅", "C幅", "D幅"), api.listByLine("G234", true).get(0)
                .children().stream().map(Bridge::name).toList());
        assertEquals(0, jdbc.queryForObject("select count(*) from bi_object where name='回滚幅'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from bi_building where name='回滚幅'", Integer.class));
        assertEquals(cardId, jdbc.queryForObject("select root_property_id from bi_building where id=?", Long.class, parent.id()));
        assertEquals(properties, jdbc.queryForObject("select count(*) from bi_property", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from bi_building where is_leaf='1' and root_property_id is not null", Integer.class));
        assertEquals(List.of(parent.id()), jdbc.queryForList("select building_id from bi_task", Long.class));
        assertThrows(ServiceException.class, () -> api.delete(parent.id()));
    }

    @Test
    void concurrentAppendDoesNotReuseOrderOrDuplicateNames() throws Exception {
        Bridge parent = api.create(new CreateRequest("G234", "并发测试桥", List.of()));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (List<String> names : List.of(List.of("A幅", "B幅"), List.of("C幅", "C幅"))) {
                CyclicBarrier start = new CyclicBarrier(2);
                List<Future<String>> results = names.stream().map(name -> pool.submit(() -> {
                    bindUser();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        api.appendChildren(parent.id(), new AppendRequest(List.of(new Child(name))));
                        return "成功";
                    } catch (ServiceException ex) {
                        return ex.getMessage();
                    } finally {
                        ThreadContext.unbindSubject();
                    }
                })).toList();
                List<String> outcomes = List.of(results.get(0).get(10, TimeUnit.SECONDS), results.get(1).get(10, TimeUnit.SECONDS));
                if (names.get(0).equals(names.get(1))) {
                    assertTrue(outcomes.containsAll(List.of("成功", "该片区线路桥梁已存在")));
                } else {
                    assertEquals(List.of("成功", "成功"), outcomes);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(List.of(1, 2, 3), jdbc.queryForList(
                "select order_num from bi_object where parent_id > 0 order by order_num", Integer.class));
        assertEquals(List.of("A幅", "B幅", "C幅"), api.listByLine("G234", true).get(0)
                .children().stream().map(Bridge::name).toList());
    }

    private AppBuildingService service(DataSource source) throws Exception {
        Configuration config = new Configuration(new Environment("bridge-test", new SpringManagedTransactionFactory(), source));
        for (Class<?> type : List.of(Building.class, ProjectBuildingVO.class, BiObject.class, Property.class, SysDictData.class)) {
            config.getTypeAliasRegistry().registerAlias(type);
        }
        for (String name : List.of("biz/Building", "biz/BiObject", "biz/Property", "system/SysDictData", "api/AppBuilding")) {
            String path = "mapper/" + name + "Mapper.xml";
            try (InputStream xml = Resources.getResourceAsStream(path)) {
                new XMLMapperBuilder(xml, config, path, config.getSqlFragments()).parse();
            }
        }
        SqlSessionTemplate session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        BiObjectServiceImpl objects = new BiObjectServiceImpl();
        ReflectionTestUtils.setField(objects, "biObjectMapper", session.getMapper(BiObjectMapper.class));
        AppBuildingMapper app = session.getMapper(AppBuildingMapper.class);
        BuildingMapper buildings = session.getMapper(BuildingMapper.class);
        AppBridgeCardService cards = new AppBridgeCardService(app, buildings,
                session.getMapper(PropertyMapper.class), mock(AppCardPhotoService.class));
        ProxyFactory proxy = new ProxyFactory(new AppBuildingService(app, buildings,
                session.getMapper(SysDictDataMapper.class), objects, cards));
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(source),
                new AnnotationTransactionAttributeSource()));
        return (AppBuildingService) proxy.getProxy();
    }
}
