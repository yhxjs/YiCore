/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.script.ScriptVersionService;
import com.yicore.engine.version.YcRefIndexService;
import com.yicore.engine.version.RetainedVersionReferenceService;
import com.yicore.engine.version.ChainPublishStatus;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class YcScriptServiceImplTest {

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        TableInfoHelper.initTableInfo(assistant, YcScript.class);
    }

    @Test
    void scriptDraftUpdateCannotBypassEnableGovernance() {
        YcScriptMapper mapper = mock(YcScriptMapper.class);
        RegistryClusterSyncPublisherPort publisher = mock(RegistryClusterSyncPublisherPort.class);
        ScriptVersionService versions = mock(ScriptVersionService.class);
        YcScriptServiceImpl service = scriptService(mapper, publisher, versions);
        YcScript script = script(2L, "risk", 1, 4, 9L);
        when(mapper.selectById(2L)).thenReturn(script);
        when(versions.save(anyLong(), any(Integer.class), anyString(), anyString()))
                .thenReturn(new YcScriptVersion());
        when(mapper.updateById(any(YcScript.class))).thenReturn(1);

        YcScriptDTO dto = new YcScriptDTO();
        dto.setId(2L);
        dto.setVersion(1);
        dto.setScriptCode("risk");
        dto.setLanguage("groovy");
        dto.setScriptData("return 1");
        dto.setEnable(0);
        service.update(dto);

        ArgumentCaptor<YcScript> patch = ArgumentCaptor.forClass(YcScript.class);
        verify(versions).save(eq(2L), eq(1), eq("return 1"), anyString());
        verify(mapper).updateById(patch.capture());
        assertEquals(2L, patch.getValue().getId());
        assertEquals("risk", patch.getValue().getScriptName());
        assertNull(patch.getValue().getEnable());
        verify(publisher, never()).publishAfterCommit(any(RegistrySyncEvent.class));
    }

    @Test
    void scriptEnableCasFailureDoesNotPublish() {
        YcScriptMapper mapper = mock(YcScriptMapper.class);
        RegistryClusterSyncPublisherPort publisher = mock(RegistryClusterSyncPublisherPort.class);
        YcScriptServiceImpl service = scriptService(mapper, publisher, mock(ScriptVersionService.class));
        when(mapper.selectById(5L)).thenReturn(script(5L, "risk", 0, 6, 13L));
        when(mapper.update(isNull(), any())).thenReturn(0);

        assertThrows(RuntimeException.class, () -> service.enable(5L, 1));
        verify(publisher, never()).publishAfterCommit(any(RegistrySyncEvent.class));
    }

    @Test
    void listClampsPageAndSize() {
        YcScriptMapper mapper = mock(YcScriptMapper.class);
        when(mapper.selectPage(any(Page.class), any())).thenAnswer(call -> call.getArgument(0));
        var service = scriptService(mapper, mock(RegistryClusterSyncPublisherPort.class),
                mock(ScriptVersionService.class));
        var query = new YcScriptQueryDTO();
        query.setCurrent(-1);
        query.setSize(Integer.MAX_VALUE);

        service.list(query);

        var page = ArgumentCaptor.forClass(Page.class);
        verify(mapper).selectPage(page.capture(), any());
        assertEquals(1, page.getValue().getCurrent());
        assertEquals(100, page.getValue().getSize());
    }

    private static YcScriptServiceImpl scriptService(YcScriptMapper mapper,
                                                     RegistryClusterSyncPublisherPort publisher,
                                                     ScriptVersionService versions) {
        return new YcScriptServiceImpl(mapper, publisher,
                mock(YcRefIndexService.class), versions, org.mockito.Mockito.mock(com.yicore.engine.security.ResourceAccessService.class),
                mock(RetainedVersionReferenceService.class));
    }

    private static YcScript script(long id, String code, int enable, int published, long revision) {
        YcScript script = new YcScript();
        script.setId(id);
        script.setScriptCode(code);
        script.setScriptName(code);
        script.setLanguage("groovy");
        script.setScriptData("return 1");
        script.setSourceHash("s".repeat(64));
        script.setEnable(enable);
        script.setVersion(1);
        script.setDraftVersionNo(published);
        script.setPublishedVersionNo(published);
        script.setRegistryRevision(revision);
        script.setPublishStatus(ChainPublishStatus.PUBLISHED);
        script.setDelFlag("0");
        return script;
    }
}
