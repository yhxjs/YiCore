/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.po.YcJobTrigger;
import com.yicore.engine.domain.vo.YcJobTriggerVO;

import java.util.List;

/**
 * 定时触发配置 CRUD + 调度同步。
 */
public interface YcJobTriggerService {

    List<YcJobTriggerVO> list(String jobKey);

    YcJobTriggerVO getById(Long id);

    /** 新增或按 id/jobKey 更新；提交后同步 JobScheduler；local provider 写 sync_status=NONE */
    Long save(YcJobTriggerDTO dto);

    void pause(Long id);

    void resume(Long id);

    void delete(Long id);

    /**
     * 重试将配置反向同步到外部调度（XXL）；local/none 直接拒绝。
     */
    void retrySync(Long id);

    /**
     * 重试将配置反向同步到外部调度（XXL）；已加载实体直接复用，避免冗余查询。
     */
    void retrySync(YcJobTrigger entity);

    /** 启动装载：返回未暂停且未删除的记录 */
    List<YcJobTrigger> listActiveForSchedule();
}
