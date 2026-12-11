/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.retention;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataRetentionPropertiesValidationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void defaultsMatchApprovedRetentionPolicy() {
        contextRunner.run(context -> {
            DataRetentionProperties value = context.getBean(DataRetentionProperties.class);

            assertTrue(value.isEnabled());
            assertEquals("0 */10 * * * *", value.getCron());
            assertEquals("Asia/Shanghai", value.getZone());
            assertEquals("0 0 3 2 * *", value.getPartitionCron());
            assertEquals(500, value.getBatchSize());
            assertEquals(20, value.getMaxBatchesPerDataset());
            assertEquals(14, value.getTroubleshootingHotDays());
            assertEquals(30, value.getBusinessHotDays());
            assertEquals(90, value.getAuditHotDays());
        });
    }

    @ParameterizedTest(name = "{0}=0 fails @Positive validation")
    @CsvSource({
            "batch-size",
            "max-batches-per-dataset",
            "troubleshooting-hot-days",
            "business-hot-days"
    })
    void zeroForPositiveRetentionPropertyFailsConfigurationBinding(String propertyName) {
        assertConfigurationBindingFailure(
                "yicore.data-retention." + propertyName + "=0",
                "yicore.data-retention." + propertyName,
                "Positive");
    }

    @ParameterizedTest
    @CsvSource({"0", "30"})
    void auditRetentionShorterThanMetricsWindowFailsConfigurationBinding(int days) {
        assertConfigurationBindingFailure(
                "yicore.data-retention.audit-hot-days=" + days,
                "auditHotDays",
                "Min");
    }

    @Test
    void auditRetentionEqualToMetricsWindowIsAccepted() {
        contextRunner.withPropertyValues("yicore.data-retention.audit-hot-days=31")
                .run(context -> {
                    assertTrue(context.getStartupFailure() == null);
                    assertEquals(31, context.getBean(DataRetentionProperties.class).getAuditHotDays());
                });
    }

    @Test
    void invalidCronFailsConfigurationBinding() {
        assertConfigurationBindingFailure(
                "yicore.data-retention.cron=not-a-cron",
                "cronValid",
                "cron must be a valid Spring cron expression");
    }

    @Test
    void invalidPartitionCronFailsConfigurationBinding() {
        assertConfigurationBindingFailure(
                "yicore.data-retention.partition-cron=not-a-cron",
                "partitionCronValid",
                "partitionCron must be a valid Spring cron expression");
    }

    @Test
    void partitionCronAcceptsMonthlyMaintenanceSchedule() {
        contextRunner.withPropertyValues("yicore.data-retention.partition-cron=0 30 4 3 * *")
                .run(context -> {
                    assertTrue(context.getStartupFailure() == null);
                    assertEquals("0 30 4 3 * *",
                            context.getBean(DataRetentionProperties.class).getPartitionCron());
                });
    }

    @Test
    void invalidZoneFailsConfigurationBinding() {
        assertConfigurationBindingFailure(
                "yicore.data-retention.zone=Mars/Base",
                "zoneValid",
                "zone must be a valid time zone");
    }

    @Test
    void datasetsKeepApprovedOrderMetricTagsAndRetentionMappings() {
        DataRetentionProperties properties = new DataRetentionProperties();
        properties.setTroubleshootingHotDays(11);
        properties.setBusinessHotDays(22);
        properties.setAuditHotDays(33);

        assertArrayEquals(new DataRetentionDataset[]{
                DataRetentionDataset.EXEC_STEP,
                DataRetentionDataset.CALLBACK_DELIVERY,
                DataRetentionDataset.EXECUTION_JOB,
                DataRetentionDataset.EXEC_LOG,
                DataRetentionDataset.AUDIT_LOG
        }, DataRetentionDataset.values());
        assertEquals("exec_step", DataRetentionDataset.EXEC_STEP.metricTag());
        assertEquals(11, properties.hotDays(DataRetentionDataset.EXEC_STEP));
        assertEquals("callback_delivery", DataRetentionDataset.CALLBACK_DELIVERY.metricTag());
        assertEquals(33, properties.hotDays(DataRetentionDataset.CALLBACK_DELIVERY));
        assertEquals("execution_job", DataRetentionDataset.EXECUTION_JOB.metricTag());
        assertEquals(22, properties.hotDays(DataRetentionDataset.EXECUTION_JOB));
        assertEquals("exec_log", DataRetentionDataset.EXEC_LOG.metricTag());
        assertEquals(33, properties.hotDays(DataRetentionDataset.EXEC_LOG));
        assertEquals("audit_log", DataRetentionDataset.AUDIT_LOG.metricTag());
        assertEquals(33, properties.hotDays(DataRetentionDataset.AUDIT_LOG));
    }

    private void assertConfigurationBindingFailure(
            String property,
            String expectedValidationTarget,
            String expectedConstraint) {
        contextRunner.withPropertyValues(property).run(context -> {
            Throwable startupFailure = context.getStartupFailure();
            ConfigurationPropertiesBindException bindingFailure = assertInstanceOf(
                    ConfigurationPropertiesBindException.class,
                    startupFailure,
                    () -> "expected ConfigurationPropertiesBindException for " + property
                            + " but was " + describeFailure(startupFailure));
            BindValidationException validationFailure = findCause(bindingFailure, BindValidationException.class);

            assertTrue(validationFailure != null,
                    () -> "expected BindValidationException for " + property
                            + " but was " + describeFailure(bindingFailure));
            String validationMessage = validationFailure.getMessage();
            assertTrue(validationMessage.contains(expectedValidationTarget),
                    () -> "expected validation message for " + property + " to mention "
                            + expectedValidationTarget + " but was " + validationMessage);
            assertTrue(validationMessage.contains(expectedConstraint),
                    () -> "expected validation message for " + property + " to mention "
                            + expectedConstraint + " but was " + validationMessage);
        });
    }

    private String describeFailure(Throwable failure) {
        if (failure == null) {
            return "no startup failure";
        }
        StringBuilder description = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            description.append(cause.getClass().getName())
                    .append(": ")
                    .append(cause.getMessage())
                    .append(System.lineSeparator());
        }
        return description.toString();
    }

    private <T extends Throwable> T findCause(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DataRetentionProperties.class)
    static class PropertiesConfiguration {
    }
}
