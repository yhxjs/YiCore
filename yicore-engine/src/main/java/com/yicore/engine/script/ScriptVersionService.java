/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.script;

import com.yicore.engine.domain.po.YcScriptVersion;

public interface ScriptVersionService {
    YcScriptVersion create(String scriptCode, String scriptName, String language,
                           String source, String actor);

    YcScriptVersion save(long scriptId, int optimisticVersion, String source, String actor);

    ScriptValidationReceipt validate(long scriptId, int versionNo, String sourceHash, String actor);

    YcScriptVersion publish(long scriptId, int versionNo, String sourceHash, String actor);
}
