/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcRefIndex;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface YcRefIndexMapper extends BaseMapper<YcRefIndex> {

    @Select("SELECT del_flag FROM yc_script WHERE script_code = #{code} FOR SHARE NOWAIT")
    String lockScriptReference(@Param("code") String code);

    @Select("SELECT del_flag FROM yc_data_operation WHERE operation_code = #{code} FOR SHARE NOWAIT")
    String lockOperationReference(@Param("code") String code);

    @Delete("DELETE FROM yc_ref_index WHERE chain_id = #{chainId} AND source = 'DRAFT'")
    int deleteDraftByChainId(@Param("chainId") Long chainId);

    @Select("SELECT chain_id, chain_name, version_no, ref_type, ref_key "
            + "FROM yc_ref_index WHERE source = 'VERSION' AND ref_type = #{refType} "
            + "AND (ref_key = #{refKey} OR (#{matchVersioned} = TRUE AND "
            + "LEFT(ref_key, CHAR_LENGTH(#{refKey}) + 1) = CONCAT(#{refKey}, '@'))) "
            + "ORDER BY chain_id, version_no LIMIT #{limit} FOR SHARE")
    List<YcRefIndex> findRetainedReferences(
            @Param("refType") String refType,
            @Param("refKey") String refKey,
            @Param("matchVersioned") boolean matchVersioned,
            @Param("limit") int limit);

    @Select("""
            <script>
            SELECT chain_id, chain_name, version_no, ref_type, ref_key
            FROM yc_ref_index
            WHERE source = 'VERSION' AND ref_type = #{refType}
              AND (
                ref_key IN
                <foreach collection="refKeys" item="k" open="(" separator="," close=")">
                    #{k}
                </foreach>
                <if test="matchVersioned">
                    <foreach collection="refKeys" item="k">
                        OR LEFT(ref_key, CHAR_LENGTH(#{k}) + 1) = CONCAT(#{k}, '@')
                    </foreach>
                </if>
              )
            ORDER BY chain_id, version_no
            LIMIT #{limit}
            FOR SHARE
            </script>
            """)
    List<YcRefIndex> findRetainedReferencesBatch(
            @Param("refType") String refType,
            @Param("refKeys") java.util.Collection<String> refKeys,
            @Param("matchVersioned") boolean matchVersioned,
            @Param("limit") int limit);
}
