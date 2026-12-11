/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package ${package};

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ${subjectClass}ActionServiceTest {

    @Test
    void ping_returnsSubjectAndMessage() {
        ${subjectClass}ActionService svc = new ${subjectClass}ActionService();
        Map<String, Object> out = svc.ping("hello");
        assertNotNull(out);
        assertEquals("${subjectCode}", out.get("subject"));
        assertEquals("hello", out.get("message"));
    }
}
