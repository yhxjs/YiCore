/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.exception.EngineErrorCode;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import com.yicore.runtime.ir.IrCodec;
import com.yicore.runtime.ir.IrDocument;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reads immutable chain/script versions and verifies their stored identities. */
public final class PublishedArtifactLoader {
    private static final String DEL_NORMAL = "0";
    private static final String SCHEMA_VERSION = "1.1";
    private static final int VERSION_BATCH_SIZE = 200;

    private final YcChainMapper chainMapper;
    private final YcChainVersionMapper chainVersionMapper;
    private final YcScriptMapper scriptMapper;
    private final YcScriptVersionMapper scriptVersionMapper;
    private final IrCodec irCodec;

    public PublishedArtifactLoader(YcChainMapper chainMapper,
                                   YcChainVersionMapper chainVersionMapper,
                                   YcScriptMapper scriptMapper,
                                   YcScriptVersionMapper scriptVersionMapper) {
        this(chainMapper, chainVersionMapper, scriptMapper, scriptVersionMapper, IrCodec.shared());
    }

    public PublishedArtifactLoader(YcChainMapper chainMapper,
                                   YcChainVersionMapper chainVersionMapper,
                                   YcScriptMapper scriptMapper,
                                   YcScriptVersionMapper scriptVersionMapper,
                                   IrCodec irCodec) {
        this.chainMapper = Objects.requireNonNull(chainMapper, "chainMapper");
        this.chainVersionMapper = Objects.requireNonNull(chainVersionMapper, "chainVersionMapper");
        this.scriptMapper = Objects.requireNonNull(scriptMapper, "scriptMapper");
        this.scriptVersionMapper = Objects.requireNonNull(scriptVersionMapper, "scriptVersionMapper");
        this.irCodec = Objects.requireNonNull(irCodec, "irCodec");
    }

    public PublishedChainArtifact loadChain(String chainCode, int version, String expectedHash) {
        return loadChain(chainCode, Integer.toString(version), expectedHash);
    }

    public PublishedChainArtifact loadChain(String chainCode, String version, String expectedHash) {
        if (isBlank(expectedHash)) {
            throw registryFailure("expected chain hash is required");
        }
        return loadChainInternal(chainCode, version, expectedHash);
    }

    public PublishedChainArtifact loadChain(String chainCode, int version) {
        return loadChainInternal(chainCode, Integer.toString(version), null);
    }

    public PublishedChainArtifact loadChain(String chainCode, String version) {
        return loadChainInternal(chainCode, version, null);
    }

    public PublishedChainArtifact loadChain(ChainArtifactKey key) {
        Objects.requireNonNull(key, "key");
        return loadChain(key.chainCode(), key.version());
    }

    public PublishedChainArtifact loadChain(ChainArtifactKey key, String expectedHash) {
        Objects.requireNonNull(key, "key");
        return loadChain(key.chainCode(), key.version(), expectedHash);
    }

    public IrDocument loadExactDocument(String chainCode, String version) {
        PublishedChainArtifact artifact = loadChain(chainCode, version);
        return artifact == null ? null : artifact.document();
    }

