/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.Address;
import org.xbill.DNS.ExtendedResolver;
import org.xbill.DNS.Name;
import org.xbill.DNS.Record;
import org.xbill.DNS.Resolver;
import org.xbill.DNS.ResolverConfig;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.Type;
import org.xbill.DNS.lookup.LookupResult;
import org.xbill.DNS.lookup.LookupSession;
import org.xbill.DNS.lookup.NoSuchDomainException;
import org.xbill.DNS.lookup.NoSuchRRSetException;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class BoundedDnsResolver {

    private final List<InetSocketAddress> servers;

    BoundedDnsResolver() {
        this(ResolverConfig.getCurrentConfig().servers());
    }

    BoundedDnsResolver(List<InetSocketAddress> servers) {
        this.servers = List.copyOf(servers);
        if (servers.isEmpty()) {
            throw new IllegalArgumentException("DNS servers must not be empty");
        }
    }

    InetAddress[] resolve(String host, long deadlineNanos) throws IOException {
        remainingNanos(deadlineNanos);
        try {
            return new InetAddress[]{Address.getByAddress(host)};
        } catch (UnknownHostException ignored) {
            if (host.matches("[0-9.]+")) {
                throw new OutboundHttpTargetRejectedException();
            }
        }

        Name name;
        try {
            name = Name.fromString(host);
        } catch (IOException failure) {
            throw new UnknownHostException(host);
        }
        Duration timeout = Duration.ofNanos(remainingNanos(deadlineNanos));
        List<Resolver> resolvers = new ArrayList<>(servers.size());
        for (InetSocketAddress server : servers) {
            SimpleResolver resolver = new SimpleResolver(server);
            resolver.setTimeout(timeout);
            resolvers.add(resolver);
        }
        ExtendedResolver resolver = new ExtendedResolver(resolvers);
        resolver.setRetries(1);
        resolver.setTimeout(timeout);
        ResolverConfig config = ResolverConfig.getCurrentConfig();
        LookupSession session = LookupSession.builder()
                .resolver(resolver)
                .ndots(config.ndots())
                .searchPath(config.searchPath())
                .defaultHostsFileParser()
                .build();

        CompletionStage<LookupResult> ipv4 = session.lookupAsync(name, Type.A);
        CompletionStage<LookupResult> ipv6 = session.lookupAsync(name, Type.AAAA);
        List<InetAddress> addresses = new ArrayList<>();
        addAddresses(addresses, ipv4, host, deadlineNanos);
        addAddresses(addresses, ipv6, host, deadlineNanos);
        if (addresses.isEmpty()) {
            throw new UnknownHostException(host);
        }
        return addresses.toArray(InetAddress[]::new);
    }

    private static void addAddresses(
            List<InetAddress> addresses,
            CompletionStage<LookupResult> lookup,
            String host,
            long deadlineNanos
    ) throws IOException {
        try {
            LookupResult result = lookup.toCompletableFuture().get(
                    remainingNanos(deadlineNanos), TimeUnit.NANOSECONDS);
            for (Record record : result.getRecords()) {
                if (record instanceof ARecord ipv4) {
                    addresses.add(InetAddress.getByAddress(host,
                            ipv4.getAddress().getAddress()));
                } else if (record instanceof AAAARecord ipv6) {
                    addresses.add(InetAddress.getByAddress(host,
                            ipv6.getAddress().getAddress()));
                } else {
                    throw new IOException("Unexpected DNS address record");
                }
            }
        } catch (TimeoutException failure) {
            throw timedOut();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            InterruptedIOException interrupted = new InterruptedIOException(
                    "DNS validation interrupted");
            interrupted.initCause(failure);
            throw interrupted;
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof NoSuchRRSetException) {
                return;
            }
            if (cause instanceof NoSuchDomainException) {
                throw new UnknownHostException(host);
            }
            if (System.nanoTime() >= deadlineNanos) {
                throw timedOut();
            }
            if (cause instanceof IOException ioFailure) {
                throw ioFailure;
            }
            throw new IOException("DNS validation failed", cause);
        }
    }

    private static long remainingNanos(long deadlineNanos) throws SocketTimeoutException {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            throw timedOut();
        }
        return remaining;
    }

    private static SocketTimeoutException timedOut() {
        return new SocketTimeoutException("DNS validation timed out");
    }
}
