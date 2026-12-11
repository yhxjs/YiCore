/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.common.job;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NoOpJobSchedulerTest {

    @Test
    void allMethods_areNoOp() {
        JobScheduler scheduler = new NoOpJobScheduler();
        JobTriggerSpec spec = new JobTriggerSpec();
        spec.setJobKey("job-1");
        spec.setChainCode("chain-a");
        spec.setChainId(10L);
        spec.setCron("0 * * * * ?");
        spec.setZoneId("Asia/Shanghai");
        spec.setParamsJson("{}");
        spec.setPaused(false);

        assertDoesNotThrow(() -> {
            assertEquals(JobSyncResult.STATUS_NONE, scheduler.schedule(spec).getStatus());
            assertEquals(JobSyncResult.STATUS_NONE, scheduler.update(spec).getStatus());
            scheduler.pause("job-1");
            scheduler.resume("job-1");
            scheduler.remove(spec);
        });
    }

    @Test
    void jobTriggerSpec_fieldsRoundTrip() {
        JobTriggerSpec spec = new JobTriggerSpec();
        spec.setJobKey("k");
        spec.setChainCode("c");
        spec.setChainId(7L);
        spec.setCron("0 0 1 * * ?");
        spec.setZoneId("UTC");
        spec.setParamsJson("{\"a\":1}");
        spec.setPaused(true);

        assertEquals("k", spec.getJobKey());
        assertEquals("c", spec.getChainCode());
        assertEquals(7L, spec.getChainId());
        assertEquals("0 0 1 * * ?", spec.getCron());
        assertEquals("UTC", spec.getZoneId());
        assertEquals("{\"a\":1}", spec.getParamsJson());
        assertTrue(spec.isPaused());
    }
}
