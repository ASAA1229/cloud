package com.asaa.cloud.provisioning;

/**
 * PENDING (queued, or waiting for a retry) -> RUNNING (claimed by a worker) -> SUCCEEDED | FAILED | CANCELLED.
 * A RUNNING operation whose worker lease expires goes back to being claimable.
 */
public enum OperationState {
    PENDING, RUNNING, SUCCEEDED, FAILED, CANCELLED;

    public boolean isFinished() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }
}
