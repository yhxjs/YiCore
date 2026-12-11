/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.api.launch;

import java.io.IOException;

/**
 * Starts isolated script workers for the host runtime.
 *
 * <p>Implementations must be safe for concurrent calls to {@link #launch(WorkerLaunchSpec)}.
 * Each successful call transfers ownership of a distinct, live {@link WorkerProcess} to the
 * caller. The caller is responsible for closing that process. A launcher must not return
 * {@code null}, reuse a process handle, or retain responsibility for the returned handle's
 * lifecycle.</p>
 */
public interface WorkerLauncher {

    /**
     * Creates and starts one worker process for {@code spec}.
     *
     * <p>The call may block while provider resources are allocated and the process is started,
     * but protocol readiness is owned by the host and must not be consumed by the launcher.
     * On failure, the launcher must release resources allocated by this call before returning.
     * The supplied specification is immutable and must not be retained for mutation.</p>
     *
     * @param spec non-null worker identity and language specification
     * @return a non-null, live process whose ownership is transferred to the caller
     * @throws NullPointerException if {@code spec} is {@code null}
     * @throws IOException if the provider cannot allocate or start the worker
     */
    WorkerProcess launch(WorkerLaunchSpec spec) throws IOException;
}
