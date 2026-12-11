/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yicore.common.job.JobSyncResult;
import com.yicore.common.job.JobTriggerSpec;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class XxlJobSchedulerTest {

    private MockWebServer server;
    private XxlJobScheduler scheduler;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        XxlJobAdminProperties props = new XxlJobAdminProperties();
        props.setAdminAddresses(server.url("/xxl-job-admin").toString().replaceAll("/$", ""));
        props.setJobGroup(1);
        props.setExecutorHandler("yicoreChainHandler");
        XxlJobAdminClient client = new XxlJobAdminClient(props);
        scheduler = new XxlJobScheduler(client, props);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void schedule_addThenStart_synced() {
        enqueueLogin();
        server.enqueue(pageList());
        // add
        server.enqueue(json(200, "55"));
        // start
        server.enqueue(json(200, null));

        JobTriggerSpec spec = spec("jk1", "0 0/1 * * * ?", false);
        JobSyncResult result = scheduler.schedule(spec);

        assertTrue(result.isSuccess());
        assertEquals(JobSyncResult.STATUS_SYNCED, result.getStatus());
        assertEquals(55L, result.getXxlJobId());
        assertEquals(55L, spec.getXxlJobId());
        assertEquals(55L, scheduler.getMappedXxlJobId("jk1"));
    }

    @Test
    void schedule_paused_callsStop() {
        enqueueLogin();
        server.enqueue(pageList());
        server.enqueue(json(200, "3")); // add
        server.enqueue(json(200, null)); // stop

        JobTriggerSpec spec = spec("p1", "0 0 * * * ?", true);
        JobSyncResult result = scheduler.schedule(spec);
        assertTrue(result.isSuccess());
        assertEquals(3L, result.getXxlJobId());
    }

    @Test
    void schedule_adminDown_returnsFailed() {
        // no responses → connection error
        server.enqueue(new MockResponse().setResponseCode(500).setBody("down"));
        // actually login may fail parse
        JobTriggerSpec spec = spec("f1", "0 * * * * ?", false);
        JobSyncResult result = scheduler.schedule(spec);
        assertFalse(result.isSuccess());
        assertEquals(JobSyncResult.STATUS_FAILED, result.getStatus());
        assertNotNull(result.getMessage());
    }

    @Test
    void update_existingId_callsUpdate() {
        scheduler.putMapping("u1", 99L);
        JobTriggerSpec spec = spec("u1", "0 0 2 * * ?", false);
        spec.setXxlJobId(99L);
        enqueueLogin();
        ObjectNode remote = remoteJob(spec, 99L, 1);
        remote.put("scheduleConf", "0 0 1 * * ?");
        enqueueRemote(remote);
        server.enqueue(json(200, null)); // update
        server.enqueue(json(200, null)); // start

        JobSyncResult result = scheduler.update(spec);
        assertTrue(result.isSuccess());
        assertEquals(99L, result.getXxlJobId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updateMatchingRemoteStateDoesNotWriteOrResetNextTrigger(boolean paused) throws Exception {
        JobTriggerSpec desired = spec("unchanged", "0 0 * * * ?", paused);
        desired.setXxlJobId(42L);
        enqueueLogin();
        ObjectNode remote = remoteJob(desired, 42L, paused ? 0 : 1);
        remote.put("triggerNextTime", 123456789L);
        enqueueRemote(remote);

        JobSyncResult result = scheduler.update(desired);

        assertTrue(result.isSuccess(), result.getMessage());
        assertEquals(42L, result.getXxlJobId());
        assertEquals(42L, scheduler.getMappedXxlJobId("unchanged"));
        assertReadOnlyRequests();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jobGroup", "jobDesc", "author", "scheduleType", "scheduleConf",
            "executorHandler", "executorParam", "executorRouteStrategy", "executorBlockStrategy",
            "misfireStrategy", "executorTimeout", "executorFailRetryCount"})
    void updateRepairsEveryUpdatableManagedFieldWithoutRestartingRunningJob(String field) throws Exception {
        JobTriggerSpec desired = spec("drift", "0 0 * * * ?", false);
        desired.setXxlJobId(42L);
        enqueueLogin();
        ObjectNode remote = remoteJob(desired, 42L, 1);
        if (remote.get(field).isIntegralNumber()) remote.put(field, 9);
        else remote.put(field, "stale-value");
        enqueueRemote(remote);
        server.enqueue(json(200, null));

        JobSyncResult result = scheduler.update(desired);

        assertTrue(result.isSuccess(), result.getMessage());
        server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith("/pageList"));
        var update = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(update.getPath().endsWith("/update"));
        assertTrue(update.getBody().readUtf8().contains("id=42"));
        assertEquals(3, server.getRequestCount(), "configuration repair must not reset an already running job");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updateIgnoresCreationOnlyGlueRemarkThatAdminUpdateDoesNotPersist(boolean absent) throws Exception {
        JobTriggerSpec desired = spec("creation-remark", "0 0 * * * ?", false);
        desired.setXxlJobId(42L);
        enqueueLogin();
        ObjectNode remote = remoteJob(desired, 42L, 1);
        if (absent) remote.remove("glueRemark");
        else remote.put("glueRemark", "creation metadata changed by Admin");
        enqueueRemote(remote);
        server.enqueue(json(200, null)); // an unsupported write would still report HTTP success

        JobSyncResult result = scheduler.update(desired);

        assertTrue(result.isSuccess(), result.getMessage());
        assertReadOnlyRequests();
    }

    @Test
    void updateRejectsGlueTypeDriftBecauseAdminUpdateCannotRestoreExecutionMode() throws Exception {
        JobTriggerSpec desired = spec("unsupported-glue", "0 0 * * * ?", false);
        desired.setXxlJobId(42L);
        enqueueLogin();
        ObjectNode remote = remoteJob(desired, 42L, 1);
        remote.put("glueType", "GLUE_GROOVY");
        enqueueRemote(remote);
        server.enqueue(json(200, null)); // Admin accepts update without persisting glueType

        JobSyncResult result = scheduler.update(desired);

        assertFalse(result.isSuccess());
        assertEquals(42L, result.getXxlJobId());
        assertTrue(result.getMessage().contains("glueType"));
        assertTrue(result.getMessage().contains("BEAN"));
        assertReadOnlyRequests();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updateRepairsPausedDriftWithoutRewritingConfiguration(boolean paused) throws Exception {
        JobTriggerSpec desired = spec("paused-drift", "0 0 * * * ?", paused);
        desired.setXxlJobId(42L);
        enqueueLogin();
        enqueueRemote(remoteJob(desired, 42L, paused ? 1 : 0));
        server.enqueue(json(200, null));

        JobSyncResult result = scheduler.update(desired);

        assertTrue(result.isSuccess(), result.getMessage());
        server.takeRequest(1, TimeUnit.SECONDS);
        server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith(paused ? "/stop" : "/start"));
        assertEquals(3, server.getRequestCount());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updateRecreatesMissingIdAndRestoresDesiredPause(boolean paused) throws Exception {
        JobTriggerSpec desired = spec("missing", "0 0 * * * ?", paused);
        desired.setXxlJobId(42L);
        enqueueLogin();
        server.enqueue(pageList()); // exact ID is absent
        server.enqueue(pageList()); // no recoverable stable-key match
        server.enqueue(json(200, "55"));
        server.enqueue(json(200, null));

        JobSyncResult result = scheduler.update(desired);

        assertTrue(result.isSuccess(), result.getMessage());
        assertEquals(55L, result.getXxlJobId());
        assertEquals(55L, scheduler.getMappedXxlJobId("missing"));
        server.takeRequest(1, TimeUnit.SECONDS);
        server.takeRequest(1, TimeUnit.SECONDS);
        server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith("/add"));
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith(paused ? "/stop" : "/start"));
        assertEquals(5, server.getRequestCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"code\":500,\"msg\":\"read failed\"}", "{\"recordsTotal\":0}",
            "{\"data\":[{\"id\":42,\"jobGroup\":1,\"triggerStatus\":9}]}", "invalid-json"})
    void updateReadFailureDoesNotMutateRemoteOrInventMissingJob(String response) throws Exception {
        JobTriggerSpec desired = spec("read-failure", "0 0 * * * ?", false);
        desired.setXxlJobId(42L);
        enqueueLogin();
        server.enqueue(new MockResponse().setBody(response));

        JobSyncResult result = scheduler.update(desired);

        assertFalse(result.isSuccess());
        assertEquals(42L, result.getXxlJobId());
        assertReadOnlyRequests();
    }

    private void assertReadOnlyRequests() throws Exception {
        assertEquals(2, server.getRequestCount());
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith("/login"));
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getPath().endsWith("/pageList"));
    }

    private ObjectNode remoteJob(JobTriggerSpec desired, long id, int triggerStatus) {
        var form = XxlJobAdminClient.JobInfoForm.builder().id(id).jobGroup(1)
                .jobDesc("yicore-trigger:" + desired.getTriggerId()).author("yicore")
                .scheduleType("CRON").scheduleConf(desired.getCron()).glueType("BEAN")
                .executorHandler("yicoreChainHandler").executorParam(scheduler.buildExecutorParam(desired))
                .executorRouteStrategy("FIRST").executorBlockStrategy("SERIAL_EXECUTION")
                .misfireStrategy("DO_NOTHING").glueRemark("yicore reverse-sync").build();
        ObjectNode row = new ObjectMapper().valueToTree(form);
        row.put("triggerStatus", triggerStatus);
        return row;
    }

    private void enqueueRemote(ObjectNode row) {
        server.enqueue(new MockResponse().setBody("{\"data\":[" + row + "]}"));
    }

    @Test
    void removeFailureKeepsMappingForRetry() {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        XxlJobAdminProperties props = new XxlJobAdminProperties();
        XxlJobScheduler retryableScheduler = new XxlJobScheduler(client, props);
        retryableScheduler.putMapping("delete-me", 42L);
        var trigger = spec("delete-me", "0 0 * * * ?", false);
        trigger.setXxlJobId(42L);
        doThrow(new IllegalStateException("admin down"))
                .doNothing()
                .when(client).removeJob(42L);

        assertThrows(IllegalStateException.class,
                () -> retryableScheduler.remove(trigger));
        assertEquals(42L, retryableScheduler.getMappedXxlJobId("delete-me"));

        retryableScheduler.remove(trigger);

        assertNull(retryableScheduler.getMappedXxlJobId("delete-me"));
        verify(client, times(2)).removeJob(42L);
    }

    @Test
    void scheduleReusesUniqueStableKeyMatchAfterCrashWindow() {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        XxlJobAdminProperties props = new XxlJobAdminProperties();
        props.setJobGroup(1);
        when(client.findJobIds(1, "yicore-trigger:1")).thenReturn(List.of(42L));
        XxlJobScheduler recoverableScheduler = new XxlJobScheduler(client, props);

        JobSyncResult result = recoverableScheduler.schedule(
                spec("orders", "0 0 * * * ?", false));

        assertTrue(result.isSuccess());
        assertEquals(42L, result.getXxlJobId());
        verify(client).updateJob(argThat(form -> Long.valueOf(42L).equals(form.id())));
        verify(client, never()).addJob(any());
        verify(client).startJob(42L);
    }

    @Test
    void scheduleRejectsMultipleExactStableKeyMatches() {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        XxlJobAdminProperties props = new XxlJobAdminProperties();
        props.setJobGroup(1);
        when(client.findJobIds(1, "yicore-trigger:1"))
                .thenReturn(List.of(42L, 43L));
        XxlJobScheduler recoverableScheduler = new XxlJobScheduler(client, props);

        JobSyncResult result = recoverableScheduler.schedule(
                spec("duplicate", "0 0 * * * ?", false));

        assertFalse(result.isSuccess());
        assertTrue(result.getMessage().contains("multiple XXL jobs match identity=yicore-trigger:1"));
        verify(client, never()).addJob(any());
        verify(client, never()).updateJob(any());
    }

    @Test
    void removeRecoversStableKeyWhenProcessMappingIsEmpty() {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        XxlJobAdminProperties props = new XxlJobAdminProperties();
        props.setJobGroup(1);
        when(client.findJobIds(1, "yicore-trigger:1"))
                .thenReturn(List.of(77L));
        XxlJobScheduler recoverableScheduler = new XxlJobScheduler(client, props);

        recoverableScheduler.remove(spec("delete-after-restart", "0 0 * * * ?", false));

        verify(client).removeJob(77L);
        assertNull(recoverableScheduler.getMappedXxlJobId("delete-after-restart"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void renamedTriggerAndReusedNameKeepIndependentRemoteIdentities(boolean restart) {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        XxlJobAdminProperties props = new XxlJobAdminProperties(); props.setJobGroup(1);
        var remote = new java.util.HashMap<Long, XxlJobAdminClient.JobInfoForm>();
        var nextId = new java.util.concurrent.atomic.AtomicLong(40);
        when(client.findJobIds(eq(1), anyString())).thenAnswer(call -> remote.entrySet().stream()
                .filter(entry -> entry.getValue().jobDesc().equals(call.getArgument(1)))
                .map(java.util.Map.Entry::getKey).toList());
        when(client.findJob(anyLong())).thenAnswer(call -> {
            var form = remote.get(call.<Long>getArgument(0));
            return form == null ? null : new XxlJobAdminClient.JobInfoState(form, 1);
        });
        when(client.addJob(any())).thenAnswer(call -> {
            long id = nextId.incrementAndGet(); remote.put(id, call.getArgument(0)); return id;
        });
        doAnswer(call -> { var form = call.<XxlJobAdminClient.JobInfoForm>getArgument(0); remote.put(form.id(), form); return null; })
                .when(client).updateJob(any());
        doAnswer(call -> { remote.remove(call.<Long>getArgument(0)); return null; }).when(client).removeJob(anyLong());
        var active = new XxlJobScheduler(client, props);
        var original = spec("A", "0 0 * * * ?", false); original.setTriggerId(101L);
        assertTrue(active.update(original).isSuccess());
        Long originalExternalId = original.getXxlJobId();
        original.setJobKey("B"); // DB renamed it; the remote still has its old executor envelope.
        if (restart) active = new XxlJobScheduler(client, props);
        var replacement = spec("A", "0 1 * * * ?", false); replacement.setTriggerId(102L);
        assertTrue(active.update(replacement).isSuccess());
        assertNotEquals(originalExternalId, replacement.getXxlJobId());
        assertTrue(active.update(original).isSuccess());
        assertEquals(originalExternalId, original.getXxlJobId());
        assertEquals(2, remote.size());
        assertEquals("yicore-trigger:101", remote.get(originalExternalId).jobDesc());
        assertEquals("yicore-trigger:102", remote.get(replacement.getXxlJobId()).jobDesc());
        // The same stable identity also recovers an add-success / DB-writeback crash.
        replacement.setXxlJobId(null);
        active = new XxlJobScheduler(client, props);
        active.remove(replacement);
        assertEquals(java.util.Set.of(originalExternalId), remote.keySet());
    }

    @Test
    void buildExecutorParam_includesChain() {
        JobTriggerSpec spec = spec("k", "0 * * * * ?", false);
        spec.setChainCode("demo");
        spec.setChainId(8L);
        spec.setParamsJson("{\"foo\":1}");
        String json = scheduler.buildExecutorParam(spec);
        assertTrue(json.contains("\"jobKey\":\"k\""));
        assertTrue(json.contains("\"chainCode\":\"demo\""));
        assertTrue(json.contains("\"chainId\":8"));
        assertTrue(json.contains("foo"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"jobKey", "chainCode", "chainId", "zoneId"})
    void executorContractPreservesBusinessReservedKeysWithoutChangingTrigger(String key) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JobTriggerSpec original = spec("real-job", "0 * * * * ?", false);
        original.setChainCode("real-chain");
        original.setChainId(8L);
        original.setZoneId("UTC");
        var business = mapper.createObjectNode();
        if (key.equals("chainId")) {
            business.put(key, 999L);
        } else {
            business.put(key, "business-" + key);
        }
        original.setParamsJson(mapper.writeValueAsString(business));
        YicoreXxlJobHandler handler = new YicoreXxlJobHandler(mapper, null);

        JobTriggerSpec decoded = handler.parseSpec(scheduler.buildExecutorParam(original));

        assertEquals(original.getJobKey(), decoded.getJobKey());
        assertEquals(original.getChainCode(), decoded.getChainCode());
        assertEquals(original.getChainId(), decoded.getChainId());
        assertEquals(original.getZoneId(), decoded.getZoneId());
        assertEquals(original.getParamsJson(), decoded.getParamsJson());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "{}", "{ \"foo\" : 1, \"paramsJson\":\"user-data\", \"trigger\":{} }",
            "[1,2]", "null", "17", "\"text\"", "not-json"})
    void executorContractPreservesExactParamsJson(String paramsJson) throws Exception {
        JobTriggerSpec original = spec("real-job", "0 * * * * ?", false);
        original.setParamsJson(paramsJson);
        YicoreXxlJobHandler handler = new YicoreXxlJobHandler(new ObjectMapper(), null);

        JobTriggerSpec decoded = handler.parseSpec(scheduler.buildExecutorParam(original));

        assertEquals(paramsJson, decoded.getParamsJson());
        assertEquals(original.getJobKey(), decoded.getJobKey());
        assertEquals(original.getChainCode(), decoded.getChainCode());
        assertEquals(original.getZoneId(), decoded.getZoneId());
    }

    @Test
    void executorSerializationFailureFailsSynchronizationBeforeAdminWrites() {
        XxlJobAdminClient client = mock(XxlJobAdminClient.class);
        ObjectMapper brokenMapper = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) throws com.fasterxml.jackson.core.JsonProcessingException {
                throw new com.fasterxml.jackson.core.JsonProcessingException("serialization unavailable") {};
            }
        };
        XxlJobScheduler failingScheduler = new XxlJobScheduler(client, new XxlJobAdminProperties(), brokenMapper);
        JobTriggerSpec trigger = spec("real-job", "0 * * * * ?", false);
        trigger.setXxlJobId(42L);

        JobSyncResult result = failingScheduler.schedule(trigger);

        assertFalse(result.isSuccess());
        verify(client, never()).updateJob(any());
        verify(client, never()).addJob(any());
    }

    private void enqueueLogin() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":200,\"msg\":null,\"content\":null}")
                .addHeader("Set-Cookie", "XXL_JOB_LOGIN_IDENTITY=t; Path=/"));
    }

    private static MockResponse json(int code, String content) {
        String c = content == null ? "null" : "\"" + content + "\"";
        return new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":" + code + ",\"msg\":null,\"content\":" + c + "}");
    }

    private static MockResponse pageList() {
        return new MockResponse()
                .setResponseCode(200)
                .setBody("{\"recordsTotal\":0,\"recordsFiltered\":0,\"data\":[]}");
    }

    private static JobTriggerSpec spec(String key, String cron, boolean paused) {
        JobTriggerSpec s = new JobTriggerSpec();
        s.setTriggerId(1L);
        s.setJobKey(key);
        s.setCron(cron);
        s.setChainCode("c");
        s.setZoneId("Asia/Shanghai");
        s.setPaused(paused);
        return s;
    }
}
