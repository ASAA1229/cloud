package com.asaa.cloud.provisioning;

import java.util.EnumSet;
import java.util.Set;

/**
 * Uniform lifecycle of every cloud resource, whatever its type or provider (RES-02).
 * Only the transitions listed here are legal; {@link #requireTransitionTo} refuses the rest.
 *
 * <pre>
 * AWAITING_APPROVAL -> REQUESTED -> PROVISIONING -> ACTIVE -> DELETING -> DELETED
 *        \________________\______________\__________________\-> FAILED -> DELETING
 * </pre>
 * AWAITING_APPROVAL is only used when the organization's policy requires an approval (RES-06).
 */
public enum ResourceState {
    AWAITING_APPROVAL, REQUESTED, PROVISIONING, ACTIVE, FAILED, DELETING, DELETED;

    public Set<ResourceState> next() {
        return switch (this) {
            case AWAITING_APPROVAL -> EnumSet.of(REQUESTED, FAILED);
            case REQUESTED -> EnumSet.of(PROVISIONING, FAILED);
            case PROVISIONING -> EnumSet.of(ACTIVE, FAILED);
            case ACTIVE -> EnumSet.of(DELETING);
            case FAILED -> EnumSet.of(DELETING);
            case DELETING -> EnumSet.of(DELETED, FAILED);
            case DELETED -> EnumSet.noneOf(ResourceState.class);
        };
    }

    public boolean canTransitionTo(ResourceState target) {
        return next().contains(target);
    }

    public boolean isTerminal() {
        return this == DELETED;
    }

    /** Throws {@link IllegalStateException} for an illegal transition, so a programming error can never persist one. */
    public void requireTransitionTo(ResourceState target) {
        if (!canTransitionTo(target)) {
            throw new IllegalStateException("Illegal resource state transition " + this + " -> " + target);
        }
    }
}
