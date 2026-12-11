/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.server.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

@Component
public final class TrustedProxyClientAddressResolver {
    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private final List<CidrRange> trustedProxies;

    public TrustedProxyClientAddressResolver(
            @Value("${yicore.security.trusted-proxies:}") String trustedProxyCidrs) {
        this.trustedProxies = parseCidrs(trustedProxyCidrs);
    }

    public String resolve(HttpServletRequest request) {
        String remoteText = request.getRemoteAddr();
        InetAddress remoteAddress = parseLiteral(remoteText);
        if (remoteAddress == null || !isTrusted(remoteAddress)) {
            return normalized(remoteAddress, remoteText);
        }

        String forwardedFor = request.getHeader(FORWARDED_FOR);
        if (forwardedFor == null || forwardedFor.isBlank()) {
            return remoteAddress.getHostAddress();
        }
        String[] hops = forwardedFor.split(",", -1);
        String farthest = remoteAddress.getHostAddress();
        for (int index = hops.length - 1; index >= 0; index--) {
            InetAddress hop = parseLiteral(hops[index]);
            if (hop == null) {
                return remoteAddress.getHostAddress();
            }
            farthest = hop.getHostAddress();
            if (!isTrusted(hop)) {
                return farthest;
            }
        }
        return farthest;
    }

    boolean isSecure(HttpServletRequest request) {
        if (request.isSecure()) {
            return true;
        }
        InetAddress peer = parseLiteral(request.getRemoteAddr());
        if (peer == null || !isTrusted(peer)) {
            return false;
        }
        var protocols = request.getHeaders("X-Forwarded-Proto");
        return protocols.hasMoreElements() && "https".equalsIgnoreCase(protocols.nextElement())
                && !protocols.hasMoreElements();
    }

    private boolean isTrusted(InetAddress address) {
        return trustedProxies.stream().anyMatch(range -> range.contains(address));
    }

    private static List<CidrRange> parseCidrs(String configuredCidrs) {
        if (configuredCidrs == null || configuredCidrs.isBlank()) {
            return List.of();
        }
        List<CidrRange> ranges = new ArrayList<>();
        for (String value : configuredCidrs.split(",", -1)) {
            String cidr = value.trim();
            if (cidr.isEmpty()) {
                throw new IllegalStateException("yicore.security.trusted-proxies contains an empty CIDR");
            }
            int slash = cidr.lastIndexOf('/');
            String addressText = slash < 0 ? cidr : cidr.substring(0, slash);
            InetAddress address = parseLiteral(addressText);
            if (address == null) {
                throw new IllegalStateException("Invalid trusted proxy CIDR: " + cidr);
            }
            int maxBits = address.getAddress().length * Byte.SIZE;
            int prefixBits;
            try {
                prefixBits = slash < 0
                        ? maxBits : Integer.parseInt(cidr.substring(slash + 1));
            } catch (NumberFormatException failure) {
                throw new IllegalStateException("Invalid trusted proxy CIDR: " + cidr, failure);
            }
            if (prefixBits < 0 || prefixBits > maxBits) {
                throw new IllegalStateException("Invalid trusted proxy CIDR: " + cidr);
            }
            ranges.add(new CidrRange(address.getAddress(), prefixBits));
        }
        return List.copyOf(ranges);
    }

    private static InetAddress parseLiteral(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.isEmpty() || value.indexOf('%') >= 0) {
            return null;
        }
        try {
            if (value.indexOf(':') >= 0) {
                if (!value.matches("[0-9A-Fa-f:.]+")) {
                    return null;
                }
                InetAddress address = InetAddress.getByName(value);
                return address.getAddress().length == 16 ? address : null;
            }
            String[] octets = value.split("\\.", -1);
            if (octets.length != 4) {
                return null;
            }
            byte[] bytes = new byte[4];
            for (int index = 0; index < octets.length; index++) {
                if (octets[index].isEmpty() || !octets[index].matches("[0-9]{1,3}")) {
                    return null;
                }
                int octet = Integer.parseInt(octets[index]);
                if (octet > 255) {
                    return null;
                }
                bytes[index] = (byte) octet;
            }
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException | NumberFormatException invalid) {
            return null;
        }
    }

    private static String normalized(InetAddress parsed, String fallback) {
        if (parsed != null) {
            return parsed.getHostAddress();
        }
        return fallback == null || fallback.isBlank() ? "<unknown>" : fallback.trim();
    }

    private record CidrRange(byte[] network, int prefixBits) {
        private boolean contains(InetAddress candidate) {
            byte[] address = candidate.getAddress();
            if (address.length != network.length) {
                return false;
            }
            int completeBytes = prefixBits / Byte.SIZE;
            int remainingBits = prefixBits % Byte.SIZE;
            for (int index = 0; index < completeBytes; index++) {
                if (address[index] != network[index]) {
                    return false;
                }
            }
            if (remainingBits == 0) {
                return true;
            }
            int mask = 0xff << (Byte.SIZE - remainingBits);
            return (address[completeBytes] & mask) == (network[completeBytes] & mask);
        }
    }
}
