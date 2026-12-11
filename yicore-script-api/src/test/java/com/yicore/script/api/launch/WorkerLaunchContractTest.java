/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.launch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerLaunchContractTest {
    @Test
    void launchSpecIsAStableValueRecord() {
        WorkerLaunchSpec spec = new WorkerLaunchSpec("worker-1", "groovy");

        assertEquals("worker-1", spec.workerId());
        assertEquals("groovy", spec.language());
        assertEquals(new WorkerLaunchSpec("worker-1", "groovy"), spec);
    }

    @Test
    void launcherExposesTheStableCheckedContract() throws Exception {
        Method launch = WorkerLauncher.class.getMethod("launch", WorkerLaunchSpec.class);

        assertEquals(WorkerProcess.class, launch.getReturnType());
        assertEquals(1, launch.getExceptionTypes().length);
        assertEquals(IOException.class, launch.getExceptionTypes()[0]);
    }

    @Test
    void workerProcessExposesOnlyTheStableProcessBoundary() throws Exception {
        assertTrue(AutoCloseable.class.isAssignableFrom(WorkerProcess.class));
        assertMethod("stdout", InputStream.class);
        assertMethod("stdin", OutputStream.class);
        assertMethod("stderr", InputStream.class);
        assertMethod("pid", long.class);
        assertMethod("isAlive", boolean.class);
        Method waitFor = WorkerProcess.class.getMethod("waitFor", Duration.class);
        assertEquals(boolean.class, waitFor.getReturnType());
        assertEquals(1, waitFor.getExceptionTypes().length);
        assertEquals(InterruptedException.class, waitFor.getExceptionTypes()[0]);
        assertMethod("destroy", void.class);
        assertMethod("destroyForcibly", void.class);
    }

    private static void assertMethod(String name, Class<?> returnType) throws Exception {
        assertEquals(returnType, WorkerProcess.class.getMethod(name).getReturnType());
    }
}
