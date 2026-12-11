/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import okhttp3.HttpUrl;

import java.util.regex.Pattern;

/** Resolves operation paths using the same canonicalization as the HTTP transport. */
public final class OutboundHttpPath {
    private static final Pattern ESCAPE = Pattern.compile("%([0-9A-Fa-f]{2})");

    private OutboundHttpPath() { }

    public static String withinBase(String base, String relative) {
        requireRelativePath(relative);
        HttpUrl baseUrl = HttpUrl.get(base);
        String directory = baseUrl.encodedPath().replaceAll("/+$", "") + "/";
        HttpUrl target = baseUrl.newBuilder()
                .encodedPath(directory + relative.replaceAll("^/+", ""))
                .build();
        if (!target.encodedPath().startsWith(directory)) {
            throw new IllegalArgumentException("HTTP path must remain within the connection base path");
        }
        return target.toString();
    }

    public static void requireRelativePath(String path) {
        // Also reject forms decoded by upstream routers, including encoded separators
        // and matrix parameters; ordinary encoded slashes in data remain supported.
        String current = path;
        for (int depth = 0; depth < 8; depth++) {
            for (String segment : current.split("[/\\\\?#;]", -1)) {
                if (segment.equals(".") || segment.equals("..")) {
                    throw new IllegalArgumentException("HTTP path must not contain relative directory segments");
                }
            }
            var escapes = ESCAPE.matcher(current);
            if (!escapes.find()) return;
            current = escapes.replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                    Character.toString((char) Integer.parseInt(match.group(1), 16))));
        }
        throw new IllegalArgumentException("HTTP path contains excessive nested encoding");
    }
}
