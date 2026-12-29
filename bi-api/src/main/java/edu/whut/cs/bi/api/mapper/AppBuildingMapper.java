package edu.whut.cs.bi.api.mapper;

import edu.whut.cs.bi.biz.domain.Building;
import edu.whut.cs.bi.biz.domain.Property;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface AppBuildingMapper {
    List<String> selectUsedLines();

    List<Building> selectByLine(@Param("line") String line, @Param("exact") boolean exact);

    Long findDuplicate(@Param("area") String area, @Param("line") String line, @Param("name") String name,
                       @Param("excludeIds") List<Long> excludeIds);

    Building lockBuilding(@Param("id") Long id);

    Building selectParent(@Param("id") Long id);

    Integer countChildren(@Param("rootId") Long rootId);

    Integer maxChildOrder(@Param("rootId") Long rootId);

    Long findActiveTask(@Param("ids") List<Long> ids);

    Long findProjectLink(@Param("ids") List<Long> ids);

    Long findDisease(@Param("ids") List<Long> ids);

    Long findPhoto(@Param("ids") List<Long> ids);

    Long findComponent(@Param("rootIds") List<Long> rootIds);

    Long findTaskInProject(@Param("projectId") Long projectId, @Param("buildingId") Long buildingId);

    int updateBuildingName(@Param("id") Long id, @Param("name") String name, @Param("user") String user);

    int deleteObjectTree(@Param("rootId") Long rootId, @Param("user") String user);

    int insertCardFields(@Param("fields") List<Property> fields);

    int updateCardValues(@Param("fields") List<Property> fields, @Param("user") String user);
}
