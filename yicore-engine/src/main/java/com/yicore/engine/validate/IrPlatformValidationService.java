/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

/**
 * Strict IR platform dependency validation and hash-bound receipt writeback.
 */
public interface IrPlatformValidationService {

    /**
     * Validates the exact draft version identified by the caller and writes a
     * receipt only while that same draft/hash is still current.
     */
    ValidationReceipt validate(Long chainId, Integer versionNo, String compiledHash, String actor);

    ValidationReceipt validateComponent(Long componentId, Integer versionNo, String compiledHash, String actor);

    ValidationReceipt checkPublication(Long chainId, Integer versionNo, String compiledHash);

    void requirePublicationReferences(com.yicore.runtime.ir.IrDocument document);
}
