/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.controller;

import com.yicore.common.security.RequirePermission;

import com.yicore.common.web.R;
import com.yicore.common.web.PageResult;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import com.yicore.engine.domain.dto.YcScriptValidateDTO;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.script.ScriptValidationReceipt;
import com.yicore.engine.service.YcScriptService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "脚本")
@RestController
@RequestMapping("/api/engine/script")
@RequiredArgsConstructor
@RequirePermission("script:read")
public class YcScriptController {

    private final YcScriptService ycScriptService;

    @Operation(summary = "分页查询脚本")
    @GetMapping("/list")
    public R<PageResult<YcScriptVO>> list(@ParameterObject YcScriptQueryDTO queryDTO) {
        return R.ok(ycScriptService.list(queryDTO));
    }

    @Operation(summary = "脚本详情")
    @GetMapping("/{id}")
    public R<YcScriptVO> getById(@Parameter(description = "主键") @PathVariable("id") Long id) {
        return R.ok(ycScriptService.getById(id));
    }

    @Operation(summary = "按版本模型创建脚本草稿")
    @PostMapping("/authoring")
    @RequirePermission("script:edit")
    public R<YcScriptVO> createVersion(@RequestBody @Valid YcScriptDTO dto) {
        YcScriptVersion version = ycScriptService.createVersion(dto);
        return R.ok(ycScriptService.getById(version.getScriptId()));
    }

    @Operation(summary = "保存脚本草稿版本")
    @PutMapping("/authoring/{id}")
    @RequirePermission("script:edit")
    public R<YcScriptVO> saveVersion(@PathVariable("id") Long id,
                                     @RequestParam("optimisticVersion") Integer optimisticVersion,
                                     @RequestBody @Valid YcScriptDTO dto) {
        if (dto.getId() != null && !id.equals(dto.getId())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "id 与路径不一致");
        }
        dto.setId(id);
        dto.setVersion(optimisticVersion);
        ycScriptService.update(dto);
        return R.ok(ycScriptService.getById(id));
    }

    @Operation(summary = "启停脚本")
    @PutMapping("/enable/{id}")
    @RequirePermission("script:publish")
    public R<Void> enable(@Parameter(description = "主键") @PathVariable("id") Long id,
                          @RequestParam("enable") Integer enable) {
        if (enable != 0 && enable != 1) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "enable 必须是 0 或 1");
        }
        ycScriptService.enable(id, enable);
        return R.ok();
    }

    @Operation(summary = "删除脚本（逻辑删除）")
    @DeleteMapping("/{ids}")
    @RequirePermission("script:edit")
    public R<Void> delete(@PathVariable("ids") List<Long> ids) {
        if (ids != null && ids.size() > 500) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "ids 单次最多 500 个");
        }
        ycScriptService.deleteByIds(ids);
        return R.ok();
    }

    @Operation(summary = "校验指定脚本草稿版本")
    @PostMapping("/{id}/validate")
    @RequirePermission("script:execute")
    public R<ScriptValidationReceipt> validateVersion(@PathVariable("id") Long id,
                                                       @RequestBody @Valid YcScriptValidateDTO dto) {
        if (dto.getId() != null && !id.equals(dto.getId())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "id 与路径不一致");
        }
        return R.ok(ycScriptService.validateVersion(id, dto));
    }

    @Operation(summary = "发布指定脚本草稿版本")
    @PostMapping("/{id}/publish")
    @RequirePermission("script:publish")
    public R<YcScriptVO> publish(@PathVariable("id") Long id,
                                 @RequestBody @Valid YcScriptValidateDTO dto) {
        if (dto.getId() != null && !id.equals(dto.getId())) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST, "id 与路径不一致");
        }
        YcScriptVersion version = ycScriptService.publishVersion(id, dto);
        return R.ok(ycScriptService.getById(version.getScriptId()));
    }
}
