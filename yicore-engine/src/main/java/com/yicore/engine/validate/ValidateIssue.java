/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.validate;

import lombok.Data;

@Data
public class ValidateIssue {
    private String code;
    private String severity; // ERROR / WARNING
    private String nodeId;
    private String refType;
    private String refKey;
    private String message;

    public static ValidateIssue error(String code, String message) {
        ValidateIssue i = new ValidateIssue();
        i.setCode(code);
        i.setSeverity("ERROR");
        i.setMessage(message);
        return i;
    }

    public static ValidateIssue error(String code, String message,
                                      String nodeId, String refType, String refKey) {
        ValidateIssue i = error(code, message);
        i.setNodeId(nodeId);
        i.setRefType(refType);
        i.setRefKey(refKey);
        return i;
    }

    public static ValidateIssue warn(String code, String message) {
        ValidateIssue i = new ValidateIssue();
        i.setCode(code);
        i.setSeverity("WARNING");
        i.setMessage(message);
        return i;
    }

    public static ValidateIssue warn(String code, String message,
                                     String nodeId, String refType, String refKey) {
        ValidateIssue i = warn(code, message);
        i.setNodeId(nodeId);
        i.setRefType(refType);
        i.setRefKey(refKey);
        return i;
    }
}
