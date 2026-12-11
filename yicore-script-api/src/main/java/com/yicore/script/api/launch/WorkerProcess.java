/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.launch;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;

/**
 * Provider-neutral ownership and lifecycle handle for one script worker.
 *
 * <p>The caller owns the handle and must invoke {@link #close()}. Stream accessors return stable
 * handles owned by this process; callers may read stdout/stderr and write stdin, but must treat all
 * three streams as unusable after close. Each stream is single-consumer: concurrent reads from the
 * same input stream or concurrent writes to stdin are not supported unless a provider documents a
 * stronger guarantee.</p>
 *
 * <p>Status and lifecycle methods are thread-safe. Calls to {@link #destroy()},
 * {@link #destroyForcibly()}, and {@link #close()} are idempotent and may race with
 * {@link #isAlive()} or {@link #waitFor(Duration)}. Destroy methods initiate termination and do not
 * imply that the worker is already dead; use {@code waitFor} to observe the terminal state.</p>
 */
public interface WorkerProcess extends AutoCloseable {

    /**
     * Returns the stable byte stream carrying worker protocol output.
     *
     * @return the same non-null stream for the lifetime of this handle
     */
    InputStream stdout();

    /**
     * Returns the stable byte stream accepting worker protocol input.
     *
     * @return the same non-null stream for the lifetime of this handle
     */
    OutputStream stdin();

    /**
     * Returns the stable byte stream carrying diagnostic output.
     *
     * @return the same non-null stream for the lifetime of this handle
     */
    InputStream stderr();

    /**
     * Returns a provider-stable process identifier for diagnostics and correlation.
     *
     * <p>The identifier need not belong to the host operating system, but it must remain unchanged
     * for this handle and must not be used as an authorization decision.</p>
     *
     * @return the provider process identifier
     */
    long pid();

    /**
     * Observes whether the worker has not yet reached a terminal state without blocking.
     *
     * @return {@code true} while the worker is alive; otherwise {@code false}
     */
    boolean isAlive();

    /**
     * Waits up to {@code timeout} for the worker to reach a terminal state.
     *
     * <p>A zero duration performs a non-blocking poll. Implementations may exceed a positive timeout
     * by normal scheduler granularity, but must not deliberately wait without a bound. This method
     * is repeatable and returns {@code true} immediately after a terminal state has been observed.</p>
     *
     * @param timeout non-null, non-negative maximum wait duration
     * @return {@code true} if the worker is terminal, or {@code false} if the timeout elapsed first
     * @throws NullPointerException if {@code timeout} is {@code null}
     * @throws IllegalArgumentException if {@code timeout} is negative
     * @throws InterruptedException if the waiting thread is interrupted
     */
    boolean waitFor(Duration timeout) throws InterruptedException;

    /**
     * Requests graceful termination and returns without waiting for the terminal state.
     * Repeated calls, including calls after process exit, have no additional lifecycle effect.
     */
    void destroy();

    /**
     * Requests immediate provider-enforced termination and returns without waiting for the terminal
     * state. Repeated calls, including calls after process exit, have no additional lifecycle effect.
     */
    void destroyForcibly();

    /**
     * Releases this handle and always initiates worker termination if it is still alive.
     *
     * <p>The call is idempotent and may block for a bounded provider-defined shutdown period. A
     * provider should attempt graceful termination first and then force termination before returning.
     * Implementations may close the three process streams; callers must not use them afterwards.</p>
     */
    @Override
    void close();
}
