package org.dddml.scenemill.agentpoc.proposal;

import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic PoC implementation of {@link VideoSubmissionGateway}.
 * Tracks total invocations so concurrency tests can prove that double-clicking
 * confirm triggers at most ONE downstream create.
 */
@Component
public class StubVideoSubmissionGateway implements VideoSubmissionGateway {

    private final AtomicInteger invocationCount = new AtomicInteger(0);

    @Override
    public SubmissionResult submit(SubmissionCommand command) {
        invocationCount.incrementAndGet();
        String taskId = "vtask_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return new SubmissionResult(true, taskId, null);
    }

    public int getInvocationCount() {
        return invocationCount.get();
    }

    public void resetInvocationCount() {
        invocationCount.set(0);
    }
}
