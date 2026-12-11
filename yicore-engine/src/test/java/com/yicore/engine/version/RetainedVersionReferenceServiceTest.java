/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.yicore.engine.domain.po.YcRefIndex;
import com.yicore.engine.mapper.YcRefIndexMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RetainedVersionReferenceServiceTest {
    @Test
    void resolvesVersionedScriptReferencesFromTheBoundedIndexQuery() {
        YcRefIndexMapper mapper = mock(YcRefIndexMapper.class);
        when(mapper.findRetainedReferences("SCRIPT", "risk", true, 10))
                .thenReturn(List.of(reference(7L, "orders", 2, "SCRIPT", "risk@2")));
        RetainedVersionReferenceService service = new RetainedVersionReferenceService(mapper);

        List<RetainedVersionReferenceService.Reference> references =
                service.findReferences("SCRIPT", "risk");

        assertEquals(List.of(new RetainedVersionReferenceService.Reference(
                7L, 2, "SCRIPT", "risk@2")), references);
        assertTrue(service.isReferenced("SCRIPT", "risk"));
        assertThrows(RuntimeException.class, () -> service.assertNotReferenced("SCRIPT", "risk"));
        verify(mapper, times(3)).findRetainedReferences("SCRIPT", "risk", true, 10);
    }

    @Test
    void datasourceReferencesUseExactMatchingAndMissingRowsAllowDeletion() {
        YcRefIndexMapper mapper = mock(YcRefIndexMapper.class);
        when(mapper.findRetainedReferences("DATASOURCE", "ds:99", false, 10))
                .thenReturn(List.of(reference(8L, "payments", 4,
                        "DATASOURCE", "ds:99")));
        when(mapper.findRetainedReferences("DATASOURCE", "ds:100", false, 10))
                .thenReturn(List.of());
        RetainedVersionReferenceService service = new RetainedVersionReferenceService(mapper);

        assertTrue(service.isReferenced("DATASOURCE", "ds:99"));
        assertFalse(service.isReferenced("DATASOURCE", "ds:100"));
    }

    @Test
    void batchReferencesUseSingleBatchQuery() {
        YcRefIndexMapper mapper = mock(YcRefIndexMapper.class);
        when(mapper.findRetainedReferencesBatch("SCRIPT", List.of("risk", "calc"), true, 10))
                .thenReturn(List.of(reference(7L, "orders", 2, "SCRIPT", "risk@2")));
        RetainedVersionReferenceService service = new RetainedVersionReferenceService(mapper);

        assertThrows(RuntimeException.class, () ->
                service.assertNotReferenced("SCRIPT", List.of("risk", "calc")));
        verify(mapper).findRetainedReferencesBatch("SCRIPT", List.of("risk", "calc"), true, 10);
    }

    private static YcRefIndex reference(Long chainId, String chainName, Integer versionNo,
                                        String refType, String refKey) {
        YcRefIndex row = new YcRefIndex();
        row.setChainId(chainId);
        row.setChainName(chainName);
        row.setVersionNo(versionNo);
        row.setSource("VERSION");
        row.setRefType(refType);
        row.setRefKey(refKey);
        return row;
    }
}
