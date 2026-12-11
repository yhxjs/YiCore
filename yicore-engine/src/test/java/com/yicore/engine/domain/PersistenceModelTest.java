/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.dto.YcScriptQueryDTO;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.domain.po.YcExecLog;
import com.yicore.engine.domain.po.YcExecStep;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceModelTest {

    @Test
    void mapsPersistenceFieldsAndScriptVersionTable() throws Exception {
        TableInfo scriptVersion = tableInfo(YcScriptVersion.class);
        assertEquals("yc_script_version", scriptVersion.getTableName());
        assertEquals(Map.ofEntries(
                Map.entry("scriptId", "script_id"),
                Map.entry("versionNo", "version_no"),
                Map.entry("sourceHash", "source_hash"),
                Map.entry("validateReportJson", "validate_report_json")
        ), selectedColumns(scriptVersion, Set.of(
                "scriptId", "versionNo", "sourceHash", "validateReportJson")));
        assertTrue(BaseMapper.class.isAssignableFrom(YcScriptVersionMapper.class));

        assertFields(YcChain.class,
                "irJson", "irSchemaVersion", "compiledHash", "registryRevision");
        assertFields(YcChainVersion.class, "irJson", "irSchemaVersion", "compiledHash");
        assertFields(YcScript.class, "scriptCode", "sourceHash", "draftVersionNo",
                "publishedVersionNo", "publishStatus", "registryRevision");
        assertFields(YcExecLog.class,
                "chainVersion", "compiledHash", "traceStatus", "lastEventSequence");
        assertFields(YcExecStep.class,
                "eventType", "attempt", "chainCode", "chainVersion", "detailJson");

        assertEquals(String.class, field(YcChain.class, "compiledHash").getType());
        assertEquals(Long.class, field(YcChain.class, "registryRevision").getType());
        assertEquals(String.class, field(YcScript.class, "sourceHash").getType());
        assertEquals(Long.class, field(YcExecLog.class, "lastEventSequence").getType());
    }

    @Test
    void exposesPersistenceDtoAndVoFields() throws Exception {
        assertFields(YcScriptDTO.class, "id", "scriptCode", "scriptName",
                "language", "scriptData", "enable", "version");

        assertFields(YcScriptQueryDTO.class, "scriptCode");
        assertFields(YcScriptVO.class, "scriptData", "scriptCode", "sourceHash",
                "draftVersionNo", "publishedVersionNo", "publishStatus", "registryRevision");
        assertFields(YcExecLogVO.class,
                "chainVersion", "compiledHash", "traceStatus", "lastEventSequence");
        assertFields(YcExecStepVO.class,
                "eventType", "attempt", "chainCode", "chainVersion", "detailJson");
    }

    @Test
    void freezesStablePlatformErrorCodes() {
        assertEquals(Set.of(
                "INVALID_REQUEST", "RESOURCE_NOT_FOUND", "CONCURRENT_MODIFICATION",
                "VALIDATION_FAILED", "PERSISTENCE_FAILED", "REGISTRY_UNAVAILABLE",
                "EXECUTION_CAPACITY_EXCEEDED"
        ), Arrays.stream(EngineErrorCode.values()).map(Enum::name).collect(Collectors.toSet()));

        EnginePlatformException failure = new EnginePlatformException(
                EngineErrorCode.VALIDATION_FAILED, "invalid draft");
        assertSame(EngineErrorCode.VALIDATION_FAILED, failure.code());
        assertEquals("invalid draft", failure.getMessage());
    }

    private static TableInfo tableInfo(Class<?> type) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        return TableInfoHelper.initTableInfo(assistant, type);
    }

    private static Map<String, String> selectedColumns(TableInfo info, Set<String> properties) {
        return info.getFieldList().stream()
                .filter(field -> properties.contains(field.getProperty()))
                .collect(Collectors.toMap(field -> field.getProperty(), field -> field.getColumn()));
    }

    private static void assertFields(Class<?> type, String... names) throws Exception {
        for (String name : names) {
            field(type, name);
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        return type.getDeclaredField(name);
    }
}
