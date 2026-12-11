/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.engine.interaction.callback.delivery;

import com.yicore.engine.domain.po.YcCallbackDelivery;
import com.yicore.engine.execute.ClaimLeaseOwner;
import com.yicore.engine.mapper.YcCallbackDeliveryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Objects;

@Service
public class CallbackDeliveryLeaseService {

    private final YcCallbackDeliveryMapper mapper;
    private final CallbackDeliveryStateMachine stateMachine =
            new CallbackDeliveryStateMachine();

    public CallbackDeliveryLeaseService(YcCallbackDeliveryMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /** Returns a fresh leaseOwner for this claim; subsequent updates must use that identity. */
    @Transactional(rollbackFor = Exception.class)
    public YcCallbackDelivery claimNext(
            String owner,
            Instant now,
            Instant leaseUntil) {
        requireOwner(owner);
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(leaseUntil, "leaseUntil");
        YcCallbackDelivery candidate = mapper.selectNextDueForUpdate(now);
        if (candidate == null) {
            return null;
        }
        stateMachine.require(
                CallbackDeliveryStatus.valueOf(candidate.getStatus()),
                CallbackDeliveryStatus.IN_FLIGHT);
        String claimOwner = ClaimLeaseOwner.create(owner);
        if (mapper.markClaimed(
                candidate.getDeliveryId(), claimOwner, leaseUntil, now) != 1) {
            return null;
        }
        candidate.setStatus(CallbackDeliveryStatus.IN_FLIGHT.name());
        candidate.setAttemptCount(Math.max(0, candidate.getAttemptCount()) + 1);
        candidate.setLeaseOwner(claimOwner);
        candidate.setLeaseUntil(leaseUntil);
        if (candidate.getFirstAttemptAt() == null) {
            candidate.setFirstAttemptAt(now);
        }
        return candidate;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean renewOwnedLease(
            Long deliveryId,
            String owner,
            Instant leaseUntil,
            Instant now) {
        requireOwner(owner);
        Objects.requireNonNull(leaseUntil, "leaseUntil");
        Objects.requireNonNull(now, "now");
        return mapper.renewOwnedLease(
                deliveryId, owner, leaseUntil, now) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean requeueRejectedClaim(
            Long deliveryId,
            String owner,
            Instant nextAttemptAt,
            String errorCode,
            String errorMessage,
            Instant now) {
        requireOwner(owner);
        stateMachine.require(
                CallbackDeliveryStatus.IN_FLIGHT,
                CallbackDeliveryStatus.PENDING);
        return mapper.requeueRejectedClaim(
                deliveryId,
                owner,
                Objects.requireNonNull(nextAttemptAt, "nextAttemptAt"),
                errorCode,
                errorMessage,
                Objects.requireNonNull(now, "now")) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean requeueOwned(
            Long deliveryId,
            String owner,
            Instant nextAttemptAt,
            Integer httpStatus,
            String errorCode,
            String errorMessage,
            Instant now) {
        requireOwner(owner);
        stateMachine.require(
                CallbackDeliveryStatus.IN_FLIGHT,
                CallbackDeliveryStatus.PENDING);
        return mapper.requeueOwned(
                deliveryId,
                owner,
                Objects.requireNonNull(nextAttemptAt, "nextAttemptAt"),
                httpStatus,
                errorCode,
                errorMessage,
                Objects.requireNonNull(now, "now")) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean finishDelivered(
            Long deliveryId,
            String owner,
            Integer httpStatus,
            Instant now) {
        requireOwner(owner);
        stateMachine.require(
                CallbackDeliveryStatus.IN_FLIGHT,
                CallbackDeliveryStatus.DELIVERED);
        Instant completedAt = Objects.requireNonNull(now, "now");
        return mapper.finishOwned(
                deliveryId,
                owner,
                CallbackDeliveryStatus.DELIVERED.name(),
                httpStatus,
                null,
                null,
                null,
                completedAt) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean finishDeadLetter(
            Long deliveryId,
            String owner,
            Integer httpStatus,
            String errorCode,
            String errorMessage,
            Instant now) {
        requireOwner(owner);
        stateMachine.require(
                CallbackDeliveryStatus.IN_FLIGHT,
                CallbackDeliveryStatus.DEAD_LETTER);
        Instant completedAt = Objects.requireNonNull(now, "now");
        return mapper.finishOwned(
                deliveryId,
                owner,
                CallbackDeliveryStatus.DEAD_LETTER.name(),
                httpStatus,
                errorCode,
                errorMessage,
                completedAt,
                completedAt) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public int recoverExpired(Instant now) {
        stateMachine.require(
                CallbackDeliveryStatus.IN_FLIGHT,
                CallbackDeliveryStatus.PENDING);
        Objects.requireNonNull(now, "now");
        // 先将已耗尽重试的过期租约死信，避免“领取-崩溃”热循环无限重放
        mapper.deadLetterExpiredLeases(now, "callback worker lease expired");
        return mapper.recoverExpired(
                now,
                "callback worker lease expired");
    }

    private static void requireOwner(String owner) {
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("owner cannot be blank");
        }
    }
}
