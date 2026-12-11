/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcChain;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface YcChainMapper extends BaseMapper<YcChain> {

    @Select("SELECT * FROM yc_chain WHERE id = #{chainId} FOR UPDATE")
    YcChain selectByIdForUpdate(@Param("chainId") Long chainId);

    @Select("SELECT id, chain_name, del_flag FROM yc_chain "
            + "WHERE chain_name = #{chainCode} AND del_flag = '0' LIMIT 1")
    YcChain selectRuntimeIdentity(@Param("chainCode") String chainCode);

    /**
     * Move the validation status only if the exact draft/hash is still current.
     */
    @Update("UPDATE yc_chain SET publish_status = #{status}, update_by = #{actor}, update_time = NOW() "
            + "WHERE id = #{chainId} AND draft_version_no = #{versionNo} AND compiled_hash = #{compiledHash}")
    int updateValidationStatus(@Param("chainId") Long chainId,
                               @Param("versionNo") Integer versionNo,
                               @Param("compiledHash") String compiledHash,
                               @Param("status") String status,
                               @Param("actor") String actor);

}
