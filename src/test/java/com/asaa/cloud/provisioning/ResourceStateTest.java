package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;

import org.junit.jupiter.api.Test;

class ResourceStateTest {

    @Test
    void happyPathAndDeletionAreLegal() {
        assertDoesNotThrow(() -> ResourceState.REQUESTED.requireTransitionTo(ResourceState.PROVISIONING));
        assertDoesNotThrow(() -> ResourceState.PROVISIONING.requireTransitionTo(ResourceState.ACTIVE));
        assertDoesNotThrow(() -> ResourceState.ACTIVE.requireTransitionTo(ResourceState.DELETING));
        assertDoesNotThrow(() -> ResourceState.DELETING.requireTransitionTo(ResourceState.DELETED));
    }

    @Test
    void everyNonTerminalStateCanEventuallyFailOrBeDeleted() {
        for (ResourceState s : EnumSet.complementOf(EnumSet.of(ResourceState.DELETED))) {
            assertTrue(s.canTransitionTo(ResourceState.FAILED) || s.canTransitionTo(ResourceState.DELETING),
                s + " must be able to fail or be deleted");
        }
    }

    @Test
    void illegalTransitionsAreRefused() {
        assertThrows(IllegalStateException.class, () -> ResourceState.REQUESTED.requireTransitionTo(ResourceState.ACTIVE));
        assertThrows(IllegalStateException.class, () -> ResourceState.ACTIVE.requireTransitionTo(ResourceState.PROVISIONING));
        assertThrows(IllegalStateException.class, () -> ResourceState.ACTIVE.requireTransitionTo(ResourceState.DELETED));
        assertThrows(IllegalStateException.class, () -> ResourceState.FAILED.requireTransitionTo(ResourceState.ACTIVE));
        assertThrows(IllegalStateException.class, () -> ResourceState.ACTIVE.requireTransitionTo(ResourceState.ACTIVE));
    }

    @Test
    void approvalGatesProvisioning() {
        assertDoesNotThrow(() -> ResourceState.AWAITING_APPROVAL.requireTransitionTo(ResourceState.REQUESTED));
        assertDoesNotThrow(() -> ResourceState.AWAITING_APPROVAL.requireTransitionTo(ResourceState.FAILED));
        assertThrows(IllegalStateException.class, () -> ResourceState.AWAITING_APPROVAL.requireTransitionTo(ResourceState.PROVISIONING));
        assertThrows(IllegalStateException.class, () -> ResourceState.AWAITING_APPROVAL.requireTransitionTo(ResourceState.ACTIVE));
        assertThrows(IllegalStateException.class, () -> ResourceState.AWAITING_APPROVAL.requireTransitionTo(ResourceState.DELETING));
    }

    @Test
    void deletedIsTerminal() {
        assertTrue(ResourceState.DELETED.isTerminal());
        assertEquals(EnumSet.noneOf(ResourceState.class), ResourceState.DELETED.next());
        for (ResourceState s : ResourceState.values()) {
            assertFalse(ResourceState.DELETED.canTransitionTo(s));
        }
    }
}
