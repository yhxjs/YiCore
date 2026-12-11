/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.reset;

import com.yicore.common.exception.BizException;
import com.yicore.server.auth.LoginProtectionUnlockService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class LoginProtectionUnlockRunnerTest {

    private static final String USERNAME = "admin";
    private static final String REASON = "INC-17";

    @Test
    void springContextCreatesRunnerWithProductionConstructor() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);

        new ApplicationContextRunner()
                .withBean(LoginProtectionUnlockService.class, () -> service)
                .withUserConfiguration(LoginProtectionUnlockRunner.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertNotNull(context.getBean(LoginProtectionUnlockRunner.class));
                });
    }

    @Test
    void noUnlockFlagDoesNotCallServiceOrExit() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        List<Integer> exits = new ArrayList<>();
        LoginProtectionUnlockRunner runner =
                new LoginProtectionUnlockRunner(service, true, exits::add);

        runner.run(new DefaultApplicationArguments("--server.port=0"));

        verifyNoInteractions(service);
        assertEquals(List.of(), exits);
    }

    @Test
    void disabledUnlockCallsAuditedServiceAndExitsOne() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        doThrow(new BizException(403, "disabled"))
                .when(service).unlockStartup(USERNAME, REASON, false);
        List<Integer> exits = new ArrayList<>();
        LoginProtectionUnlockRunner runner =
                new LoginProtectionUnlockRunner(service, false, exits::add);

        runner.run(arguments(
                "--yicore-unlock-login=" + USERNAME,
                "--yicore-unlock-login-reason=" + REASON));

        verify(service).unlockStartup(USERNAME, REASON, false);
        assertEquals(List.of(1), exits);
    }

    @Test
    void missingTargetCallsAuditedServiceAndExitsOne() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        doThrow(new BizException(404, "missing target"))
                .when(service).unlockStartup(null, REASON, true);
        List<Integer> exits = new ArrayList<>();
        LoginProtectionUnlockRunner runner =
                new LoginProtectionUnlockRunner(service, true, exits::add);

        runner.run(arguments(
                "--yicore-unlock-login",
                "--yicore-unlock-login-reason=" + REASON));

        verify(service).unlockStartup(null, REASON, true);
        assertEquals(List.of(1), exits);
    }

    @Test
    void missingReasonCallsAuditedServiceAndExitsOne() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        doThrow(new BizException(400, "missing reason"))
                .when(service).unlockStartup(USERNAME, null, true);
        List<Integer> exits = new ArrayList<>();
        LoginProtectionUnlockRunner runner =
                new LoginProtectionUnlockRunner(service, true, exits::add);

        runner.run(arguments("--yicore-unlock-login=" + USERNAME));

        verify(service).unlockStartup(USERNAME, null, true);
        assertEquals(List.of(1), exits);
    }

    @Test
    void validUnlockCallsServiceOnceAndExitsZero() {
        LoginProtectionUnlockService service = mock(LoginProtectionUnlockService.class);
        List<Integer> exits = new ArrayList<>();
        LoginProtectionUnlockRunner runner =
                new LoginProtectionUnlockRunner(service, true, exits::add);

        runner.run(arguments(
                "--yicore-unlock-login=" + USERNAME,
                "--yicore-unlock-login-reason=" + REASON));

        verify(service).unlockStartup(USERNAME, REASON, true);
        assertEquals(List.of(0), exits);
    }

    private static DefaultApplicationArguments arguments(String... values) {
        return new DefaultApplicationArguments(values);
    }
}
