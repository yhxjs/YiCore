/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcChainVersion;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface YcChainVersionMapper extends BaseMapper<YcChainVersion> {

    @Select("SELECT * FROM yc_chain_version WHERE chain_id = #{chainId} AND version_no = #{versionNo} LIMIT 1")
    YcChainVersion selectExact(@Param("chainId") Long chainId, @Param("versionNo") Integer versionNo);

    @Select("SELECT chain_id, version_no, ir_json, ir_schema_version, compiled_hash "
            + "FROM yc_chain_version WHERE chain_id = #{chainId} AND version_no = #{versionNo} LIMIT 1")
    YcChainVersion selectRuntimeArtifact(@Param("chainId") Long chainId,
                                         @Param("versionNo") Integer versionNo);

    /**
     * CAS writeback for a platform validation receipt. The immutable IR
     * columns are intentionally not updated.
     */
    @Update("UPDATE yc_chain_version SET validate_report_json = #{reportJson}, remark = #{remark} "
            + "WHERE chain_id = #{chainId} AND version_no = #{versionNo} AND compiled_hash = #{compiledHash}")
    int updateValidationReceipt(@Param("chainId") Long chainId,
                                @Param("versionNo") Integer versionNo,
                                @Param("compiledHash") String compiledHash,
                                @Param("reportJson") String reportJson,
                                @Param("remark") String remark);

    @Update("UPDATE yc_chain_version SET action = 'PUBLISH' "
            + "WHERE chain_id = #{chainId} AND version_no = #{versionNo} "
            + "AND compiled_hash = #{compiledHash} AND action IN ('CREATE', 'SAVE_DRAFT')")
    int updatePublishAction(@Param("chainId") Long chainId,
                            @Param("versionNo") Integer versionNo,
                            @Param("compiledHash") String compiledHash);
}
