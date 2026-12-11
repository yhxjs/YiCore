/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

@ExtendWith(MockitoExtension.class)
class CallbackDeliveryLeaseServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-05T03:00:00Z");
    private static final Instant LEASE_UNTIL = NOW.plusSeconds(60);
    private static final String OWNER = "node-a";

    @Mock
    private YcCallbackDeliveryMapper mapper;

    private CallbackDeliveryLeaseService leases;

    @BeforeEach
    void setUp() {
        leases = new CallbackDeliveryLeaseService(mapper);
    }

    @Test
    void claimsNextDueDeliveryAndIncrementsAttempt() {
        YcCallbackDelivery candidate = pendingDelivery(0);
        when(mapper.selectNextDueForUpdate(NOW)).thenReturn(candidate);
        when(mapper.markClaimed(eq(100L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(1);

        YcCallbackDelivery claimed = leases.claimNext(OWNER, NOW, LEASE_UNTIL);

        assertEquals(CallbackDeliveryStatus.IN_FLIGHT.name(), claimed.getStatus());
        assertEquals(1, claimed.getAttemptCount());
        assertTrue(claimed.getLeaseOwner().startsWith(OWNER + ":"));
        assertEquals(LEASE_UNTIL, claimed.getLeaseUntil());
        assertEquals(NOW, claimed.getFirstAttemptAt());
        verify(mapper).markClaimed(100L, claimed.getLeaseOwner(), LEASE_UNTIL, NOW);
    }

    @Test
    void reclaimByTheSameInstanceGetsADifferentIdentity() {
        when(mapper.selectNextDueForUpdate(NOW)).thenAnswer(ignored -> pendingDelivery(0));
        when(mapper.markClaimed(eq(100L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(1);

        YcCallbackDelivery first = leases.claimNext(OWNER, NOW, LEASE_UNTIL);
        YcCallbackDelivery reclaimed = leases.claimNext(OWNER, NOW, LEASE_UNTIL);

        assertNotEquals(first.getLeaseOwner(), reclaimed.getLeaseOwner());
    }

    @Test
    void returnsNullWhenNoDeliveryIsDueOrClaimWasLost() {
        when(mapper.selectNextDueForUpdate(NOW))
                .thenReturn(null)
                .thenReturn(pendingDelivery(1));
        when(mapper.markClaimed(eq(100L), anyString(), eq(LEASE_UNTIL), eq(NOW))).thenReturn(0);

        assertNull(leases.claimNext(OWNER, NOW, LEASE_UNTIL));
        assertNull(leases.claimNext(OWNER, NOW, LEASE_UNTIL));
    }

    @Test
    void staleOwnerCannotRenewRequeueOrFinishDelivery() {
        when(mapper.renewOwnedLease(100L, OWNER, LEASE_UNTIL, NOW)).thenReturn(0);
        when(mapper.requeueOwned(
                100L, OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "HTTP 503", NOW)).thenReturn(0);
        when(mapper.finishOwned(
                100L, OWNER, CallbackDeliveryStatus.DELIVERED.name(), 204,
                null, null, null, NOW)).thenReturn(0);

        assertFalse(leases.renewOwnedLease(100L, OWNER, LEASE_UNTIL, NOW));
        assertFalse(leases.requeueOwned(
                100L, OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "HTTP 503", NOW));
        assertFalse(leases.finishDelivered(100L, OWNER, 204, NOW));
    }

    @Test
    void rejectedLocalClaimIsRequeuedWithoutConsumingAttempt() {
        when(mapper.requeueRejectedClaim(
                100L, OWNER, NOW,
                "LOCAL_EXECUTOR_REJECTED", "local callback capacity rejected claim", NOW))
                .thenReturn(1);

        assertTrue(leases.requeueRejectedClaim(
                100L, OWNER, NOW,
                "LOCAL_EXECUTOR_REJECTED", "local callback capacity rejected claim", NOW));

        verify(mapper).requeueRejectedClaim(
                100L, OWNER, NOW,
                "LOCAL_EXECUTOR_REJECTED", "local callback capacity rejected claim", NOW);
    }

    @Test
    void ownedDeliveryCanRetryCompleteOrDeadLetter() {
        when(mapper.requeueOwned(
                100L, OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "HTTP 503", NOW)).thenReturn(1);
        when(mapper.finishOwned(
                100L, OWNER, CallbackDeliveryStatus.DELIVERED.name(), 204,
                null, null, null, NOW)).thenReturn(1);
        when(mapper.finishOwned(
                100L, OWNER, CallbackDeliveryStatus.DEAD_LETTER.name(), 400,
                "HTTP_PERMANENT", "HTTP 400", NOW, NOW)).thenReturn(1);

        assertTrue(leases.requeueOwned(
                100L, OWNER, NOW.plusSeconds(5), 503,
                "HTTP_RETRYABLE", "HTTP 503", NOW));
        assertTrue(leases.finishDelivered(100L, OWNER, 204, NOW));
        assertTrue(leases.finishDeadLetter(
                100L, OWNER, 400, "HTTP_PERMANENT", "HTTP 400", NOW));
    }

    @Test
    void recoversExpiredLeasesToPending() {
        when(mapper.recoverExpired(NOW, "callback worker lease expired")).thenReturn(2);

        assertEquals(2, leases.recoverExpired(NOW));

        verify(mapper).recoverExpired(NOW, "callback worker lease expired");
    }

    private static YcCallbackDelivery pendingDelivery(int attempts) {
        YcCallbackDelivery delivery = new YcCallbackDelivery();
        delivery.setDeliveryId(100L);
        delivery.setExecId(42L);
        delivery.setStatus(CallbackDeliveryStatus.PENDING.name());
        delivery.setAttemptCount(attempts);
        delivery.setMaxAttempts(3);
        delivery.setNextAttemptAt(NOW);
        return delivery;
    }
}
