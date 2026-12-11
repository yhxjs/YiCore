/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.web;

import com.yicore.engine.domain.dto.YcJobTriggerDTO;
import com.yicore.engine.domain.dto.YcScriptDTO;
import com.yicore.engine.domain.dto.YcScriptValidateDTO;
import com.yicore.engine.domain.vo.YcExecLogVO;
import com.yicore.engine.domain.vo.YcExecStepVO;
import com.yicore.engine.domain.vo.YcJobTriggerVO;
import com.yicore.engine.domain.vo.YcScriptVO;
import com.yicore.engine.execute.CallbackPayload;
import com.yicore.engine.interaction.config.InteractionConsumerView;
import com.yicore.engine.validate.ValidateReport;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.converter.ResolvedSchema;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiExternalIdContractTest {

    private static final List<Class<?>> EXTERNAL_MODELS = List.of(
            YcScriptVO.class,
            YcExecLogVO.class,
            YcExecStepVO.class,
            YcJobTriggerVO.class,
            InteractionConsumerView.class,
            ValidateReport.class,
            CallbackPayload.class,
            YcJobTriggerDTO.class,
            YcScriptDTO.class,
            YcScriptValidateDTO.class);

    private static final Map<Class<?>, List<String>> REQUIRED_EXTERNAL_ID_FIELDS = Map.ofEntries(
            Map.entry(CallbackPayload.class, List.of("execId")),
            Map.entry(YcJobTriggerDTO.class, List.of("id", "chainId")),
            Map.entry(YcScriptDTO.class, List.of("id")),
            Map.entry(YcScriptValidateDTO.class, List.of("id")));

    @Test
    void requestAndCallbackIdsDeclareTheirStringJsonContract() throws Exception {
        for (Map.Entry<Class<?>, List<String>> entry : REQUIRED_EXTERNAL_ID_FIELDS.entrySet()) {
            for (String fieldName : entry.getValue()) {
                Field field = entry.getKey().getDeclaredField(fieldName);
                assertTrue(field.isAnnotationPresent(JsonLongId.class),
                        () -> entry.getKey().getSimpleName() + "." + fieldName
                                + " must declare the external string ID contract");
            }
        }
    }

    @Test
    void jsonLongIdsAreDocumentedAsDecimalStrings() {
        for (Class<?> modelType : EXTERNAL_MODELS) {
            ResolvedSchema resolved = ModelConverters.getInstance(true)
                    .resolveAsResolvedSchema(new AnnotatedType(modelType));
            Schema<?> modelSchema = schemaFor(modelType, resolved);
            for (Field field : modelType.getDeclaredFields()) {
                if (!field.isAnnotationPresent(JsonLongId.class)) {
                    continue;
                }
                Schema<?> property = modelSchema.getProperties().get(field.getName());
                assertNotNull(property,
                        () -> modelType.getSimpleName() + "." + field.getName() + " is undocumented");
                assertTrue("string".equals(property.getType())
                                || property.getTypes() != null && property.getTypes().contains("string"),
                        () -> modelType.getSimpleName() + "." + field.getName()
                                + " must match its JSON string representation");
                assertEquals("int64", property.getFormat(),
                        () -> modelType.getSimpleName() + "." + field.getName()
                                + " must retain its decimal long format");
            }
        }
    }

    private static Schema<?> schemaFor(Class<?> modelType, ResolvedSchema resolved) {
        Map<String, Schema> referenced = resolved.referencedSchemas;
        Schema<?> schema = referenced.get(modelType.getSimpleName());
        return schema != null ? schema : resolved.schema;
    }
}
