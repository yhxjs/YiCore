/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.process;

import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.host.contract.WorkerProcessContractTest;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

class LocalWorkerProcessContractTest extends WorkerProcessContractTest {
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @TempDir
    Path tempDirectory;

    @Override
    protected WorkerProcess newRunningProcess() throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows")
                ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        Process process = new ProcessBuilder(
                java.toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Sleeper.class.getName()
        ).start();
        Path workingDirectory = Files.createDirectory(
                tempDirectory.resolve("worker-" + SEQUENCE.incrementAndGet()));
        return new LocalWorkerProcess(process, workingDirectory);
    }

    public static final class Sleeper {
        private Sleeper() {
        }

        public static void main(String[] arguments) throws Exception {
            Thread.sleep(30_000);
        }
    }
}
