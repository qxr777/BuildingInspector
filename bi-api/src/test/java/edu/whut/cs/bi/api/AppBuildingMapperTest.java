package edu.whut.cs.bi.api;

import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import edu.whut.cs.bi.api.mapper.AppBuildingMapper;
import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Property;
import edu.whut.cs.bi.biz.domain.vo.ProjectBuildingVO;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AppBuildingMapperTest {
    private final Configuration configuration = new Configuration();

    @Test
    void mapperResolvesExistingResultMapsAndBindsMysqlStatements() throws Exception {
        configuration.getTypeAliasRegistry().registerAlias(Building.class);
        configuration.getTypeAliasRegistry().registerAlias(ProjectBuildingVO.class);
        for (String path : List.of("mapper/api/AppBuildingMapper.xml", "mapper/biz/BuildingMapper.xml")) {
            try (InputStream stream = Resources.getResourceAsStream(path)) {
                new XMLMapperBuilder(stream, configuration, path, configuration.getSqlFragments()).parse();
            }
        }
        check("selectUsedLines", Map.of(), 0);
        assertTrue(check("selectByLine", Map.of("line", "国道", "exact", false), 2).contains("locate("));
        assertFalse(check("selectByLine", Map.of("line", "G234", "exact", true), 2).contains("locate("));
        check("lockBuilding", Map.of("id", 1L), 1);
        check("maxChildOrder", Map.of("rootId", 1L), 1);
        check("deleteObjectTree", Map.of("rootId", 1L, "user", "tester"), 2);
        check("findDuplicate", Map.of("line", "G234", "name", "大桥"), 2);
        check("findActiveTask", Map.of("ids", List.of(1L, 2L, 3L)), 3);
        List<Property> fields = List.of(new Property(), new Property());
        check("insertCardFields", Map.of("fields", fields), 12);
        check("updateCardValues", Map.of("fields", fields, "user", "tester"), 7);
    }

    private String check(String method, Map<String, ?> params, int expectedBindings) {
        BoundSql bound = configuration.getMappedStatement(AppBuildingMapper.class.getName() + "." + method)
                .getBoundSql(params);
        assertEquals(expectedBindings, bound.getParameterMappings().size());
        assertNotNull(SQLUtils.parseSingleStatement(bound.getSql(), DbType.mysql));
        return bound.getSql();
    }
}
