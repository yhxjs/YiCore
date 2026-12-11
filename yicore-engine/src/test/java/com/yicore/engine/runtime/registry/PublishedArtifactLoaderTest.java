/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.registry;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.yicore.engine.domain.po.YcChain;
import com.yicore.engine.domain.po.YcChainVersion;
import com.yicore.engine.domain.po.YcScript;
import com.yicore.engine.domain.po.YcScriptVersion;
import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.mapper.YcChainMapper;
import com.yicore.engine.mapper.YcChainVersionMapper;
import com.yicore.engine.mapper.YcScriptMapper;
import com.yicore.engine.mapper.YcScriptVersionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublishedArtifactLoaderTest {
    private YcChainMapper chainMapper;
    private YcChainVersionMapper chainVersionMapper;
    private YcScriptMapper scriptMapper;
    private YcScriptVersionMapper scriptVersionMapper;
    private PublishedArtifactLoader loader;

    @BeforeEach
    void setUp() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "artifact-loader-test");
        for (Class<?> type : java.util.List.of(YcChain.class, YcChainVersion.class, YcScript.class, YcScriptVersion.class)) {
            TableInfoHelper.initTableInfo(assistant, type);
        }
        chainMapper = mock(YcChainMapper.class);
        chainVersionMapper = mock(YcChainVersionMapper.class);
        scriptMapper = mock(YcScriptMapper.class);
        scriptVersionMapper = mock(YcScriptVersionMapper.class);
        loader = new PublishedArtifactLoader(
                chainMapper, chainVersionMapper, scriptMapper, scriptVersionMapper);
    }

    @Test
    void loadsTheImmutableChainRowAndChecksExpectedHash() {
        when(chainMapper.selectRuntimeIdentity("orders")).thenReturn(chain(10L, "orders"));
        when(chainVersionMapper.selectRuntimeArtifact(10L, 5)).thenReturn(chainVersion(
                10L, 5, StrictIrFixtures.ir("orders", "5"), "hash-5"));

        PublishedChainArtifact artifact = loader.loadChain("orders", 5, "hash-5");

        assertEquals(new ChainArtifactKey("orders", "5"), artifact.key());
        assertEquals("orders", artifact.document().chain().code());
        assertEquals("hash-5", artifact.compiledHash());
        assertThrows(EnginePlatformException.class,
                () -> loader.loadChain("orders", 5, "wrong-hash"));
    }

    @Test
    void rejectsChainRowsWhoseBodyIdentityDoesNotMatchTheDatabaseKey() {
        when(chainMapper.selectRuntimeIdentity("orders")).thenReturn(chain(10L, "orders"));
        when(chainVersionMapper.selectRuntimeArtifact(10L, 5)).thenReturn(chainVersion(
                10L, 5, StrictIrFixtures.ir("other", "5"), "hash-5"));

        assertThrows(EnginePlatformException.class,
                () -> loader.loadChain("orders", 5, "hash-5"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void rejectsChainRowsWithMissingIrSchemaVersion(String schemaVersion) {
        when(chainMapper.selectRuntimeIdentity("orders")).thenReturn(chain(10L, "orders"));
        YcChainVersion row = chainVersion(10L, 5, StrictIrFixtures.ir("orders", "5"), "hash-5");
        row.setIrSchemaVersion(schemaVersion);
        when(chainVersionMapper.selectRuntimeArtifact(10L, 5)).thenReturn(row);

        assertThrows(EnginePlatformException.class, () -> loader.loadChain("orders", 5, "hash-5"));
    }

    @Test
    void loadsAnExactDisabledHistoricalScriptAndVerifiesItsSourceHash() throws Exception {
        String source = "return input.amount * 2";
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8)));
        YcScript script = script(20L, "calc");
        script.setEnable(0);
        script.setPublishedVersionNo(9);
        when(scriptMapper.selectRuntimeIdentity("calc")).thenReturn(script);
        when(scriptVersionMapper.selectRuntimeArtifact(20L, 3)).thenReturn(
                scriptVersion(20L, 3, "groovy", source, hash));

        PublishedScriptArtifact artifact = loader.loadScript("calc", 3, hash);

        assertEquals(new ScriptArtifactKey("calc", "3"), artifact.key());
        assertEquals("groovy", artifact.language());
        assertEquals(source, artifact.source());
        assertEquals(hash, artifact.sourceHash());
        assertEquals(source, artifact.toResolvedScript().script());
    }

    @Test
    void rejectsAStoredScriptHashThatDoesNotMatchTheImmutableSource() {
        when(scriptMapper.selectRuntimeIdentity("calc")).thenReturn(script(20L, "calc"));
        when(scriptVersionMapper.selectRuntimeArtifact(20L, 3)).thenReturn(
                scriptVersion(20L, 3, "groovy", "return 3", "wrong"));

        assertThrows(EnginePlatformException.class,
                () -> loader.loadScript("calc", 3, "wrong"));
    }

    private static YcChain chain(long id, String code) {
        YcChain chain = new YcChain();
        chain.setId(id);
        chain.setChainName(code);
        chain.setDelFlag("0");
        return chain;
    }

    private static YcChainVersion chainVersion(long chainId, int versionNo, String ir, String hash) {
        YcChainVersion row = new YcChainVersion();
        row.setChainId(chainId);
        row.setVersionNo(versionNo);
        row.setIrJson(ir);
        row.setIrSchemaVersion("1.1");
        row.setCompiledHash(hash);
        return row;
    }

    @Test
    void loadsChainsBatchInSingleQuery() {
        when(chainMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(
                chain(10L, "orders"), chain(20L, "payments")));
        when(chainVersionMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(
                chainVersion(10L, 1, StrictIrFixtures.ir("orders", "1"), "hash-o1"),
                chainVersion(20L, 2, StrictIrFixtures.ir("payments", "2"), "hash-p2")));

        var result = loader.loadChains(java.util.List.of(
                new ChainArtifactKey("orders", "1"),
                new ChainArtifactKey("payments", "2")));

        assertEquals(2, result.size());
        assertEquals("hash-o1", result.get(new ChainArtifactKey("orders", "1")).compiledHash());
        assertEquals("hash-p2", result.get(new ChainArtifactKey("payments", "2")).compiledHash());
    }

    @Test
    void loadsScriptsBatchInSingleQuery() {
        String source1 = "return 1";
        String hash1 = sha256(source1);
        String source2 = "return 2";
        String hash2 = sha256(source2);
        when(scriptMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(
                script(100L, "calc"), script(200L, "rule")));
        when(scriptVersionMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(
                scriptVersion(100L, 1, "groovy", source1, hash1),
                scriptVersion(200L, 3, "groovy", source2, hash2)));

        var result = loader.loadScripts(java.util.List.of(
                new ScriptArtifactKey("calc", "1"),
                new ScriptArtifactKey("rule", "3")));

        assertEquals(2, result.size());
        assertEquals(hash1, result.get(new ScriptArtifactKey("calc", "1")).sourceHash());
        assertEquals(hash2, result.get(new ScriptArtifactKey("rule", "3")).sourceHash());
    }

    @Test
    void batchLoadersHandleEmptyAndNullGracefully() {
        assertTrue(loader.loadChains(null).isEmpty());
        assertTrue(loader.loadChains(java.util.List.of()).isEmpty());
        assertTrue(loader.loadScripts(null).isEmpty());
        assertTrue(loader.loadScripts(java.util.List.of()).isEmpty());
    }

    private static String sha256(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static YcScript script(long id, String code) {
        YcScript script = new YcScript();
        script.setId(id);
        script.setScriptCode(code);
        script.setDelFlag("0");
        return script;
    }

    private static YcScriptVersion scriptVersion(
            long scriptId, int versionNo, String language, String source, String hash
    ) {
        YcScriptVersion row = new YcScriptVersion();
        row.setScriptId(scriptId);
        row.setVersionNo(versionNo);
        row.setLanguage(language);
        row.setSource(source);
        row.setSourceHash(hash);
        return row;
    }
    @Test
    void chainQueryBindsOnlyRequestedResourceVersionPairs() {
        when(chainMapper.selectList(any())).thenReturn(List.of(chain(10, "orders"), chain(20, "payments")));
        when(chainVersionMapper.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> query = invocation.getArgument(0);
            assertExactPairs(query, "chain_id", Set.of("10@1", "20@2"));
            return List.of();
        });

        assertTrue(loader.loadChains(List.of(new ChainArtifactKey("orders", "1"),
                new ChainArtifactKey("payments", "2"), new ChainArtifactKey("orders", "1"),
                new ChainArtifactKey("missing", "9"))).isEmpty());
    }

    @Test
    void scriptQueryBindsOnlyRequestedResourceVersionPairs() {
        when(scriptMapper.selectList(any())).thenReturn(List.of(script(10, "calc"), script(20, "rule")));
        when(scriptVersionMapper.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> query = invocation.getArgument(0);
            assertExactPairs(query, "script_id", Set.of("10@1", "20@2"));
            return List.of();
        });

        assertTrue(loader.loadScripts(List.of(new ScriptArtifactKey("calc", "1"),
                new ScriptArtifactKey("rule", "2"), new ScriptArtifactKey("calc", "1"),
                new ScriptArtifactKey("missing", "9"))).isEmpty());
    }

    @Test
    void chainVersionQueriesStayBoundedWithoutOneQueryPerVersion() {
        when(chainMapper.selectList(any())).thenReturn(List.of(chain(10, "orders")));
        List<Integer> batchSizes = new ArrayList<>();
        when(chainVersionMapper.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> query = invocation.getArgument(0);
            query.getSqlSegment();
            batchSizes.add(query.getParamNameValuePairs().size() / 2);
            return List.of();
        });

        loader.loadChains(IntStream.rangeClosed(1, 401)
                .mapToObj(version -> new ChainArtifactKey("orders", Integer.toString(version))).toList());

        assertEquals(401, batchSizes.stream().mapToInt(Integer::intValue).sum());
        assertTrue(batchSizes.size() > 1 && batchSizes.size() < 10, "queries should use bounded batches");
        assertTrue(batchSizes.stream().allMatch(size -> size > 0 && size <= 200));
    }

    @Test
    void scriptVersionQueriesStayBoundedWithoutOneQueryPerVersion() {
        when(scriptMapper.selectList(any())).thenReturn(List.of(script(10, "calc")));
        List<Integer> batchSizes = new ArrayList<>();
        when(scriptVersionMapper.selectList(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> query = invocation.getArgument(0);
            query.getSqlSegment();
            batchSizes.add(query.getParamNameValuePairs().size() / 2);
            return List.of();
        });

        loader.loadScripts(IntStream.rangeClosed(1, 401)
                .mapToObj(version -> new ScriptArtifactKey("calc", Integer.toString(version))).toList());

        assertEquals(401, batchSizes.stream().mapToInt(Integer::intValue).sum());
        assertTrue(batchSizes.size() > 1 && batchSizes.size() < 10, "queries should use bounded batches");
        assertTrue(batchSizes.stream().allMatch(size -> size > 0 && size <= 200));
    }

    private static void assertExactPairs(LambdaQueryWrapper<?> query, String idColumn, Set<String> expected) {
        String sql = query.getSqlSegment();
        assertTrue(sql.contains("version_no"), "version payload query must constrain version_no");
        assertFalse(sql.contains(" IN "), "separate IN predicates can select unrequested cross-product pairs");
        var matcher = java.util.regex.Pattern.compile(idColumn
                + " = #\\{ew.paramNameValuePairs.(MPGENVAL\\d+)} AND version_no = #\\{ew.paramNameValuePairs.(MPGENVAL\\d+)}")
                .matcher(sql);
        Set<String> actual = matcher.results().map(match -> query.getParamNameValuePairs().get(match.group(1))
                + "@" + query.getParamNameValuePairs().get(match.group(2))).collect(Collectors.toSet());
        assertEquals(expected, actual);
        assertEquals(expected.size() * 2, query.getParamNameValuePairs().size());
    }

}
