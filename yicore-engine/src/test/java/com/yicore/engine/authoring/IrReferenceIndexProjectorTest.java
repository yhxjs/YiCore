/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.authoring;

import com.yicore.engine.domain.po.YcRefIndex;
import com.yicore.engine.mapper.YcRefIndexMapper;
import com.yicore.runtime.ir.IrCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class IrReferenceIndexProjectorTest {

    @Test
    void rebuildsExactScriptComponentAndOperationIdentities() {
        YcRefIndexMapper mapper = activeReferences();
        when(mapper.insert(any(YcRefIndex.class))).thenReturn(1);
        IrReferenceIndexProjector projector = new IrReferenceIndexProjector(mapper);
        projector.rebuildDraftIndex(7L, "orders", new IrCodec().decode(document()));

        ArgumentCaptor<YcRefIndex> captor = ArgumentCaptor.forClass(YcRefIndex.class);
        verify(mapper, times(3)).insert(captor.capture());
        List<YcRefIndex> rows = captor.getAllValues();
        assertTrue(rows.stream().anyMatch(row -> "SCRIPT".equals(row.getRefType())
                && "risk@2".equals(row.getRefKey())));
        assertTrue(rows.stream().anyMatch(row -> "COMPONENT_REF".equals(row.getRefType())
                && "payments@3".equals(row.getRefKey())));
        assertTrue(rows.stream().anyMatch(row -> "DATA_OPERATION".equals(row.getRefType())
                && "orders@1".equals(row.getRefKey())));
        assertTrue(rows.stream().allMatch(row -> "DRAFT".equals(row.getSource())
                && Integer.valueOf(0).equals(row.getVersionNo())));
    }



    @Test
    void projectsImmutableVersionReferencesWithTheirVersionNumber() {
        YcRefIndexMapper mapper = activeReferences();
        when(mapper.insert(any(YcRefIndex.class))).thenReturn(1);
        IrReferenceIndexProjector projector = new IrReferenceIndexProjector(mapper);

        projector.projectVersionIndex(7L, "orders", 3, new IrCodec().decode(document()));

        ArgumentCaptor<YcRefIndex> captor = ArgumentCaptor.forClass(YcRefIndex.class);
        verify(mapper, times(3)).insert(captor.capture());
        assertTrue(captor.getAllValues().stream().allMatch(row ->
                "VERSION".equals(row.getSource()) && Integer.valueOf(3).equals(row.getVersionNo())));
    }

    @Test
    void indexInsertFailureStopsTheVersionTransaction() {
        YcRefIndexMapper mapper = activeReferences();
        when(mapper.insert(any(YcRefIndex.class))).thenReturn(0);
        IrReferenceIndexProjector projector = new IrReferenceIndexProjector(mapper);

        RuntimeException failure = assertThrows(RuntimeException.class, () ->
                projector.projectVersionIndex(7L, "orders", 3, new IrCodec().decode(document())));

        assertEquals("引用索引写入失败", failure.getMessage());
    }

    private static YcRefIndexMapper activeReferences() {
        var mapper = mock(YcRefIndexMapper.class);
        when(mapper.lockOperationReference(anyString())).thenReturn("0");
        when(mapper.lockScriptReference(anyString())).thenReturn("0");
        return mapper;
    }



    private static String document() {
        return "{\"schemaVersion\":\"1.1\",\"chain\":{\"code\":\"orders\",\"name\":\"Orders\",\"version\":\"1\",\"root\":{"
                + "\"id\":\"root\",\"type\":\"THEN\",\"children\":["
                + "{\"id\":\"script\",\"type\":\"SCRIPT\",\"language\":\"groovy\",\"scriptRef\":{\"scriptCode\":\"risk\",\"version\":\"2\",\"functionLibraryVersion\":\"none\"},\"inputMap\":{},\"outputMap\":{},\"extensions\":{}},"
                + "{\"id\":\"ref\",\"type\":\"COMPONENT_REF\",\"componentRef\":{\"code\":\"payments\",\"version\":\"3\"},\"inputMap\":{},\"outputMap\":{},\"extensions\":{}},"
                + "{\"id\":\"ds\",\"type\":\"COMPONENT\",\"component\":\"dataOperation\",\"config\":{\"operationCode\":\"orders\",\"operationVersion\":\"1\"},\"extensions\":{}}],\"extensions\":{}},\"variables\":[]},"
                + "\"limits\":{\"timeoutMs\":30000,\"maxIterations\":1000,\"maxParallelism\":16,\"maxDepth\":32,\"maxNodeExecutions\":10000,\"maxContextBytes\":10485760},"
                + "\"ui\":{\"positions\":{\"root\":{\"x\":0,\"y\":0},\"script\":{\"x\":0,\"y\":0},\"ref\":{\"x\":0,\"y\":0},\"ds\":{\"x\":0,\"y\":0}},\"viewport\":{\"x\":0,\"y\":0,\"zoom\":1},\"notes\":{},\"collapsedNodeIds\":[]}}";
    }
}
