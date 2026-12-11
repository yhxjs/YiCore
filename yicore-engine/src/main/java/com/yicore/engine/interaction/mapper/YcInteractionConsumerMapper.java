/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yicore.engine.interaction.domain.YcInteractionConsumer;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface YcInteractionConsumerMapper extends BaseMapper<YcInteractionConsumer> {
    @Select("SELECT * FROM yc_interaction_consumer WHERE consumer_code = #{code} AND del_flag = '0' FOR UPDATE")
    YcInteractionConsumer lockActiveByCode(@Param("code") String code);

    @Select("SELECT * FROM yc_interaction_consumer WHERE id = #{id} AND del_flag = '0' FOR UPDATE")
    YcInteractionConsumer lockActiveById(@Param("id") Long id);
}
