/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.runtime.http.transport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpOutboundUrlPolicyTest {
    @Test
    void registeredGatewayPrivateTargetsStayPinnedAndOrdinaryHttpStillRejectsThem() throws Exception {
        var address = InetAddress.getByAddress(new byte[]{10, 0, 0, 12});
        var policy = new HttpOutboundUrlPolicy(host -> new InetAddress[]{address});
        String url = "http://business.internal:9090/rpc";
        assertEquals(List.of(address), policy.validateGateway(url, 1000).addresses());
        assertThrows(OutboundHttpTargetRejectedException.class, () -> policy.validate(url, url));
        var metadata = new HttpOutboundUrlPolicy(host -> new InetAddress[]{InetAddress.getByAddress(new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254})});
        assertThrows(OutboundHttpTargetRejectedException.class, () -> metadata.validateGateway(url, 1000));
    }

    @Test
    void requestCopiesHeadersAndRequiresBoundedFields() {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Test", "value");
        OutboundHttpTransport.Request request = new OutboundHttpTransport.Request(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                "https://example.test/${id}",
                "https://example.test/7",
                "post",
                headers,
                "{}",
                1000,
                2000,
                OutboundHttpTransport.ResponseMode.BOUNDED_BODY);
        headers.clear();

        assertEquals(Map.of("X-Test", "value"), request.headers());
        assertEquals("POST", request.method());
        assertThrows(UnsupportedOperationException.class,
                () -> request.headers().put("X-Other", "value"));
        assertThrows(IllegalArgumentException.class, () -> requestWith(
                request, " ", 1000, 2000));
        assertThrows(IllegalArgumentException.class, () -> requestWith(
                request, "GET", 0, 2000));
        assertThrows(IllegalArgumentException.class, () -> requestWith(
                request, "GET", 1000, 0));
    }

    @Test
    void onlyCallbacksMayCarryAnExactlyMatchingValidatedTarget() throws Exception {
        OutboundHttpTransport.ValidatedTarget target =
                new OutboundHttpTransport.ValidatedTarget(
                        URI.create("https://example.test:8443/result"),
                        List.of(address("93.184.216.34")));

        assertThrows(IllegalArgumentException.class, () -> requestWithTarget(
                OutboundHttpTransport.Purpose.HTTP_DATA_SOURCE,
                "https://example.test:8443/result",
                target));
        assertThrows(IllegalArgumentException.class, () -> requestWithTarget(
                OutboundHttpTransport.Purpose.ENCRYPTED_CALLBACK,
                "https://example.test:9443/result",
                target));
        assertDoesNotThrow(() -> requestWithTarget(
                OutboundHttpTransport.Purpose.ENCRYPTED_CALLBACK,
                "https://example.test:8443/result",
                target));
    }

    @Test
    void responseNormalizesNullBody() {
        assertEquals("", new OutboundHttpTransport.Response(204, null).body());
    }

    @Test
    void allowsStaticPublicTargetsAndDefaultPorts() throws Exception {
        List<String> resolvedHosts = new ArrayList<>();
        InetAddress publicAddress = address("93.184.216.34");
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(host -> {
            resolvedHosts.add(host);
            return new InetAddress[]{publicAddress};
        });

        OutboundHttpTransport.ValidatedTarget target = policy.validate(
                "https://example.test/orders/${id}",
                "https://example.test/orders/7");
        assertDoesNotThrow(() -> policy.validate(
                "http://example.test:80/health",
                "http://example.test:80/health"));
        assertDoesNotThrow(() -> policy.validate(
                "https://example.test:443/health",
                "https://example.test:443/health"));

        assertEquals("https://example.test/orders/7", target.url());
        assertEquals("example.test", target.host());
        assertEquals(List.of(publicAddress), target.addresses());
        assertEquals(
                List.of("example.test", "example.test", "example.test"), resolvedHosts);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "${url}",
            "${scheme}://example.test/path",
            "https://${host}/path",
            "https://example.test:${port}/path"
    })
    void rejectsDynamicOrigins(String template) throws Exception {
        HttpOutboundUrlPolicy policy = publicPolicy();

        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> policy.validate(template, "https://example.test/path"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1",
            "http://2130706433",
            "http://10.0.0.1",
            "http://100.64.0.1",
            "http://169.254.169.254/latest/meta-data/",
            "http://172.16.0.1",
            "http://192.168.0.1",
            "http://192.0.2.1",
            "http://198.18.0.1",
            "http://224.0.0.1",
            "http://240.0.0.1",
            "http://168.63.129.16",
            "http://[::1]",
            "http://[fe80::1]",
            "http://[fd00:ec2::254]",
            "http://[ff02::1]",
            "http://[2001:db8::1]",
            "http://[::ffff:127.0.0.1]",
            "http://[::ffff:169.254.169.254]"
    })
    void rejectsDirectNonPublicTargets(String url) {
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy();

        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> policy.validate(url, url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ftp://93.184.216.34/resource",
            "https://user@93.184.216.34/resource",
            "https://93.184.216.34:8443/resource",
            "http://93.184.216.34:443/resource",
            "https:///missing-host",
            "not-a-url"
    })
    void rejectsMalformedOrUnsupportedTargets(String url) {
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy();

        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> policy.validate(url, url));
    }

    @Test
    void rejectsHostWhenAnyResolvedAddressIsNonPublic() throws Exception {
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(host -> new InetAddress[]{
                address("93.184.216.34"),
                address("10.0.0.8")
        });

        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> policy.validate("https://example.test", "https://example.test"));
    }

    @Test
    void rejectsIpv4MappedNonPublicResolvedAddresses() throws Exception {
        HttpOutboundUrlPolicy privatePolicy = new HttpOutboundUrlPolicy(host ->
                new InetAddress[]{mappedIpv6(new byte[]{10, 0, 0, 1})});
        HttpOutboundUrlPolicy metadataPolicy = new HttpOutboundUrlPolicy(host ->
                new InetAddress[]{mappedIpv6(new byte[]{
                        (byte) 169, (byte) 254, (byte) 169, (byte) 254})});

        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> privatePolicy.validate("https://example.test", "https://example.test"));
        assertThrows(OutboundHttpTargetRejectedException.class,
                () -> metadataPolicy.validate("https://example.test", "https://example.test"));
    }

    @Test
    void allowsIpv4MappedPublicResolvedAddresses() throws Exception {
        InetAddress mappedPublic = mappedIpv6(new byte[]{93, (byte) 184, (byte) 216, (byte) 34});
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(host ->
                new InetAddress[]{mappedPublic});

        OutboundHttpTransport.ValidatedTarget target = policy.validate(
                "https://example.test", "https://example.test");

        assertEquals(List.of(mappedPublic), target.addresses());
    }

    @Test
    void propagatesDnsResolutionFailure() {
        UnknownHostException unresolved = new UnknownHostException("missing.test");
        HttpOutboundUrlPolicy policy = new HttpOutboundUrlPolicy(host -> {
            throw unresolved;
        });

        UnknownHostException actual = assertThrows(UnknownHostException.class,
                () -> policy.validate("https://missing.test", "https://missing.test"));

        assertSame(unresolved, actual);
    }

    private static OutboundHttpTransport.Request requestWith(
            OutboundHttpTransport.Request source,
            String method,
            int connectTimeoutMs,
            int requestTimeoutMs
    ) {
        return new OutboundHttpTransport.Request(
                source.purpose(),
                source.urlTemplate(),
                source.resolvedUrl(),
                method,
                source.headers(),
                source.body(),
                connectTimeoutMs,
                requestTimeoutMs,
                source.responseMode());
    }

    private static OutboundHttpTransport.Request requestWithTarget(
            OutboundHttpTransport.Purpose purpose,
            String resolvedUrl,
            OutboundHttpTransport.ValidatedTarget target
    ) {
        return new OutboundHttpTransport.Request(
                purpose,
                "https://example.test:8443",
                resolvedUrl,
                "POST",
                Map.of(),
                "{}",
                1000,
                2000,
                OutboundHttpTransport.ResponseMode.DISCARD_BODY,
                target);
    }

    private static HttpOutboundUrlPolicy publicPolicy() throws Exception {
        InetAddress publicAddress = address("93.184.216.34");
        return new HttpOutboundUrlPolicy(host -> new InetAddress[]{publicAddress});
    }

    private static InetAddress address(String value) throws UnknownHostException {
        return InetAddress.getByName(value);
    }

    private static InetAddress mappedIpv6(byte[] ipv4) throws UnknownHostException {
        byte[] raw = new byte[16];
        raw[10] = (byte) 0xff;
        raw[11] = (byte) 0xff;
        raw[12] = ipv4[0];
        raw[13] = ipv4[1];
        raw[14] = ipv4[2];
        raw[15] = ipv4[3];
        return InetAddress.getByAddress(raw);
    }
}
