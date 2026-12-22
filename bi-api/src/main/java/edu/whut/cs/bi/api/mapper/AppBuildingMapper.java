package edu.whut.cs.bi.api.mapper;

import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Property;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AppBuildingMapper {
    List<String> selectUsedLines();

    List<Building> selectByLine(@Param("line") String line, @Param("exact") boolean exact);

    Long findDuplicate(@Param("line") String line, @Param("name") String name);

    Building lockBuilding(@Param("id") Long id);

    Integer maxChildOrder(@Param("rootId") Long rootId);

    Long findActiveTask(@Param("ids") List<Long> ids);

    int deleteObjectTree(@Param("rootId") Long rootId, @Param("user") String user);

    int insertCardFields(@Param("fields") List<Property> fields);

    int updateCardValues(@Param("fields") List<Property> fields, @Param("user") String user);
}
