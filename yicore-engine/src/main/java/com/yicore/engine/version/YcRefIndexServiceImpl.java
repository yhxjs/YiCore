/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.engine.domain.po.YcRefIndex;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcRefIndexMapper;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class YcRefIndexServiceImpl implements YcRefIndexService {

    private static final String TYPE_SCRIPT = "SCRIPT";
    /** 异常消息中最多展示的链名数 */
    private static final int MAX_CHAIN_NAMES = 10;

    private final YcRefIndexMapper refIndexMapper;
    private final ResourceAccessService resourceAccess;

    @Override
    public void assertNotReferenced(String refType, String refKey) {
        if (StringUtils.isBlank(refType) || StringUtils.isBlank(refKey)) {
            return;
        }
        assertNotReferenced(refType, List.of(refKey));
    }

    @Override
    public void assertNotReferenced(String refType, java.util.Collection<String> refKeys) {
        if (StringUtils.isBlank(refType) || refKeys == null || refKeys.isEmpty()) {
            return;
        }
        List<String> validKeys = refKeys.stream()
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();
        if (validKeys.isEmpty()) {
            return;
        }
        boolean matchVersioned = TYPE_SCRIPT.equals(refType);
        LambdaQueryWrapper<YcRefIndex> wrapper = new LambdaQueryWrapper<YcRefIndex>()
                .eq(YcRefIndex::getRefType, refType);
        wrapper.and(w -> {
            w.in(YcRefIndex::getRefKey, validKeys);
            if (matchVersioned) {
                for (String k : validKeys) {
                    w.or().likeRight(YcRefIndex::getRefKey, k + "@");
                }
            }
        });
        if (TYPE_SCRIPT.equals(refType)) {
            // Current read after taking the resource lifecycle lock, even under REPEATABLE READ.
            wrapper.last("FOR UPDATE");
        }
        List<YcRefIndex> rows = refIndexMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<String> names = new LinkedHashSet<>();
        for (YcRefIndex row : rows) {
            if (!resourceAccess.allowsCurrent(Type.FLOW, row.getChainId(), "flow:read")) continue;
            String n = StringUtils.isNotBlank(row.getChainName())
                    ? row.getChainName()
                    : String.valueOf(row.getChainId());
            names.add(n);
            if (names.size() >= MAX_CHAIN_NAMES) {
                break;
            }
        }
        String joined = String.join(", ", names);
        throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                "资源仍被链引用，无法删除" + (joined.isBlank() ? "" : ": " + joined));
    }


}
