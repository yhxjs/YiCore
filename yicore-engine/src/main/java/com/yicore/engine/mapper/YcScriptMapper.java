/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcScript;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface YcScriptMapper extends BaseMapper<YcScript> {

    @Select("SELECT id, script_code, language, del_flag FROM yc_script "
            + "WHERE script_code = #{scriptCode} AND del_flag = '0' LIMIT 1")
    YcScript selectRuntimeIdentity(@Param("scriptCode") String scriptCode);

    @Select("SELECT * FROM yc_script WHERE id = #{scriptId} FOR UPDATE")
    YcScript selectByIdForUpdate(@Param("scriptId") Long scriptId);

    @Update("UPDATE yc_script SET publish_status = #{status}, update_by = #{actor}, update_time = NOW() "
            + "WHERE id = #{scriptId} AND draft_version_no = #{versionNo} AND source_hash = #{sourceHash} "
            + "AND (published_version_no IS NULL OR published_version_no <> #{versionNo})")
    int updateValidationStatus(@Param("scriptId") Long scriptId,
                               @Param("versionNo") Integer versionNo,
                               @Param("sourceHash") String sourceHash,
                               @Param("status") String status,
                               @Param("actor") String actor);
}
