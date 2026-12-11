/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service;

import com.yicore.common.web.PageResult;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import com.yicore.engine.domain.dto.YcScriptValidateDTO;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.script.ScriptValidationReceipt;

import java.util.List;

public interface YcScriptService {

    PageResult<YcScriptVO> list(YcScriptQueryDTO queryDTO);

    YcScriptVO getById(Long id);

    void update(YcScriptDTO dto);

    /**
     * 启停：enable=1 启用并 reload，enable=0 停用并 unload
     */
    void enable(Long id, Integer enable);

    void deleteByIds(List<Long> ids);

    YcScriptVersion createVersion(YcScriptDTO dto);

    ScriptValidationReceipt validateVersion(Long id, YcScriptValidateDTO dto);

    YcScriptVersion publishVersion(Long id, YcScriptValidateDTO dto);
}
