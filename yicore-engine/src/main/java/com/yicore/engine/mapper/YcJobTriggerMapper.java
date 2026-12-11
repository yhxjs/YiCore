/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.domain.po.YcJobTrigger;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface YcJobTriggerMapper extends BaseMapper<YcJobTrigger> {
    /** Serialize desired-state edits and the complete remote synchronization for one trigger. */
    @Select("SELECT * FROM yc_job_trigger WHERE id = #{id} FOR UPDATE")
    YcJobTrigger selectByIdForUpdate(@Param("id") Long id);
}
