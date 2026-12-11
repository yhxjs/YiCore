/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.yicore.engine.domain.po.YcRefIndex;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcRefIndexMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/** Deletion guard backed by immutable-version reference index rows. */
@Service
public class RetainedVersionReferenceService {
    private static final int MAX_REFERENCES = 10;

    private final YcRefIndexMapper refIndexMapper;

    public RetainedVersionReferenceService(YcRefIndexMapper refIndexMapper) {
        this.refIndexMapper = Objects.requireNonNull(refIndexMapper, "refIndexMapper");
    }

    public boolean isReferenced(String refType, String refKey) {
        return !findReferences(refType, refKey).isEmpty();
    }

    public void assertNotReferenced(String refType, String refKey) {
        if (refKey == null || refKey.isBlank()) {
            return;
        }
        assertNotReferenced(refType, List.of(refKey));
    }

    public void assertNotReferenced(String refType, java.util.Collection<String> refKeys) {
        List<Reference> references = findReferences(refType, refKeys);
        if (!references.isEmpty()) {
            throw new EnginePlatformException(
                    EngineErrorCode.VALIDATION_FAILED,
                    "资源仍被保留版本引用，无法删除；请在有权限的引用列表中查看详情");
        }
    }

    public List<Reference> findReferences(String refType, String refKey) {
        if (refType == null || refType.isBlank() || refKey == null || refKey.isBlank()) {
            return List.of();
        }
        return findReferences(refType, List.of(refKey));
    }

    public List<Reference> findReferences(String refType, java.util.Collection<String> refKeys) {
        if (refType == null || refType.isBlank() || refKeys == null || refKeys.isEmpty()) {
            return List.of();
        }
        List<String> validKeys = refKeys.stream()
                .filter(k -> k != null && !k.isBlank())
                .distinct()
                .toList();
        if (validKeys.isEmpty()) {
            return List.of();
        }
        boolean matchVersioned = "SCRIPT".equals(refType) || "COMPONENT_REF".equals(refType);
        List<YcRefIndex> rows;
        if (validKeys.size() == 1) {
            rows = refIndexMapper.findRetainedReferences(
                    refType, validKeys.getFirst(), matchVersioned, MAX_REFERENCES);
        } else {
            rows = refIndexMapper.findRetainedReferencesBatch(
                    refType, validKeys, matchVersioned, MAX_REFERENCES);
        }
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(row -> new Reference(row.getChainId(), row.getVersionNo(),
                        row.getRefType(), row.getRefKey()))
                .toList();
    }

    public record Reference(Long chainId, Integer versionNo, String refType, String refKey) {
    }
}
