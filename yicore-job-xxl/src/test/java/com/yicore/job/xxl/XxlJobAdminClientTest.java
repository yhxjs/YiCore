/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.job.xxl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class XxlJobAdminClientTest {

    private MockWebServer server;
    private XxlJobAdminProperties props;
    private XxlJobAdminClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        props = new XxlJobAdminProperties();
        props.setAdminAddresses(server.url("/xxl-job-admin").toString().replaceAll("/$", ""));
        props.setAdminUsername("admin");
        props.setAdminPassword("123456");
        props.setAccessToken("tok-1");
        props.setConnectTimeoutMs(2000);
        props.setReadTimeoutMs(2000);
        client = new XxlJobAdminClient(props);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void addJob_logsInAndPostsForm_returnsId() throws Exception {
        // login
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":200,\"msg\":null,\"content\":null}")
                .addHeader("Set-Cookie", "XXL_JOB_LOGIN_IDENTITY=abc123; Path=/; HttpOnly"));
        // add
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":200,\"msg\":null,\"content\":\"42\"}"));

        XxlJobAdminClient.JobInfoForm form = XxlJobAdminClient.JobInfoForm.builder()
                .jobGroup(1)
                .jobDesc("yicore:k1")
                .author("yicore")
                .scheduleType("CRON")
                .scheduleConf("0 0/5 * * * ?")
                .glueType("BEAN")
                .executorHandler("yicoreChainHandler")
                .executorParam("{\"jobKey\":\"k1\"}")
                .build();

        long id = client.addJob(form);
        assertEquals(42L, id);

        RecordedRequest loginReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(loginReq);
        assertTrue(loginReq.getPath().endsWith("/login"));
        assertTrue(loginReq.getBody().readUtf8().contains("userName=admin"));

        RecordedRequest addReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(addReq);
        assertTrue(addReq.getPath().endsWith("/jobinfo/add"));
        assertEquals("tok-1", addReq.getHeader("XXL-JOB-ACCESS-TOKEN"));
        assertTrue(addReq.getHeader("Cookie").contains("XXL_JOB_LOGIN_IDENTITY=abc123"));
        String body = addReq.getBody().readUtf8();
        assertTrue(body.contains("jobDesc=yicore%3Ak1") || body.contains("jobDesc=yicore:k1"));
        assertTrue(body.contains("scheduleConf="));
        assertTrue(body.contains("executorHandler=yicoreChainHandler"));
    }

    @Test
    void update_start_stop_remove_callExpectedPaths() throws Exception {
        // login once
        server.enqueue(loginOk());
        // update / start / stop / remove
        server.enqueue(ok("null"));
        server.enqueue(ok("null"));
        server.enqueue(ok("null"));
        server.enqueue(ok("null"));

        client.updateJob(XxlJobAdminClient.JobInfoForm.builder()
                .id(7L).jobGroup(1).jobDesc("d").author("a")
                .scheduleType("CRON").scheduleConf("0 * * * * ?")
                .glueType("BEAN").executorHandler("yicoreChainHandler")
                .build());
        client.startJob(7L);
        client.stopJob(7L);
        client.removeJob(7L);

        assertEquals("/xxl-job-admin/login", path(server.takeRequest(1, TimeUnit.SECONDS)));
        assertTrue(path(server.takeRequest(1, TimeUnit.SECONDS)).endsWith("/jobinfo/update"));
        assertTrue(path(server.takeRequest(1, TimeUnit.SECONDS)).endsWith("/jobinfo/start"));
        assertTrue(path(server.takeRequest(1, TimeUnit.SECONDS)).endsWith("/jobinfo/stop"));
        RecordedRequest remove = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(path(remove).endsWith("/jobinfo/remove"));
        assertTrue(remove.getBody().readUtf8().contains("id=7"));
    }

    @Test
    void addJob_failCode_throws() throws Exception {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":500,\"msg\":\"cron invalid\",\"content\":null}"));

        XxlJobAdminClient.XxlAdminException ex = assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.addJob(XxlJobAdminClient.JobInfoForm.builder()
                        .jobGroup(1).jobDesc("d").author("a")
                        .scheduleType("CRON").scheduleConf("bad")
                        .glueType("BEAN").executorHandler("h").build()));
        assertTrue(ex.getMessage().contains("cron invalid") || ex.getMessage().contains("add"));
    }

    @Test
    void parseReturnT_readsContent() {
        XxlJobAdminClient.AdminResult r = client.parseReturnT("{\"code\":200,\"msg\":null,\"content\":\"9\"}");
        assertTrue(r.success());
        assertEquals("9", r.content());
    }

    @Test
    void findJobIdsPostsStableKeyAndReturnsOnlyExactMatches() throws Exception {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("""
                        {"recordsTotal":3,"recordsFiltered":3,"data":[
                          {"id":42,"jobGroup":1,"jobDesc":"yicore:orders"},
                          {"id":43,"jobGroup":1,"jobDesc":"yicore:orders-old"},
                          {"id":44,"jobGroup":2,"jobDesc":"yicore:orders"}
                        ]}
                        """));

        List<Long> ids = client.findJobIds(1, "yicore:orders");

        assertEquals(List.of(42L), ids);
        assertTrue(path(server.takeRequest(1, TimeUnit.SECONDS)).endsWith("/login"));
        RecordedRequest pageList = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(path(pageList).endsWith("/jobinfo/pageList"));
        String body = pageList.getBody().readUtf8();
        assertTrue(body.contains("start=0"));
        assertTrue(body.contains("length=100"));
        assertTrue(body.contains("jobGroup=1"));
        assertTrue(body.contains("triggerStatus=-1"));
        assertTrue(body.contains("jobDesc=yicore%3Aorders")
                || body.contains("jobDesc=yicore:orders"));
    }

    @ParameterizedTest
    @MethodSource("authFailures")
    void findJobIdsRefreshesExpiredSessionOnce(MockResponse failure) throws Exception {
        server.enqueue(loginOk());
        client.ensureLogin();
        server.enqueue(failure);
        server.enqueue(loginOk("renewed"));
        server.enqueue(new MockResponse().setBody(
                "{\"recordsTotal\":1,\"recordsFiltered\":1,\"data\":[{\"id\":42,\"jobGroup\":1,\"jobDesc\":\"yicore:orders\"}]}"));

        List<Long> ids = assertDoesNotThrow(() -> client.findJobIds(1, "yicore:orders"));

        assertEquals(List.of(42L), ids);
        assertRefreshRequests("pageList");
    }

    @ParameterizedTest
    @MethodSource("authFailures")
    void addJobRefreshesExpiredSessionOnce(MockResponse failure) throws Exception {
        server.enqueue(loginOk());
        client.ensureLogin();
        server.enqueue(failure);
        server.enqueue(loginOk("renewed"));
        server.enqueue(ok("\"42\""));

        assertEquals(42L, assertDoesNotThrow(() -> client.addJob(
                XxlJobAdminClient.JobInfoForm.builder().jobDesc("orders").build())));
        assertRefreshRequests("add");
    }

    @Test
    void findJobIdsPersistentAuthFailureStopsAfterOneRefresh() throws Exception {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(loginOk("renewed"));
        server.enqueue(new MockResponse().setResponseCode(401));

        assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.findJobIds(1, "yicore:orders"));

        assertRefreshRequests("pageList");
    }

    @Test
    void findJobIdsBusinessFailureDoesNotRefreshOrReturnPartialMatches() {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setBody(
                "{\"code\":500,\"msg\":\"invalid query\",\"data\":[{\"id\":42,\"jobGroup\":1,\"jobDesc\":\"yicore:orders\"}]}"));

        assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.findJobIds(1, "yicore:orders"));
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void addJobBusinessPermissionFailureDoesNotRefresh() {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setBody(
                "{\"code\":500,\"msg\":\"permission denied for job group\",\"content\":null}"));

        assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.addJob(XxlJobAdminClient.JobInfoForm.builder().build()));
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void addJobBusinessFailureMentioningLoginDoesNotRefresh() {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setBody(
                "{\"code\":500,\"msg\":\"login configuration invalid for executor\",\"content\":null}"));

        assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.addJob(XxlJobAdminClient.JobInfoForm.builder().build()));
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void findJobIdsLimitsSessionRefreshAcrossAllPages() {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(loginOk("renewed"));
        String rows = "{\"id\":42,\"jobGroup\":1,\"jobDesc\":\"other\"},".repeat(99)
                + "{\"id\":42,\"jobGroup\":1,\"jobDesc\":\"other\"}";
        server.enqueue(new MockResponse().setBody("{\"data\":[" + rows + "]}"));
        server.enqueue(new MockResponse().setResponseCode(401));

        assertThrows(XxlJobAdminClient.XxlAdminException.class,
                () -> client.findJobIds(1, "yicore:orders"));
        assertEquals(5, server.getRequestCount());
    }

    @Test
    void findJobIdsRefreshesBetweenPagesWithoutLosingMatches() throws Exception {
        server.enqueue(loginOk());
        String rows = "{\"id\":42,\"jobGroup\":1,\"jobDesc\":\"yicore:orders\"},"
                + "{\"id\":99,\"jobGroup\":1,\"jobDesc\":\"other\"},".repeat(98)
                + "{\"id\":99,\"jobGroup\":1,\"jobDesc\":\"other\"}";
        server.enqueue(new MockResponse().setBody("{\"data\":[" + rows + "]}"));
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(loginOk("renewed"));
        server.enqueue(new MockResponse().setBody(
                "{\"data\":[{\"id\":43,\"jobGroup\":1,\"jobDesc\":\"yicore:orders\"}]}"));

        assertEquals(List.of(42L, 43L), assertDoesNotThrow(
                () -> client.findJobIds(1, "yicore:orders")));
        server.takeRequest(1, TimeUnit.SECONDS);
        server.takeRequest(1, TimeUnit.SECONDS);
        RecordedRequest expired = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(expired.getBody().readUtf8().contains("start=100"));
        server.takeRequest(1, TimeUnit.SECONDS);
        RecordedRequest retry = server.takeRequest(1, TimeUnit.SECONDS);
        assertEquals("XXL_JOB_LOGIN_IDENTITY=renewed", retry.getHeader("Cookie"));
        assertTrue(retry.getBody().readUtf8().contains("start=100"));
        assertEquals(5, server.getRequestCount());
    }

    @Test
    void findJobReadsAllGroupsAndUsesExactIdAcrossPages() throws Exception {
        server.enqueue(loginOk());
        ObjectNode other = jobRow(43L);
        server.enqueue(new MockResponse().setBody("{\"data\":[" + (other + ",").repeat(99) + other + "]}"));
        ObjectNode target = jobRow(42L);
        target.put("jobGroup", 9);
        target.put("jobDesc", "manually-renamed");
        server.enqueue(new MockResponse().setBody("{\"data\":[" + target + "]}"));

        XxlJobAdminClient.JobInfoState found = client.findJob(42L);

        assertNotNull(found);
        assertEquals(42L, found.form().id());
        assertEquals(9, found.form().jobGroup());
        assertEquals("manually-renamed", found.form().jobDesc());
        assertEquals(1, found.triggerStatus());
        server.takeRequest(1, TimeUnit.SECONDS);
        String first = server.takeRequest(1, TimeUnit.SECONDS).getBody().readUtf8();
        assertTrue(first.contains("jobGroup=0"));
        assertTrue(first.contains("triggerStatus=-1"));
        assertTrue(first.contains("jobDesc="));
        assertTrue(server.takeRequest(1, TimeUnit.SECONDS).getBody().readUtf8().contains("start=100"));
    }

    @ParameterizedTest
    @MethodSource("authFailures")
    void findJobRefreshesSessionThroughExistingPageListProtocol(MockResponse failure) throws Exception {
        server.enqueue(loginOk());
        client.ensureLogin();
        server.enqueue(failure);
        server.enqueue(loginOk("renewed"));
        server.enqueue(new MockResponse().setBody("{\"data\":[" + jobRow(42L) + "]}"));

        assertEquals(42L, client.findJob(42L).form().id());
        assertRefreshRequests("pageList");
    }

    @Test
    void findJobReturnsMissingOnlyAfterSuccessfulCompleteListing() {
        server.enqueue(loginOk());
        server.enqueue(new MockResponse().setBody("{\"data\":[" + jobRow(43L) + "]}"));
        assertNull(client.findJob(42L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"scheduleConf", "executorParam", "jobDesc"})
    void findJobRejectsMalformedManagedFieldInsteadOfInventingConfiguration(String field) {
        server.enqueue(loginOk());
        ObjectNode malformed = jobRow(42L);
        malformed.putObject(field).put("corrupt", true);
        server.enqueue(new MockResponse().setBody("{\"data\":[" + malformed + "]}"));

        assertThrows(XxlJobAdminClient.XxlAdminException.class, () -> client.findJob(42L));
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void findJobRejectsIncompleteListingAtPaginationLimit() {
        server.enqueue(loginOk());
        ObjectNode other = jobRow(43L);
        String fullPage = "{\"data\":[" + (other + ",").repeat(99) + other + "]}";
        for (int page = 0; page < 100; page++) server.enqueue(new MockResponse().setBody(fullPage));

        assertThrows(XxlJobAdminClient.XxlAdminException.class, () -> client.findJob(42L));
        assertEquals(101, server.getRequestCount());
    }

    private static ObjectNode jobRow(long id) {
        ObjectNode row = new ObjectMapper().valueToTree(XxlJobAdminClient.JobInfoForm.builder()
                .id(id).jobDesc("yicore:orders").scheduleConf("0 0 * * * ?")
                .executorParam("{}").build());
        row.put("triggerStatus", 1);
        return row;
    }

    private void assertRefreshRequests(String operation) throws Exception {
        assertEquals(4, server.getRequestCount());
        assertTrue(path(server.takeRequest(1, TimeUnit.SECONDS)).endsWith("/login"));
        RecordedRequest expired = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(path(expired).endsWith("/jobinfo/" + operation));
        assertEquals("XXL_JOB_LOGIN_IDENTITY=sess", expired.getHeader("Cookie"));
        RecordedRequest refresh = server.takeRequest(1, TimeUnit.SECONDS);
        assertTrue(path(refresh).endsWith("/login"));
        assertNull(refresh.getHeader("Cookie"));
        RecordedRequest retry = server.takeRequest(1, TimeUnit.SECONDS);
        assertEquals(path(expired), path(retry));
        assertEquals("XXL_JOB_LOGIN_IDENTITY=renewed", retry.getHeader("Cookie"));
    }

    private static Stream<MockResponse> authFailures() {
        return Stream.of(
                new MockResponse().setResponseCode(401),
                new MockResponse().setResponseCode(302).addHeader("Location", "/xxl-job-admin/toLogin"),
                new MockResponse().setBody("<html><form action=\"/login\"><input name=\"userName\"><input name=\"password\"></form></html>"),
                new MockResponse().setBody("{\"code\":500,\"msg\":\"please login\",\"content\":null}"));
    }

    private static MockResponse loginOk() {
        return loginOk("sess");
    }

    private static MockResponse loginOk(String cookie) {
        return new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":200,\"msg\":null,\"content\":null}")
                .addHeader("Set-Cookie", "XXL_JOB_LOGIN_IDENTITY=" + cookie + "; Path=/");
    }

    private static MockResponse ok(String content) {
        return new MockResponse()
                .setResponseCode(200)
                .setBody("{\"code\":200,\"msg\":null,\"content\":" + content + "}");
    }

    private static String path(RecordedRequest r) {
        assertNotNull(r);
        return r.getPath();
    }
}
