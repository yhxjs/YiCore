/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback;

import com.yicore.engine.exception.EnginePlatformException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTargetRejectedException;
import com.yicore.engine.runtime.http.transport.OutboundHttpTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InteractionCallbackTargetPolicyTest {

    @Test
    void appliesTheSameConfiguredPortContractWhenSavingAndSending() throws Exception {
        InetAddress publicAddress = address("93.184.216.34");
        InteractionCallbackTargetPolicy policy = policy(publicAddress);

        String origin = policy.validateAndNormalizeOrigin(
                "HTTPS://API.Example.COM:8443/");
        OutboundHttpTransport.ValidatedTarget target = policy.validateTarget(
                origin, "/api/yicore/result");

        assertThat(origin).isEqualTo("https://api.example.com:8443");
        assertThat(target.url())
                .isEqualTo("https://api.example.com:8443/api/yicore/result");
        assertThat(target.host()).isEqualTo("api.example.com");
        assertThat(target.addresses()).isEqualTo(List.of(publicAddress));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://api.example.com:8443",
            "https://api.example.com:0",
            "https://api.example.com:65536",
            "https://api.example.com/path",
            "https://user@api.example.com",
            "https://api.example.com?x=1",
            "https://api.example.com#fragment",
            "https:///missing-host"
    })
    void rejectsUnsafeOriginsBeforeSaving(String origin) throws Exception {
        InteractionCallbackTargetPolicy policy = policy(address("93.184.216.34"));

        assertThatThrownBy(() -> policy.validateAndNormalizeOrigin(origin))
                .isInstanceOf(EnginePlatformException.class);
    }

    @Test
    void rejectsMixedPublicAndPrivateDnsResultsAtSaveAndSend() throws Exception {
        InteractionCallbackTargetPolicy policy = policy(
                address("93.184.216.34"), address("10.0.0.8"));

        assertThatThrownBy(() -> policy.validateAndNormalizeOrigin(
                "https://api.example.com:8443"))
                .isInstanceOf(EnginePlatformException.class);
        assertThatThrownBy(() -> policy.validateTarget(
                "https://api.example.com:8443", "/result"))
                .isInstanceOf(OutboundHttpTargetRejectedException.class);
    }

    @Test
    void keepsDnsFailureRetryableOnlyAtSendTime() {
        UnknownHostException failure = new UnknownHostException("missing.example");
        InteractionCallbackTargetPolicy policy = new InteractionCallbackTargetPolicy(host -> {
            throw failure;
        });

        assertThatThrownBy(() -> policy.validateAndNormalizeOrigin(
                "https://missing.example:8443"))
                .isInstanceOf(EnginePlatformException.class);
        assertThatThrownBy(() -> policy.validateTarget(
                "https://missing.example:8443", "/result"))
                .isSameAs(failure);
    }

    private static InteractionCallbackTargetPolicy policy(InetAddress... addresses) {
        return new InteractionCallbackTargetPolicy(host -> addresses.clone());
    }

    private static InetAddress address(String value) throws UnknownHostException {
        return InetAddress.getByName(value);
    }
}

