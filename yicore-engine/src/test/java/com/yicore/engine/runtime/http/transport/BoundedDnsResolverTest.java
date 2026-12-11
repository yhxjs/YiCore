/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import org.junit.jupiter.api.Test;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.CNAMERecord;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedDnsResolverTest {

    @Test
    void timedOutQueriesDoNotExhaustResolverCapacity() throws Exception {
        try (DatagramSocket blackhole = new DatagramSocket(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
             TestDnsServer responding = new TestDnsServer()) {
            BoundedDnsResolver slow = new BoundedDnsResolver(List.of(
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), blackhole.getLocalPort())));
            for (int attempt = 0; attempt < 24; attempt++) {
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(25);
                assertThrows(SocketTimeoutException.class,
                        () -> slow.resolve("public.test", deadline));
            }

            BoundedDnsResolver healthy = new BoundedDnsResolver(List.of(responding.address()));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            assertEquals(List.of(InetAddress.getByName("93.184.216.34")),
                    Arrays.asList(healthy.resolve("single.test", deadline)));
        }
    }

    @Test
    void followsAliasesAndReturnsAllIpv4AndIpv6Addresses() throws Exception {
        try (TestDnsServer server = new TestDnsServer()) {
            BoundedDnsResolver resolver = new BoundedDnsResolver(List.of(server.address()));

            InetAddress[] addresses = resolver.resolve("alias.test",
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(2));

            assertEquals(3, addresses.length);
            assertTrue(Arrays.asList(addresses).contains(InetAddress.getByName("93.184.216.34")));
            assertTrue(Arrays.asList(addresses).contains(InetAddress.getByName("10.0.0.8")));
            assertTrue(Arrays.asList(addresses).contains(InetAddress.getByName("2606:4700:4700::1111")));
        }
    }

    @Test
    void policyRejectsPrivateAddressHiddenBehindAnAlias() throws Exception {
        try (TestDnsServer server = new TestDnsServer()) {
            HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(
                    new BoundedDnsResolver(List.of(server.address())));

            assertThrows(OutboundHttpTargetRejectedException.class,
                    () -> policy.validate("https://alias.test", "https://alias.test"));
        }
    }

    private static final class TestDnsServer implements AutoCloseable {
        private final DatagramSocket socket;
        private final Thread thread;

        private TestDnsServer() throws Exception {
            socket = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            thread = new Thread(this::serve, "bounded-dns-test-server");
            thread.setDaemon(true);
            thread.start();
        }

        private InetSocketAddress address() {
            return new InetSocketAddress(InetAddress.getLoopbackAddress(), socket.getLocalPort());
        }

        private void serve() {
            while (!socket.isClosed()) {
                try {
                    byte[] buffer = new byte[2048];
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    Message request = new Message(Arrays.copyOf(packet.getData(), packet.getLength()));
                    Record question = request.getQuestion();
                    Message response = new Message(request.getHeader().getID());
                    response.getHeader().setFlag(Flags.QR);
                    response.addRecord(question, Section.QUESTION);
                    Name name = question.getName();
                    if (name.equals(Name.fromString("alias.test."))) {
                        response.addRecord(new CNAMERecord(name, 1, 30,
                                Name.fromString("public.test.")), Section.ANSWER);
                    } else if (name.equals(Name.fromString("single.test."))) {
                        if (question.getType() == Type.A) {
                            response.addRecord(new ARecord(name, 1, 30,
                                    InetAddress.getByName("93.184.216.34")), Section.ANSWER);
                        }
                    } else if (name.equals(Name.fromString("public.test."))) {
                        if (question.getType() == Type.A) {
                            response.addRecord(new ARecord(name, 1, 30,
                                    InetAddress.getByName("93.184.216.34")), Section.ANSWER);
                            response.addRecord(new ARecord(name, 1, 30,
                                    InetAddress.getByName("10.0.0.8")), Section.ANSWER);
                        } else if (question.getType() == Type.AAAA) {
                            response.addRecord(new AAAARecord(name, 1, 30,
                                    InetAddress.getByName("2606:4700:4700::1111")), Section.ANSWER);
                        }
                    }
                    byte[] wire = response.toWire();
                    socket.send(new DatagramPacket(wire, wire.length,
                            packet.getSocketAddress()));
                } catch (Exception failure) {
                    if (!socket.isClosed()) {
                        throw new IllegalStateException(failure);
                    }
                }
            }
        }

        @Override
        public void close() {
            socket.close();
            try {
                thread.join(1000);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
