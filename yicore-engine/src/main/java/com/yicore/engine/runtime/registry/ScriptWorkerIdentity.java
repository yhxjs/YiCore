/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.yicore.common.exception.BizException;
import com.yicore.engine.runtime.config.RuntimePlatformProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

/** The packaged worker contains its interpreters; mutable worker binaries require a process restart. */
@Component
public final class ScriptWorkerIdentity {
    private final RuntimePlatformProperties properties;
    private Path path;
    private long size;
    private FileTime modified;
    private String hash;

    public ScriptWorkerIdentity(RuntimePlatformProperties properties) { this.properties = properties; }

    public synchronized String fingerprint() {
        if ("CONTAINER".equals(properties.getWorkerMode())) {
            String image = properties.getContainerImage();
            if (image == null || !image.matches(".+@sha256:[0-9a-f]{64}"))
                throw new BizException(409, "发布脚本需要固定摘要的 Worker 镜像");
            return image.substring(image.lastIndexOf(':') + 1);
        }
        try {
            Path current = properties.getWorkerJar().toRealPath();
            BasicFileAttributes attributes = Files.readAttributes(current, BasicFileAttributes.class);
            if (hash == null) {
                path = current; size = attributes.size(); modified = attributes.lastModifiedTime();
                hash = ArtifactFingerprint.file(current);
                attributes = Files.readAttributes(current, BasicFileAttributes.class);
            }
            if (!path.equals(current) || size != attributes.size() || !modified.equals(attributes.lastModifiedTime()))
                throw new BizException(409, "Worker 制品已变化，请重启服务并重新校验发布");
            return hash;
        } catch (IOException failure) { throw new BizException(409, "无法校验 Worker 制品，请检查运行配置"); }
    }
}
