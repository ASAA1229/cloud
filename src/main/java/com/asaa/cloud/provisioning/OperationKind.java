package com.asaa.cloud.provisioning;

/** CREATE and DELETE change a resource's lifecycle; START, STOP and RESTART change a compute resource's power state. */
public enum OperationKind {
    CREATE, DELETE, START, STOP, RESTART;

    public boolean isPowerAction() {
        return this == START || this == STOP || this == RESTART;
    }
}