    public Map<ChainArtifactKey, PublishedChainArtifact> loadChains(Collection<ChainArtifactKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<ChainArtifactKey, PublishedChainArtifact> result = new LinkedHashMap<>();
        Set<String> chainCodes = new HashSet<>();
        for (ChainArtifactKey key : keys) {
            if (key != null && !isBlank(key.chainCode()) && exactVersion(key.version()) != null) {
                chainCodes.add(key.chainCode());
            }
        }
        if (chainCodes.isEmpty()) {
            return Collections.emptyMap();
        }

        List<YcChain> chainList = chainMapper.selectList(new LambdaQueryWrapper<YcChain>()
                .in(YcChain::getChainName, chainCodes)
                .eq(YcChain::getDelFlag, DEL_NORMAL));
        if (chainList == null || chainList.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, YcChain> chainMap = new HashMap<>();
        for (YcChain c : chainList) {
            if (c != null && c.getChainName() != null && c.getId() != null) {
                chainMap.put(c.getChainName(), c);
            }
        }
        if (chainMap.isEmpty()) {
            return Collections.emptyMap();
        }

        Set<Map.Entry<Long, Integer>> requestedVersions = new LinkedHashSet<>();
        for (ChainArtifactKey key : keys) {
            if (key == null || exactVersion(key.version()) == null) {
                continue;
            }
            YcChain chain = chainMap.get(key.chainCode());
            if (chain != null) {
                requestedVersions.add(Map.entry(chain.getId(), Integer.parseInt(key.version())));
            }
        }
        List<Map.Entry<Long, Integer>> versionKeys = new ArrayList<>(requestedVersions);

        Map<String, YcChainVersion> versionMap = new HashMap<>();
        for (int offset = 0; offset < versionKeys.size(); offset += VERSION_BATCH_SIZE) {
            LambdaQueryWrapper<YcChainVersion> query = new LambdaQueryWrapper<>();
            for (Map.Entry<Long, Integer> versionKey : versionKeys.subList(
                    offset, Math.min(offset + VERSION_BATCH_SIZE, versionKeys.size()))) {
                query.or(pair -> pair.eq(YcChainVersion::getChainId, versionKey.getKey())
                        .eq(YcChainVersion::getVersionNo, versionKey.getValue()));
            }
            List<YcChainVersion> versionList = chainVersionMapper.selectList(query);
            if (versionList != null) {
                for (YcChainVersion v : versionList) {
                    if (v != null && v.getChainId() != null && v.getVersionNo() != null) {
                        versionMap.put(v.getChainId() + "@" + v.getVersionNo(), v);
                    }
                }
            }
        }

        for (ChainArtifactKey key : keys) {
            if (key == null) {
                continue;
            }
            String canonicalVersion = exactVersion(key.version());
            if (canonicalVersion == null || isBlank(key.chainCode())) {
                continue;
            }
            YcChain chain = chainMap.get(key.chainCode());
            if (chain == null || chain.getId() == null) {
                continue;
            }
            int versionNo = Integer.parseInt(canonicalVersion);
            YcChainVersion row = versionMap.get(chain.getId() + "@" + versionNo);
            if (row == null) {
                continue;
            }
            if (!chain.getId().equals(row.getChainId()) || !Integer.valueOf(versionNo).equals(row.getVersionNo())
                    || isBlank(row.getIrJson()) || isBlank(row.getCompiledHash())
                    || !IrCodec.supportedSchema(row.getIrSchemaVersion())) {
                throw registryFailure("chain artifact identity/hash mismatch: " + key.chainCode() + "@" + canonicalVersion);
            }
            IrDocument document;
            try {
                document = irCodec.decode(row.getIrJson());
            } catch (RuntimeException ex) {
                throw registryFailure("chain artifact IR is invalid: " + key.chainCode() + "@" + canonicalVersion, ex);
            }
            if (!key.chainCode().equals(document.chain().code())
                    || !canonicalVersion.equals(document.chain().version()) || !row.getIrSchemaVersion().equals(document.schemaVersion())) {
                throw registryFailure("chain artifact body identity mismatch: " + key.chainCode() + "@" + canonicalVersion);
            }
            result.put(new ChainArtifactKey(key.chainCode(), canonicalVersion),
                    new PublishedChainArtifact(
                            new ChainArtifactKey(key.chainCode(), canonicalVersion),
                            row.getIrJson(), row.getCompiledHash(), document));
        }
        return result;
    }

    private PublishedChainArtifact loadChainInternal(
            String chainCode, String version, String expectedHash) {
        String canonicalVersion = exactVersion(version);
        if (canonicalVersion == null || isBlank(chainCode)) {
            return null;
        }
        YcChain chain = chainMapper.selectRuntimeIdentity(chainCode);
        if (chain == null || chain.getId() == null) {
            return null;
        }
        if (!chainCode.equals(chain.getChainName())) {
            throw registryFailure("chain master identity mismatch: " + chainCode);
        }
        int versionNo = Integer.parseInt(canonicalVersion);
        YcChainVersion row = chainVersionMapper.selectRuntimeArtifact(chain.getId(), versionNo);
        if (row == null) {
            return null;
        }
        if (!chain.getId().equals(row.getChainId()) || !Integer.valueOf(versionNo).equals(row.getVersionNo())
                || isBlank(row.getIrJson()) || isBlank(row.getCompiledHash())
                || !IrCodec.supportedSchema(row.getIrSchemaVersion())
                || expectedHash != null && !expectedHash.equals(row.getCompiledHash())) {
            throw registryFailure("chain artifact identity/hash mismatch: " + chainCode + "@" + canonicalVersion);
        }
        IrDocument document;
        try {
            document = irCodec.decode(row.getIrJson());
        } catch (RuntimeException ex) {
            throw registryFailure("chain artifact IR is invalid: " + chainCode + "@" + canonicalVersion, ex);
        }
        if (!chainCode.equals(document.chain().code())
                || !canonicalVersion.equals(document.chain().version()) || !row.getIrSchemaVersion().equals(document.schemaVersion())) {
            throw registryFailure("chain artifact body identity mismatch: " + chainCode + "@" + canonicalVersion);
        }
        return new PublishedChainArtifact(
                new ChainArtifactKey(chainCode, canonicalVersion),
                row.getIrJson(), row.getCompiledHash(), document);
    }

    public PublishedScriptArtifact loadScript(String scriptCode, int version, String expectedHash) {
        return loadScript(scriptCode, Integer.toString(version), expectedHash);
    }

    public PublishedScriptArtifact loadScript(String scriptCode, String version, String expectedHash) {
        if (isBlank(expectedHash)) {
            throw registryFailure("expected script hash is required");
        }
        return loadScriptInternal(scriptCode, version, expectedHash);
    }

    public PublishedScriptArtifact loadScript(String scriptCode, int version) {
        return loadScriptInternal(scriptCode, Integer.toString(version), null);
    }

    public PublishedScriptArtifact loadScript(String scriptCode, String version) {
        return loadScriptInternal(scriptCode, version, null);
    }

    public PublishedScriptArtifact loadScript(ScriptArtifactKey key) {
        Objects.requireNonNull(key, "key");
        return loadScript(key.scriptCode(), key.version());
    }

    public PublishedScriptArtifact loadScript(ScriptArtifactKey key, String expectedHash) {
        Objects.requireNonNull(key, "key");
        return loadScript(key.scriptCode(), key.version(), expectedHash);
    }

    public com.yicore.script.host.source.ResolvedScript loadExactScript(
            String scriptCode, String version) {
        PublishedScriptArtifact artifact = loadScript(scriptCode, version);
        return artifact == null ? null : artifact.toResolvedScript();
    }

    public Map<ScriptArtifactKey, PublishedScriptArtifact> loadScripts(Collection<ScriptArtifactKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<ScriptArtifactKey, PublishedScriptArtifact> result = new LinkedHashMap<>();
        Set<String> scriptCodes = new HashSet<>();
        for (ScriptArtifactKey key : keys) {
            if (key != null && !isBlank(key.scriptCode()) && exactVersion(key.version()) != null) {
                scriptCodes.add(key.scriptCode());
            }
        }
        if (scriptCodes.isEmpty()) {
            return Collections.emptyMap();
        }

        List<YcScript> scriptList = scriptMapper.selectList(new LambdaQueryWrapper<YcScript>()
                .in(YcScript::getScriptCode, scriptCodes)
                .eq(YcScript::getDelFlag, DEL_NORMAL));
        if (scriptList == null || scriptList.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, YcScript> scriptMap = new HashMap<>();
        for (YcScript s : scriptList) {
            if (s != null && s.getScriptCode() != null && s.getId() != null) {
                scriptMap.put(s.getScriptCode(), s);
            }
        }
        if (scriptMap.isEmpty()) {
            return Collections.emptyMap();
        }

        Set<Map.Entry<Long, Integer>> requestedVersions = new LinkedHashSet<>();
        for (ScriptArtifactKey key : keys) {
            if (key == null || exactVersion(key.version()) == null) {
                continue;
            }
            YcScript script = scriptMap.get(key.scriptCode());
            if (script != null) {
                requestedVersions.add(Map.entry(script.getId(), Integer.parseInt(key.version())));
            }
        }
        List<Map.Entry<Long, Integer>> versionKeys = new ArrayList<>(requestedVersions);

        Map<String, YcScriptVersion> versionMap = new HashMap<>();
        for (int offset = 0; offset < versionKeys.size(); offset += VERSION_BATCH_SIZE) {
            LambdaQueryWrapper<YcScriptVersion> query = new LambdaQueryWrapper<>();
            for (Map.Entry<Long, Integer> versionKey : versionKeys.subList(
                    offset, Math.min(offset + VERSION_BATCH_SIZE, versionKeys.size()))) {
                query.or(pair -> pair.eq(YcScriptVersion::getScriptId, versionKey.getKey())
                        .eq(YcScriptVersion::getVersionNo, versionKey.getValue()));
            }
            List<YcScriptVersion> versionList = scriptVersionMapper.selectList(query);
            if (versionList != null) {
                for (YcScriptVersion v : versionList) {
                    if (v != null && v.getScriptId() != null && v.getVersionNo() != null) {
                        versionMap.put(v.getScriptId() + "@" + v.getVersionNo(), v);
                    }
                }
            }
        }

        for (ScriptArtifactKey key : keys) {
            if (key == null) {
                continue;
            }
            String canonicalVersion = exactVersion(key.version());
            if (canonicalVersion == null || isBlank(key.scriptCode())) {
                continue;
            }
            YcScript script = scriptMap.get(key.scriptCode());
            if (script == null || script.getId() == null) {
                continue;
            }
            int versionNo = Integer.parseInt(canonicalVersion);
            YcScriptVersion row = versionMap.get(script.getId() + "@" + versionNo);
            if (row == null) {
                continue;
            }
            if (!script.getId().equals(row.getScriptId()) || !Integer.valueOf(versionNo).equals(row.getVersionNo())
                    || isBlank(row.getLanguage()) || isBlank(row.getSource()) || isBlank(row.getSourceHash())
                    || !row.getSourceHash().equals(sha256(row.getSource()))
                    || !isBlank(script.getLanguage()) && !script.getLanguage().equals(row.getLanguage())) {
                throw registryFailure("script artifact identity/hash mismatch: " + key.scriptCode() + "@" + canonicalVersion);
            }
            result.put(new ScriptArtifactKey(key.scriptCode(), canonicalVersion),
                    new PublishedScriptArtifact(
                            new ScriptArtifactKey(key.scriptCode(), canonicalVersion),
                            row.getLanguage(), row.getSource(), row.getSourceHash()));
        }
        return result;
    }

    private PublishedScriptArtifact loadScriptInternal(
            String scriptCode, String version, String expectedHash) {
        String canonicalVersion = exactVersion(version);
        if (canonicalVersion == null || isBlank(scriptCode)) {
            return null;
        }
        YcScript script = scriptMapper.selectRuntimeIdentity(scriptCode);
        if (script == null || script.getId() == null) {
            return null;
        }
        if (!scriptCode.equals(script.getScriptCode())) {
            throw registryFailure("script master identity mismatch: " + scriptCode);
        }
        int versionNo = Integer.parseInt(canonicalVersion);
        YcScriptVersion row = scriptVersionMapper.selectRuntimeArtifact(script.getId(), versionNo);
        if (row == null) {
            return null;
        }
        if (!script.getId().equals(row.getScriptId()) || !Integer.valueOf(versionNo).equals(row.getVersionNo())
                || isBlank(row.getLanguage()) || isBlank(row.getSource()) || isBlank(row.getSourceHash())
                || expectedHash != null && !expectedHash.equals(row.getSourceHash())
                || !row.getSourceHash().equals(sha256(row.getSource()))
                || !isBlank(script.getLanguage()) && !script.getLanguage().equals(row.getLanguage())) {
            throw registryFailure("script artifact identity/hash mismatch: " + scriptCode + "@" + canonicalVersion);
        }
        return new PublishedScriptArtifact(
                new ScriptArtifactKey(scriptCode, canonicalVersion),
                row.getLanguage(), row.getSource(), row.getSourceHash());
    }

    private static String exactVersion(String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            int number = Integer.parseInt(value);
            if (number <= 0 || !Integer.toString(number).equals(value)) {
                return null;
            }
            return Integer.toString(number);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String sha256(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static EnginePlatformException registryFailure(String message) {
        return registryFailure(message, null);
    }

    private static EnginePlatformException registryFailure(String message, Throwable cause) {
        return new EnginePlatformException(EngineErrorCode.REGISTRY_UNAVAILABLE, message, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
