/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerLaunchSpec;
import com.yicore.script.api.launch.WorkerLauncher;
import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.api.protocol.BoundedLineReader;
import com.yicore.script.api.protocol.ProtocolCodec;
import com.yicore.script.api.protocol.ProtocolException;
import com.yicore.script.api.protocol.ReadyMessage;
import com.yicore.script.host.config.WorkerPoolConfig;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public final class WorkerClientFactory implements AutoCloseable {
    private final WorkerLauncher launcher;
    private final WorkerPoolConfig config;
    private final ProtocolCodec codec = new ProtocolCodec();
    private final ExecutorService ioExecutor;
    private final ExecutorService terminationExecutor;
    private final ScheduledExecutorService scheduler;
    private final WorkerProcessReaper processReaper;
    private final Object lifecycleMonitor = new Object();
    private boolean closed;

    public WorkerClientFactory(WorkerLauncher launcher, WorkerPoolConfig config) {
        this(launcher, config, defaultManagedCapacity(config));
    }

    WorkerClientFactory(WorkerLauncher launcher, WorkerPoolConfig config, int managedCapacity) {
        this(
                launcher,
                config,
                boundedIoExecutor(managedCapacity),
                Executors.newSingleThreadScheduledExecutor(daemonThreads("script-worker-timeout-")),
                new WorkerProcessReaper(managedCapacity)
        );
    }

    WorkerClientFactory(
            WorkerLauncher launcher,
            WorkerPoolConfig config,
            ExecutorService ioExecutor,
            ScheduledExecutorService scheduler,
            WorkerProcessReaper processReaper
    ) {
        this.launcher = Objects.requireNonNull(launcher, "launcher");
        this.config = Objects.requireNonNull(config, "config");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.processReaper = Objects.requireNonNull(processReaper, "processReaper");
        this.terminationExecutor = boundedTerminationExecutor(processReaper.capacity());
    }

    public WorkerClient start(WorkerLaunchSpec spec) {
        Objects.requireNonNull(spec, "spec");
        synchronized (lifecycleMonitor) {
            if (closed) {
                throw factoryClosedFailure();
            }
        }

        WorkerClient client = startAccepted(spec);
        synchronized (lifecycleMonitor) {
            if (!closed) {
                return client;
            }
        }
        client.close();
        throw factoryClosedFailure();
    }

    private WorkerClient startAccepted(WorkerLaunchSpec spec) {
        WorkerProcess process = null;
        WorkerProcessReaper.ManagedProcess managedProcess = null;
        StderrDrainer stderrDrainer = null;
        Future<String> readyRead = null;
        WorkerProcessReaper.Reservation reservation = processReaper.tryReserve();
        if (reservation == null) {
            throw ScriptHostFailure.workerStart(
                    new RejectedExecutionException("managed worker process capacity exhausted"));
        }
        try (reservation) {
            process = Objects.requireNonNull(launcher.launch(spec), "launcher result");
            managedProcess = reservation.attach(process);
            stderrDrainer = new StderrDrainer(
                    process.stderr(),
                    config.maxStderrBytesPerRequest()
            );
            managedProcess.stderrDrainer(stderrDrainer);
            ioExecutor.submit(stderrDrainer::drain);
            BoundedLineReader protocolReader = new BoundedLineReader(
                    process.stdout(),
                    config.maxProtocolLineBytes()
            );
            readyRead = ioExecutor.submit(protocolReader::readLine);
            String line = readyRead.get(config.workerStartupTimeoutMs(), TimeUnit.MILLISECONDS);
            if (line == null) {
                throw new ProtocolException("Worker exited before READY");
            }
            ReadyMessage ready = codec.readReady(line);
            if (!spec.language().equals(ready.language())) {
                throw new ProtocolException("READY language does not match launch spec");
            }
            if (process.stdout().available() > 0) {
                throw new ProtocolException("Worker emitted more than one READY message");
            }
            if (!process.isAlive()) {
                throw new ProtocolException("Worker exited during READY handshake");
            }
            WorkerClient client = new WorkerClient(
                    managedProcess,
                    spec.language(),
                    codec,
                    protocolReader,
                    stderrDrainer,
                    ioExecutor,
                    terminationExecutor,
                    scheduler,
                    processReaper,
                    config.workerKillWaitMs()
            );
            client.markReady();
            return client;
        } catch (InterruptedException failure) {
            if (readyRead != null) {
                readyRead.cancel(true);
            }
            terminate(managedProcess);
            Thread.currentThread().interrupt();
            throw new CancellationException("Worker startup interrupted");
        } catch (ExecutionException failure) {
            terminate(managedProcess);
            throw ScriptHostFailure.workerStart(failure.getCause());
        } catch (TimeoutException | IOException | RuntimeException failure) {
            if (readyRead != null) {
                readyRead.cancel(true);
            }
            terminate(managedProcess);
            if (failure instanceof ScriptHostFailure scriptHostFailure) {
                throw scriptHostFailure;
            }
            throw ScriptHostFailure.workerStart(failure);
        }
    }

    @Override
    public void close() {
        synchronized (lifecycleMonitor) {
            if (closed) {
                return;
            }
            closed = true;
        }
        processReaper.close();
        scheduler.shutdownNow();
        // Accepted timeout tasks must still complete their request futures during shutdown.
        terminationExecutor.shutdown();
        ioExecutor.shutdownNow();
    }

    int managedProcessCapacity() {
        return processReaper.capacity();
    }

    int managedProcessCount() {
        return processReaper.managedProcessCount();
    }

    static ThreadPoolExecutor boundedIoExecutor(int managedCapacity) {
        if (managedCapacity <= 0) {
            throw new IllegalArgumentException("managedCapacity must be greater than zero");
        }
        int bound = Math.multiplyExact(managedCapacity, 2);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                bound,
                bound,
                60,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(bound),
                daemonThreads("script-worker-io-"),
                new ThreadPoolExecutor.AbortPolicy()
        );
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    static ThreadPoolExecutor boundedTerminationExecutor(int managedCapacity) {
        if (managedCapacity <= 0) {
            throw new IllegalArgumentException("managedCapacity must be greater than zero");
        }
        // One timeout task per managed process can wait independently of all pipe readers.
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                managedCapacity, managedCapacity, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(managedCapacity),
                daemonThreads("script-worker-terminate-"), new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private void terminate(WorkerProcessReaper.ManagedProcess managedProcess) {
        if (managedProcess != null) {
            processReaper.terminate(
                    managedProcess,
                    Duration.ofMillis(config.workerKillWaitMs())
            );
        }
    }

    private static int defaultManagedCapacity(WorkerPoolConfig config) {
        Objects.requireNonNull(config, "config");
        return Math.multiplyExact(config.maxWorkersPerLanguage(), 4);
    }

    private static ScriptHostFailure factoryClosedFailure() {
        return ScriptHostFailure.workerStart(
                new RejectedExecutionException("worker client factory is closed"));
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
