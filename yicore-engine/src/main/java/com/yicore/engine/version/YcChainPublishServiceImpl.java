/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.version;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yicore.common.security.SecurityContext;
import com.yicore.engine.security.ResourceAccessService;
import com.yicore.engine.security.ResourceAccessService.Type;
import com.yicore.engine.cluster.RegistryClusterSyncPublisherPort;
import com.yicore.engine.cluster.RegistryResourceType;
import com.yicore.engine.cluster.RegistrySyncAction;
import com.yicore.engine.cluster.RegistrySyncEvent;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.observability.OperationalMetrics;
import com.yicore.engine.validate.IrPlatformValidationService;
import com.yicore.engine.validate.ValidationReceipt;
import com.yicore.runtime.ir.IrCodec;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;

/** Publishes the exact validated business document artifact. */
@Service
@RequiredArgsConstructor
public class YcChainPublishServiceImpl implements YcChainPublishService {

    private static final String DEL_NORMAL = "0";

    private final YcChainMapper chainMapper;
    private final YcChainVersionMapper versionMapper;
    private final ObjectMapper objectMapper;
    private final RegistryClusterSyncPublisherPort registryPublisher;
    private final ResourceAccessService resourceAccess;
    private IrPlatformValidationService platformValidationService;
    private OperationalMetrics operationalMetrics;
    private com.yicore.engine.flow.FlowDocumentAuthority documentAuthority;
    private com.yicore.engine.runtime.registry.ReleaseDependencies releases;
    private com.yicore.runtime.compile.RuntimeCompiler dependencyCompiler;
    private org.springframework.transaction.support.TransactionTemplate publicationTransaction;
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    private com.yicore.engine.flow.FlowReleasePackageService releasePackages;
    @Autowired public void setJdbcTemplate(org.springframework.jdbc.core.JdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Autowired public void setFlowReleasePackageService(com.yicore.engine.flow.FlowReleasePackageService releasePackages) { this.releasePackages = releasePackages; }
    @Autowired
    public void setTransactionManager(org.springframework.transaction.PlatformTransactionManager manager) {
        publicationTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        publicationTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    @Autowired
    public void setReleaseDependencies(com.yicore.engine.runtime.registry.ReleaseDependencies releases, com.yicore.runtime.compile.RuntimeCompiler compiler) { this.releases = releases; this.dependencyCompiler = compiler; }

    @Autowired
    public void setDocumentAuthority(com.yicore.engine.flow.FlowDocumentAuthority documentAuthority) {
        this.documentAuthority = documentAuthority;
    }

    private final IrCodec irCodec = IrCodec.shared();

    @Autowired
    public void setPlatformValidationService(IrPlatformValidationService platformValidationService) {
        this.platformValidationService = platformValidationService;
    }

    @Autowired(required = false)
    public void setOperationalMetrics(OperationalMetrics operationalMetrics) {
        this.operationalMetrics = operationalMetrics;
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public void publish(Long chainId, Integer draftVersionNo, String compiledHash) {
        observePublication("publish",
                () -> publishStrict(chainId, draftVersionNo, compiledHash));
    }

    private void publishStrict(Long chainId, Integer draftVersionNo, String compiledHash) {
        resourceAccess.require(Type.FLOW, chainId, "flow:publish");
        if (draftVersionNo == null || draftVersionNo <= 0 || StringUtils.isBlank(compiledHash)) {
            throw new EnginePlatformException(EngineErrorCode.INVALID_REQUEST,
                    "draftVersionNo 和 compiledHash 必须完整");
        }
        var checked = documentAuthority.checkPublication(chainId, draftVersionNo, compiledHash);
        // 回归、编译及平台预检均不持事务；最终短事务重新核对草稿、样例、权限和固定依赖。
        YcChain precheck = chainMapper.selectById(chainId);
        if (precheck == null || !DEL_NORMAL.equals(precheck.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND, "业务流程不存在");
        }
        assertDraftState(precheck, draftVersionNo, compiledHash);
        YcChainVersion version = versionMapper.selectExact(chainId, draftVersionNo);
        if (version == null || !compiledHash.equals(version.getCompiledHash())
                || !isSuccessfulReport(version.getValidateReportJson(), draftVersionNo, compiledHash)) {
            throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                    "链版本缺少匹配的成功校验凭据");
        }
        resourceAccess.requireDraftJson(version.getIrJson());
        var document = irCodec.decode(version.getIrJson());
        var compiled = dependencyCompiler.compile(document);
        releases.requireExecutable(compiled);
        {
            ValidationReceipt receipt = platformValidationService.checkPublication(chainId, draftVersionNo, compiledHash);
            if (receipt == null || !receipt.success()) {
                throw new EnginePlatformException(EngineErrorCode.VALIDATION_FAILED,
                        "发布前平台校验失败");
            }
        }
        publicationTransaction.executeWithoutResult(status -> {
            try (var identity = resourceAccess.lockPublicationAuthorization()) {
                documentAuthority.lockAndRequireUnchanged(checked, compiledHash);
                resourceAccess.require(Type.FLOW, chainId, "flow:publish");
                resourceAccess.require(Type.FLOW, chainId, "flow:validate");
                releases.lockForPublication(compiled);
                resourceAccess.requireDraftJson(version.getIrJson());
                releases.requireExecutable(compiled);
                platformValidationService.requirePublicationReferences(document);
                publishChecked(chainId, draftVersionNo, compiledHash);
                documentAuthority.auditPublication(checked);
            }
        });
    }

    private void publishChecked(Long chainId, Integer draftVersionNo, String compiledHash) {
        YcChain chain = chainMapper.selectByIdForUpdate(chainId);
        if (chain == null || !DEL_NORMAL.equals(chain.getDelFlag())) {
            throw new EnginePlatformException(EngineErrorCode.RESOURCE_NOT_FOUND,
                    "链不存在: " + chainId);
        }
        assertDraftState(chain, draftVersionNo, compiledHash);
        if (versionMapper.updatePublishAction(chainId, draftVersionNo, compiledHash) <= 0) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "发布时链版本已变化");
        }
        String packageHash = releasePackages.create(chainId, draftVersionNo, compiledHash,
                SecurityContext.currentUsernameOrSystem());
        long revision = chain.getRegistryRevision();
        int optimisticVersion = chain.getVersion();
        UpdateWrapper<YcChain> update = new UpdateWrapper<>();
        update.eq("id", chainId)
                .eq("version", optimisticVersion)
                .eq("draft_version_no", draftVersionNo)
                .eq("compiled_hash", compiledHash)
                .set("published_version_no", draftVersionNo)
                .set("publish_status", ChainPublishStatus.PUBLISHED)
                .set("registry_revision", revision + 1L)
                .set("version", optimisticVersion + 1)
                .set("update_by", SecurityContext.currentUsernameOrSystem())
                .set("update_time", new Date());
        if (chainMapper.update(null, update) <= 0) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "发布时链草稿已变化");
        }
        registryPublisher.publishAfterCommit(new RegistrySyncEvent(
                RegistryResourceType.CHAIN, RegistrySyncAction.PUBLISH,
                chain.getChainName(), Integer.toString(draftVersionNo), compiledHash,
                revision + 1L, null, java.time.Instant.now()));
        var previousDevelopment = jdbc.query("SELECT version_no, revision FROM yc_flow_deployment WHERE chain_id = ? AND environment_code = 'development' FOR UPDATE",
                (r, i) -> new int[] { r.getInt(1), r.getInt(2) }, chainId);
        Integer previousVersion = previousDevelopment.isEmpty() ? null : previousDevelopment.getFirst()[0];
        long nextRevision = previousDevelopment.isEmpty() ? 1L : previousDevelopment.getFirst()[1] + 1L;
        String actor = SecurityContext.currentUsernameOrSystem();
        jdbc.update("""
                INSERT INTO yc_flow_deployment(chain_id, environment_code, version_no, compiled_hash, package_hash, revision, deployed_by, deploy_time)
                VALUES (?, 'development', ?, ?, ?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE version_no = VALUES(version_no), compiled_hash = VALUES(compiled_hash),
                    package_hash = VALUES(package_hash), revision = VALUES(revision), deploy_status = 'DEPLOYED',
                    deployed_by = VALUES(deployed_by), deploy_time = NOW()
                """, chainId, draftVersionNo, compiledHash, packageHash, nextRevision, actor);
        jdbc.update("INSERT INTO yc_flow_deployment_history(chain_id, environment_code, version_no, compiled_hash, package_hash, previous_version_no, deployed_by, deploy_time) VALUES (?, 'development', ?, ?, ?, ?, ?, NOW())",
                chainId, draftVersionNo, compiledHash, packageHash, previousVersion, actor);
    }

    private static void assertDraftState(YcChain chain, Integer draftVersionNo, String compiledHash) {
        if (!draftVersionNo.equals(chain.getDraftVersionNo())
                || !compiledHash.equals(chain.getCompiledHash())) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "链草稿版本或 compiledHash 已过期");
        }
        if (draftVersionNo.equals(chain.getPublishedVersionNo())) {
            throw new EnginePlatformException(EngineErrorCode.CONCURRENT_MODIFICATION,
                    "该版本已经发布");
        }
    }

    private boolean isSuccessfulReport(String report, int versionNo, String compiledHash) {
        if (StringUtils.isBlank(report)) {
            return false;
        }
        try {
            var node = objectMapper.readTree(report);
            return node.path("passed").asBoolean(false)
                    && versionNo == node.path("draftVersionNo").asInt(-1)
                    && compiledHash.equals(node.path("compiledHash").asText());
        } catch (Exception ignored) {
            return false;
        }
    }

    private void observePublication(String operation, Runnable action) {
        long startedNanos = System.nanoTime();
        try {
            action.run();
            if (operationalMetrics != null) {
                operationalMetrics.recordPublication(
                        operation, "success", System.nanoTime() - startedNanos);
            }
        } catch (RuntimeException | Error failure) {
            if (operationalMetrics != null) {
                operationalMetrics.recordPublication(
                        operation, "failed", System.nanoTime() - startedNanos);
            }
            throw failure;
        }
    }
}
