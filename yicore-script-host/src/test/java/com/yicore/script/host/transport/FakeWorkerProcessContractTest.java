/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.host.transport;

import com.yicore.script.api.launch.WorkerProcess;
import com.yicore.script.host.contract.WorkerProcessContractTest;

class FakeWorkerProcessContractTest extends WorkerProcessContractTest {

    @Override
    protected WorkerProcess newRunningProcess() throws Exception {
        return new FakeWorkerProcess();
    }
}
