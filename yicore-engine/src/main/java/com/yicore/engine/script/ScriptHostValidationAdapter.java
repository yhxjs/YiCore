/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import com.yicore.runtime.script.ScriptValidationRequest;
import com.yicore.runtime.script.ScriptValidationResult;
import com.yicore.script.host.ScriptHostExecutor;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Bridges draft VALIDATE calls to the process-isolated ScriptHost. */
public final class ScriptHostValidationAdapter implements ScriptValidationPort {
    private final ScriptHostExecutor host;
    private final Supplier<String> requestIds;

    public ScriptHostValidationAdapter(ScriptHostExecutor host) {
        this(host, () -> UUID.randomUUID().toString());
    }

    public ScriptHostValidationAdapter(ScriptHostExecutor host, Supplier<String> requestIds) {
        this.host = Objects.requireNonNull(host, "host");
        this.requestIds = Objects.requireNonNull(requestIds, "requestIds");
    }

    @Override
    public ScriptValidationOutcome validate(String scriptCode, String version,
                                            String language, String source) {
        ScriptValidationResult result = host.validate(new ScriptValidationRequest(
                requestIds.get(), language, scriptCode, version, source));
        if (result == null) {
            return ScriptValidationOutcome.failure("VALIDATE_UNAVAILABLE", "validation host returned no result");
        }
        return result.success()
                ? ScriptValidationOutcome.ok()
                : ScriptValidationOutcome.failure(
                        result.error().code(), result.error().message());
    }
}
