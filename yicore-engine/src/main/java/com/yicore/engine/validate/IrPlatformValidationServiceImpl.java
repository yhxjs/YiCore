/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.version.ChainPublishStatus;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.runtime.compile.CompileException;
import com.yicore.runtime.compile.CompiledChain;
import com.yicore.runtime.compile.RuntimeCompiler;
import com.yicore.runtime.ir.IrDocument;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Performs platform checks against the immutable IR version and records a
 * report only when the caller's exact draft/hash is still current.
 *
 * <p>All dependency references come from the decoded {@link IrDocument} tree.</p>
 */
@Service
public class IrPlatformValidationServiceImpl implements IrPlatformValidationService {

    private static final String DEL_NORMAL = "0";
    private static final String REF_COMPONENT = "COMPONENT";

    private final YcChainMapper chainMapper;
    private final YcChainVersionMapper versionMapper;
    private final IrReferenceValidationService referenceValidationService;
    private final RuntimeCompiler runtimeCompiler;
    private final ObjectMapper objectMapper;
    private final ResourceAccessService resourceAccess;
    private final com.yicore.runtime.ir.IrCodec irCodec = new com.yicore.runtime.ir.IrCodec();

    public IrPlatformValidationServiceImpl(
            YcChainMapper chainMapper,
            YcChainVersionMapper versionMapper,
            IrReferenceValidationService referenceValidationService,
            RuntimeCompiler runtimeCompiler,
            ObjectMapper objectMapper, ResourceAccessService resourceAccess
    ) {
        this.chainMapper = Objects.requireNonNull(chainMapper, "chainMapper");
        this.versionMapper = Objects.requireNonNull(versionMapper, "versionMapper");
        this.referenceValidationService = Objects.requireNonNull(
                referenceValidationService, "referenceValidationService");
        this.runtimeCompiler = Objects.requireNonNull(runtimeCompiler, "runtimeCompiler");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper").findAndRegisterModules();
        this.resourceAccess = Objects.requireNonNull(resourceAccess, "resourceAccess");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ValidationReceipt validate(Long chainId, Integer versionNo, String compiledHash, String actor) {
        validateRequest(chainId, versionNo, compiledHash);
        resourceAccess.require(Type.FLOW, chainId, "flow:validate");
        return validateAuthorized(chainId, versionNo, compiledHash, actor);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ValidationReceipt validateComponent(Long componentId, Integer versionNo, String compiledHash, String actor) {
        validateRequest(componentId, versionNo, compiledHash);
        resourceAccess.requireOwnedRules(componentId, "component:edit");
        return validateAuthorized(componentId, versionNo, compiledHash, actor);
    }

    private ValidationReceipt validateAuthorized(Long chainId, Integer versionNo, String compiledHash, String actor) {
        String operator = StringUtils.defaultIfBlank(actor, SecurityContext.currentUsernameOrSystem());

        YcChain chain = requireChain(chainId);
        ValidationReceipt receipt = checkAuthorized(chainId, versionNo, compiledHash, chain);
        boolean success = receipt.success();
        String reportJson = reportJson(receipt, chain, chainId, operator);

        YcChain current = requireChainForUpdate(chainId);
        assertCurrentDraft(current, versionNo, compiledHash);
        if (Objects.equals(current.getPublishedVersionNo(), versionNo)) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "校验期间版本已发布，丢弃静态校验报告: chainId=" + chainId);
        }
        int versionRows = versionMapper.updateValidationReceipt(chainId, versionNo, compiledHash, reportJson, operator);
        if (versionRows != 1) throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                "校验报告写回时版本已变化: chainId=" + chainId + ", versionNo=" + versionNo);
        int chainRows = chainMapper.updateValidationStatus(chainId, versionNo, compiledHash,
                success ? ChainPublishStatus.READY_TO_PUBLISH : ChainPublishStatus.VALIDATE_FAILED, operator);
        if (chainRows != 1) throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                "校验状态写回时草稿已变化: chainId=" + chainId + ", versionNo=" + versionNo);
        return receipt;
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public ValidationReceipt checkPublication(Long chainId, Integer versionNo, String compiledHash) {
        validateRequest(chainId, versionNo, compiledHash);
        resourceAccess.require(Type.FLOW, chainId, "flow:validate");
        return checkAuthorized(chainId, versionNo, compiledHash, requireChain(chainId));
    }

    @Override
    public void requirePublicationReferences(IrDocument document) {
        referenceValidationService.requirePublicationReferences(document);
    }

    private ValidationReceipt checkAuthorized(Long chainId, Integer versionNo, String compiledHash, YcChain chain) {
        assertCurrentDraft(chain, versionNo, compiledHash);
        if (Objects.equals(chain.getPublishedVersionNo(), versionNo)) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                    "已发布版本不可写入静态校验凭据: chainId=" + chainId + ", versionNo=" + versionNo);
        }

        YcChainVersion version = versionMapper.selectExact(chainId, versionNo);
        if (version == null || !Objects.equals(version.getChainId(), chainId)
                || !Objects.equals(version.getVersionNo(), versionNo)
                || !compiledHash.equals(version.getCompiledHash())) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "版本或编译哈希已变化: chainId=" + chainId + ", versionNo=" + versionNo);
        }
        if (StringUtils.isBlank(version.getIrJson())) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                    "版本缺少严格 IR: chainId=" + chainId + ", versionNo=" + versionNo);
        }

        List<ValidateIssue> issues = new ArrayList<>();
        IrDocument document;
        try {
            document = irCodec.decode(version.getIrJson());
            assertIdentity(document, versionNo, chain.getChainName());
        } catch (RuntimeException failure) {
            issues.add(ValidateIssue.error("IR_SCHEMA", messageOf(failure)));
            document = null;
        }

        if (document != null) {
            resourceAccess.requireDraft(document.chain().root());
            compileAndCheckHash(document, compiledHash, issues);
            referenceValidationService.validate(document, issues);
        }

        boolean success = issues.stream().noneMatch(issue -> issue != null
                && "ERROR".equalsIgnoreCase(issue.getSeverity()));
        return new ValidationReceipt(
                versionNo, compiledHash, success, issues, Instant.now());
    }

    private void compileAndCheckHash(IrDocument document, String expectedHash,
                                     List<ValidateIssue> issues) {
        try {
            CompiledChain compiled = runtimeCompiler.compile(document);
            if (compiled == null || !expectedHash.equals(compiled.semanticHash())) {
                issues.add(ValidateIssue.error(
                        "COMPILED_HASH_MISMATCH",
                        "Runtime 编译哈希与版本凭据不一致",
                        document.chain().root().id(), REF_COMPONENT, document.chain().code()));
            }
        } catch (CompileException failure) {
            issues.add(ValidateIssue.error(failure.code(), messageOf(failure),
                    null, REF_COMPONENT, document.chain().code()));
        } catch (RuntimeException failure) {
            issues.add(ValidateIssue.error("IR_COMPILE_FAILED", messageOf(failure),
                    null, REF_COMPONENT, document.chain().code()));
        }
    }

    private YcChain requireChain(Long chainId) {
        YcChain chain = chainMapper.selectById(chainId);
        if (chain == null || !DEL_NORMAL.equals(chain.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    "链不存在: " + chainId);
        }
        return chain;
    }

    private YcChain requireChainForUpdate(Long chainId) {
        YcChain chain = chainMapper.selectByIdForUpdate(chainId);
        if (chain == null || !DEL_NORMAL.equals(chain.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    "链不存在: " + chainId);
        }
        return chain;
    }

    private static void validateRequest(Long chainId, Integer versionNo, String compiledHash) {
        if (chainId == null || versionNo == null || versionNo <= 0 || StringUtils.isBlank(compiledHash)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "chainId、versionNo 和 compiledHash 必须完整");
        }
    }

    private static void assertCurrentDraft(YcChain chain, Integer versionNo, String compiledHash) {
        if (!Objects.equals(chain.getDraftVersionNo(), versionNo)
                || !compiledHash.equals(chain.getCompiledHash())) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "客户端版本/hash 已过期: chainId=" + chain.getId());
        }
    }

    private static void assertIdentity(IrDocument document, Integer versionNo, String chainName) {
        String expectedVersion = Integer.toString(versionNo);
        if (document.chain() == null || !expectedVersion.equals(document.chain().version())) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                    "IR chain.version 与不可变版本不一致");
        }
        if (StringUtils.isBlank(document.chain().code())
                || StringUtils.isBlank(chainName)
                || !chainName.equals(document.chain().code())) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                    "IR chain.code 与链主记录不一致");
        }
    }

    private String reportJson(ValidationReceipt receipt, YcChain chain, Long chainId,
                              String operator) {
        ValidateReport report = new ValidateReport();
        report.setPassed(receipt.success());
        report.setChainId(chainId);
        report.setChainName(chain.getChainName());
        report.setDraftVersionNo(receipt.versionNo());
        report.setCompiledHash(receipt.compiledHash());
        report.setValidatedAt(receipt.validatedAt().toString());
        report.setOperator(operator);
        report.setIssues(receipt.issues());
        report.setIssueCount(receipt.issues().size());
        try {
            return objectMapper.writeValueAsString(report);
        } catch (Exception failure) {
            throw new EnginePlatformException(EngineErrorCode.PERSISTENCE_FAILED,
                    "校验报告序列化失败", failure);
        }
    }

    private static String messageOf(Throwable failure) {
        return StringUtils.defaultIfBlank(failure.getMessage(), failure.getClass().getSimpleName());
    }
}
