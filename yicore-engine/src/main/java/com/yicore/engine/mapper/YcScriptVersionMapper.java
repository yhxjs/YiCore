/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcScriptVersion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface YcScriptVersionMapper extends BaseMapper<YcScriptVersion> {

    @Select("SELECT * FROM yc_script_version WHERE script_id = #{scriptId} "
            + "AND version_no = #{versionNo} LIMIT 1")
    YcScriptVersion selectExact(@Param("scriptId") Long scriptId,
                                @Param("versionNo") Integer versionNo);

    @Select("SELECT script_id, version_no, language, source, source_hash "
            + "FROM yc_script_version WHERE script_id = #{scriptId} "
            + "AND version_no = #{versionNo} LIMIT 1")
    YcScriptVersion selectRuntimeArtifact(@Param("scriptId") Long scriptId,
                                          @Param("versionNo") Integer versionNo);

    @Update("UPDATE yc_script_version SET validate_report_json = #{reportJson}, remark = #{remark} "
            + "WHERE script_id = #{scriptId} AND version_no = #{versionNo} AND source_hash = #{sourceHash}")
    int updateValidationReceipt(@Param("scriptId") Long scriptId,
                                @Param("versionNo") Integer versionNo,
                                @Param("sourceHash") String sourceHash,
                                @Param("reportJson") String reportJson,
                                @Param("remark") String remark);

    @Update("UPDATE yc_script_version SET action = 'PUBLISH' "
            + "WHERE script_id = #{scriptId} AND version_no = #{versionNo} "
            + "AND source_hash = #{sourceHash} AND action IN ('CREATE', 'SAVE_DRAFT')")
    int updatePublishAction(@Param("scriptId") Long scriptId,
                            @Param("versionNo") Integer versionNo,
                            @Param("sourceHash") String sourceHash);
}
