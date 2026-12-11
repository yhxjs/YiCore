/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.api.gateway;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** Shared wire-contract identity; display text and parameter/enum ordering are not execution semantics. */
public final class GatewayActionContract {
    private GatewayActionContract() { }

    public static String hash(GatewayProtocol.Action action) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            field(digest, "yicore-action-contract/1");
            field(digest, action.code());
            field(digest, Boolean.toString(action.voidReturn()));
            var params = action.params().stream().sorted(Comparator.comparing(GatewayProtocol.Param::name)).toList();
            field(digest, Integer.toString(params.size()));
            for (var param : params) {
                field(digest, param.name());
                field(digest, param.type());
                field(digest, Boolean.toString(param.required()));
                field(digest, param.defaultValue() == null || param.defaultValue().isBlank() ? "" : param.defaultValue());
                List<String> options = param.enumOptions() == null ? List.of() : param.enumOptions().stream().distinct().sorted().toList();
                field(digest, Integer.toString(options.size()));
                for (String option : options) field(digest, option);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void field(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
