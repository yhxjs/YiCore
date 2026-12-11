/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ScriptVersionServiceTest {

    private YcScriptMapper scriptMapper;
    private YcScriptVersionMapper versionMapper;
    private ScriptValidationPort validationPort;
    private RegistryClusterSyncPublisherPort publisher;
    private ScriptVersionServiceImpl service;

    @BeforeEach
    void setUp() {
        scriptMapper = mock(YcScriptMapper.class);
        versionMapper = mock(YcScriptVersionMapper.class);
        validationPort = mock(ScriptValidationPort.class);
        publisher = mock(RegistryClusterSyncPublisherPort.class);
        service = new ScriptVersionServiceImpl(scriptMapper, versionMapper, validationPort, new ObjectMapper(), publisher);
    }

    @Test
    void createInsertsVersionBeforeMainAndUsesUtf8SourceHash() {
        when(scriptMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(versionMapper.insert(any(YcScriptVersion.class))).thenReturn(1);
        when(scriptMapper.insert(any(YcScript.class))).thenReturn(1);

        String source = "println('你好')\r\n";
        YcScriptVersion result = service.create("risk", "Risk", "groovy", source, "alice");

        assertEquals(1, result.getVersionNo());
        assertEquals(sha256(source), result.getSourceHash());
        InOrder order = inOrder(versionMapper, scriptMapper);
        order.verify(versionMapper).insert(any(YcScriptVersion.class));
        order.verify(scriptMapper).insert(any(YcScript.class));
    }

    @Test
    void saveRejectsOptimisticConflictBeforeVersionInsert() {
        YcScript script = script(7L, 2, 1, "risk", "groovy", "hash");
        when(scriptMapper.selectByIdForUpdate(7L)).thenReturn(script);

        assertThrows(RuntimeException.class, () -> service.save(7L, 1, "next", "alice"));
        verify(versionMapper, never()).insert(any(YcScriptVersion.class));
    }

    @Test
    void validatePassesExactSourceToPortAndWritesHashBoundReceipt() {
        YcScript script = script(8L, 1, 1, "risk", "groovy", "hash-1");
        YcScriptVersion version = version(8L, 1, "groovy", "source", "hash-1");
        when(scriptMapper.selectById(8L)).thenReturn(script);
        when(scriptMapper.selectByIdForUpdate(8L)).thenReturn(script);
        when(versionMapper.selectExact(8L, 1)).thenReturn(version);
        when(validationPort.validate("risk", "1", "groovy", "source"))
                .thenReturn(ScriptValidationOutcome.ok());
        when(versionMapper.updateValidationReceipt(anyLong(), anyInt(), anyString(), anyString(), anyString()))
                .thenReturn(1);
        when(scriptMapper.updateValidationStatus(anyLong(), anyInt(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        ScriptValidationReceipt receipt = service.validate(8L, 1, "hash-1", "alice");

        assertTrue(receipt.success());
        verify(validationPort).validate("risk", "1", "groovy", "source");
        verify(versionMapper).updateValidationReceipt(eq(8L), eq(1), eq("hash-1"), anyString(), eq("alice"));
        verify(scriptMapper).updateValidationStatus(eq(8L), eq(1), eq("hash-1"), eq("READY_TO_PUBLISH"), eq("alice"));
    }

    @Test
    void publishMovesPointerWithoutCopyingVersion() {
        YcScript script = script(9L, 1, 1, "risk", "groovy", "hash-1");
        YcScriptVersion version = version(9L, 1, "groovy", "source", "hash-1");
        version.setValidateReportJson("{\"success\":true,\"versionNo\":1,\"sourceHash\":\"hash-1\"}");
        when(scriptMapper.selectByIdForUpdate(9L)).thenReturn(script);
        when(versionMapper.selectExact(9L, 1)).thenReturn(version);
        when(versionMapper.updatePublishAction(9L, 1, "hash-1")).thenReturn(1);
        when(scriptMapper.update(any(), any())).thenReturn(1);

        YcScriptVersion result = service.publish(9L, 1, "hash-1", "alice");

        assertEquals(1, result.getVersionNo());
        verify(versionMapper, never()).insert(any(YcScriptVersion.class));
        verify(versionMapper).updatePublishAction(9L, 1, "hash-1");
        ArgumentCaptor<UpdateWrapper> updateCaptor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(scriptMapper).update(isNull(YcScript.class), updateCaptor.capture());
        assertTrue(updateCaptor.getValue().getSqlSegment().contains("source_hash"));
        ArgumentCaptor<RegistrySyncEvent> eventCaptor = ArgumentCaptor.forClass(RegistrySyncEvent.class);
        verify(publisher).publishAfterCommit(eventCaptor.capture());
        assertEquals("risk", eventCaptor.getValue().resourceCode());
        assertEquals("1", eventCaptor.getValue().version());
        assertEquals("hash-1", eventCaptor.getValue().hash());
        assertEquals(1L, eventCaptor.getValue().governanceRevision());
    }

    @Test
    void publishRejectsSuccessfulReportBoundToAnotherSourceHash() {
        YcScript script = script(10L, 1, 1, "risk", "groovy", "hash-1");
        YcScriptVersion version = version(10L, 1, "groovy", "source", "hash-1");
        version.setValidateReportJson("{\"success\":true,\"versionNo\":1,\"sourceHash\":\"hash-2\"}");
        when(scriptMapper.selectByIdForUpdate(10L)).thenReturn(script);
        when(versionMapper.selectExact(10L, 1)).thenReturn(version);

        assertThrows(RuntimeException.class, () -> service.publish(10L, 1, "hash-1", "alice"));
        verify(scriptMapper, never()).update(any(), any());
    }

    @Test
    void failedValidateWritesFailedStatusAndKeepsSourceImmutable() {
        YcScript script = script(21L, 3, 3, "risk", "groovy", "hash-3");
        YcScriptVersion version = version(21L, 3, "groovy", "unpublished", "hash-3");
        when(scriptMapper.selectById(21L)).thenReturn(script);
        when(scriptMapper.selectByIdForUpdate(21L)).thenReturn(script);
        when(versionMapper.selectExact(21L, 3)).thenReturn(version);
        when(validationPort.validate("risk", "3", "groovy", "unpublished"))
                .thenReturn(ScriptValidationOutcome.failure("YC-SCRIPT-COMPILE", "syntax"));
        when(versionMapper.updateValidationReceipt(anyLong(), anyInt(), anyString(), anyString(), anyString()))
                .thenReturn(1);
        when(scriptMapper.updateValidationStatus(anyLong(), anyInt(), anyString(), anyString(), anyString()))
                .thenReturn(1);

        ScriptValidationReceipt receipt = service.validate(21L, 3, "hash-3", "alice");

        assertFalse(receipt.success());
        verify(validationPort).validate("risk", "3", "groovy", "unpublished");
        verify(scriptMapper).updateValidationStatus(21L, 3, "hash-3", "VALIDATE_FAILED", "alice");
        verify(versionMapper).updateValidationReceipt(eq(21L), eq(3), eq("hash-3"),
                argThat(report -> report.contains("YC-SCRIPT-COMPILE")), eq("alice"));
    }

    @Test
    void publishedVersionCannotBeRevalidated() {
        YcScript script = script(22L, 4, 4, "risk", "groovy", "hash-4");
        script.setPublishedVersionNo(4);
        when(scriptMapper.selectById(22L)).thenReturn(script);

        assertThrows(RuntimeException.class, () -> service.validate(22L, 4, "hash-4", "alice"));

        verifyNoInteractions(validationPort);
        verify(versionMapper, never()).updateValidationReceipt(anyLong(), anyInt(), anyString(), anyString(), anyString());
    }

    @Test
    void draftChangeDuringValidationDiscardsReport() {
        YcScript original = script(23L, 1, 1, "risk", "groovy", "hash-1");
        YcScript changed = script(23L, 2, 2, "risk", "groovy", "hash-2");
        YcScriptVersion version = version(23L, 1, "groovy", "draft", "hash-1");
        when(scriptMapper.selectById(23L)).thenReturn(original);
        when(scriptMapper.selectByIdForUpdate(23L)).thenReturn(changed);
        when(versionMapper.selectExact(23L, 1)).thenReturn(version);
        when(validationPort.validate("risk", "1", "groovy", "draft"))
                .thenReturn(ScriptValidationOutcome.ok());

        assertThrows(RuntimeException.class, () -> service.validate(23L, 1, "hash-1", "alice"));

        verify(versionMapper, never()).updateValidationReceipt(anyLong(), anyInt(), anyString(), anyString(), anyString());
        verify(scriptMapper, never()).updateValidationStatus(anyLong(), anyInt(), anyString(), anyString(), anyString());
    }

    private static YcScript script(long id, int version, int draft, String code,
                                   String language, String hash) {
        YcScript script = new YcScript();
        script.setId(id);
        script.setScriptCode(code);
        script.setScriptName(code);
        script.setLanguage(language);
        script.setVersion(version);
        script.setDraftVersionNo(draft);
        script.setRegistryRevision(0L);
        script.setSourceHash(hash);
        script.setEnable(1);
        script.setDelFlag("0");
        script.setPublishStatus("DRAFT_ONLY");
        return script;
    }

    private static YcScriptVersion version(long scriptId, int no, String language,
                                           String source, String hash) {
        YcScriptVersion version = new YcScriptVersion();
        version.setScriptId(scriptId);
        version.setVersionNo(no);
        version.setLanguage(language);
        version.setSource(source);
        version.setSourceHash(hash);
        return version;
    }

    private static String sha256(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
