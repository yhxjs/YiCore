/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Periodically re-runs the same authoritative rebuild used during startup.
 * 已发布版本不可变，闭包只可能随"合格根链集合"变化；先用轻量指纹检测变更，
 * 无变化时跳过全量 IR 反序列化与重编译。
 */
public final class RuntimeRegistryReconciler {
    private static final Logger log = LoggerFactory.getLogger(RuntimeRegistryReconciler.class);
    private static final Comparator<RootFingerprint> ROOT_ORDER = Comparator
            .comparing(RootFingerprint::resourceCode)
            .thenComparing(RootFingerprint::version)
            .thenComparingLong(RootFingerprint::governanceRevision);

    private final RuntimeRegistryStartupLoader loader;
    private final PublishedRootEligibility rootEligibility;

    public RuntimeRegistryReconciler(RuntimeRegistryStartupLoader loader,
                                     PublishedRootEligibility rootEligibility) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.rootEligibility = Objects.requireNonNull(rootEligibility, "rootEligibility");
    }

    public void reconcileAuthoritativeState() {
        loader.loadAuthoritativeState();
    }

    RuntimeRegistrySnapshot reconcileScheduledWithGuard() {
        RuntimeRegistrySnapshot installed = loader.snapshot();
        if (installed.generation() > 0
                && currentFingerprint().equals(installedFingerprint(installed))) {
            return installed;
        }
        return loader.loadAuthoritativeState();
    }

    /**
     * 只比较根链行与实际安装快照的 (名称, 发布版本, registryRevision)。
     * 已发布版本及其 hash 不可变；无需读取可能已经指向新版本的事后指纹。
     */
    private List<RootFingerprint> currentFingerprint() {
        return rootEligibility.findEligibleRootFingerprints().stream()
                .map(root -> new RootFingerprint(root.getChainName(),
                        root.getPublishedVersionNo().toString(),
                        root.getRegistryRevision()))
                .sorted(ROOT_ORDER)
                .toList();
    }

    private static List<RootFingerprint> installedFingerprint(RuntimeRegistrySnapshot snapshot) {
        return snapshot.identities().values().stream()
                .map(identity -> new RootFingerprint(identity.resourceCode(),
                        identity.version(), identity.governanceRevision()))
                .sorted(ROOT_ORDER)
                .toList();
    }

    private record RootFingerprint(String resourceCode, String version, long governanceRevision) {}

    @Scheduled(fixedDelayString = "${yicore.runtime.registry-reconcile-delay-ms:30000}")
    public void reconcileScheduled() {
        try {
            reconcileScheduledWithGuard();
        } catch (RuntimeException failure) {
            log.error("Runtime registry authoritative reconcile failed; old snapshot remains isolated: {}",
                    failure.getMessage(), failure);
        }
    }

    public void reconcile() {
        reconcileAuthoritativeState();
    }
}
