/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.ExecuteMessage;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolException;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.api.protocol.ResultMessage;
import com.yicore.script.api.protocol.ScriptProtocol;
import com.yicore.script.api.protocol.ValidateMessage;
import com.yicore.script.api.protocol.ValidationResultMessage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeWorkerProcess implements WorkerProcess {
    private static final AtomicInteger NEXT_PID = new AtomicInteger(10_000);

    private final PipedInputStream hostStdout = new PipedInputStream();
    private final PipedOutputStream workerStdout;
    private final PipedInputStream workerStdin = new PipedInputStream();
    private final PipedOutputStream hostStdin;
    private final PipedInputStream hostStderr = new PipedInputStream();
    private final PipedOutputStream workerStderr;
    private final BufferedReader stdinReader;
    private final CountDownLatch exited = new CountDownLatch(1);
    private final AtomicBoolean alive = new AtomicBoolean(true);
    private final AtomicBoolean ignoreForcedDestroy = new AtomicBoolean();
    private final AtomicInteger aliveCheckCalls = new AtomicInteger();
    private final AtomicInteger aliveCheckFailureCall = new AtomicInteger(-1);
    private final AtomicInteger forcedDestroyCalls = new AtomicInteger();
    private final AtomicInteger closeCalls = new AtomicInteger();
    private final long pid = NEXT_PID.incrementAndGet();
    private final ProtocolCodec codec = new ProtocolCodec();

    FakeWorkerProcess() throws IOException {
        workerStdout = new PipedOutputStream(hostStdout);
        hostStdin = new PipedOutputStream(workerStdin);
        workerStderr = new PipedOutputStream(hostStderr);
        stdinReader = new BufferedReader(new InputStreamReader(workerStdin, StandardCharsets.UTF_8));
    }

    void sendReady(String workerId, String language) throws IOException {
        sendStdout(codec.writeReady(new ReadyMessage(
                ScriptProtocol.READY,
                ScriptProtocol.VERSION,
                language,
                workerId
        )));
    }

    void sendResult(ResultMessage result) throws IOException {
        sendStdout(codec.writeResult(result));
    }

    void sendValidationResult(ValidationResultMessage result) throws IOException {
        sendStdout(codec.writeValidationResult(result));
    }

    void sendStdout(String line) throws IOException {
        sendStdoutLines(line);
    }

    synchronized void sendStdoutLines(String... lines) throws IOException {
        for (String line : lines) {
            workerStdout.write(line.getBytes(StandardCharsets.UTF_8));
            workerStdout.write('\n');
        }
        workerStdout.flush();
    }

    void sendStderr(byte[] bytes) throws IOException {
        workerStderr.write(bytes);
        workerStderr.flush();
    }

    ExecuteMessage readExecute() throws IOException {
        String line = stdinReader.readLine();
        if (line == null) {
            throw new IOException("host stdin closed");
        }
        try {
            return codec.readExecute(line);
        } catch (ProtocolException failure) {
            throw new IOException(failure);
        }
    }

    ValidateMessage readValidate() throws IOException {
        String line = stdinReader.readLine();
        if (line == null) {
            throw new IOException("host stdin closed");
        }
        try {
            return codec.readValidate(line);
        } catch (ProtocolException failure) {
            throw new IOException(failure);
        }
    }

    void refuseForcedDestroy() {
        ignoreForcedDestroy.set(true);
    }

    void allowForcedDestroy() {
        ignoreForcedDestroy.set(false);
        if (forcedDestroyCalls.get() > 0) {
            exit();
        }
    }

    void allowNextForcedDestroy() {
        ignoreForcedDestroy.set(false);
    }

    int forcedDestroyCalls() {
        return forcedDestroyCalls.get();
    }

    int closeCalls() {
        return closeCalls.get();
    }

    void failNextAliveCheck() {
        failAliveCheckAfter(0);
    }

    void failAliveCheckAfter(int successfulChecks) {
        if (successfulChecks < 0) {
            throw new IllegalArgumentException("successfulChecks must not be negative");
        }
        aliveCheckFailureCall.set(aliveCheckCalls.get() + successfulChecks + 1);
    }

    void exit() {
        if (alive.compareAndSet(true, false)) {
            closeQuietly(workerStdout);
            closeQuietly(workerStderr);
            closeQuietly(workerStdin);
            exited.countDown();
        }
    }

    @Override
    public InputStream stdout() {
        return hostStdout;
    }

    @Override
    public OutputStream stdin() {
        return hostStdin;
    }

    @Override
    public InputStream stderr() {
        return hostStderr;
    }

    @Override
    public long pid() {
        return pid;
    }

    @Override
    public boolean isAlive() {
        int call = aliveCheckCalls.incrementAndGet();
        if (aliveCheckFailureCall.compareAndSet(call, -1)) {
            throw new IllegalStateException("transient alive check failure");
        }
        return alive.get();
    }

    @Override
    public boolean waitFor(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        return exited.await(timeout.toNanos(), TimeUnit.NANOSECONDS);
    }

    @Override
    public void destroy() {
        exit();
    }

    @Override
    public void destroyForcibly() {
        forcedDestroyCalls.incrementAndGet();
        if (!ignoreForcedDestroy.get()) {
            exit();
        }
    }

    @Override
    public void close() {
        closeCalls.incrementAndGet();
        exit();
        closeQuietly(hostStdout);
        closeQuietly(hostStdin);
        closeQuietly(hostStderr);
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Test cleanup must preserve the behavior under assertion.
        }
    }
}
