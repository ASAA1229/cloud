package com.asaa.cloud.provisioning;

/** Lets tests of other packages run the background worker step by step. */
public final class WorkerControl {

    private WorkerControl() {
    }

    /** One claim, provider call and result; false when nothing was due. */
    public static boolean runOne(org.springframework.context.ApplicationContext context) {
        return context.getBean(OperationWorker.class).runOne();
    }
}
