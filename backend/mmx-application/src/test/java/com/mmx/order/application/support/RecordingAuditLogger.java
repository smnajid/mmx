package com.mmx.order.application.support;

import com.mmx.order.application.port.out.AuditLogger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Records audit entries; entries written inside a rolled back unit of work are dropped, as in a database. */
public final class RecordingAuditLogger implements AuditLogger {

    public record Entry(UUID orderId, String eventType, String actorId) {}

    private List<Entry> entries = new ArrayList<>();
    private RuntimeException failure;

    public RecordingAuditLogger(InMemoryUnitOfWork unitOfWork) {
        unitOfWork.enlist(() -> {
            List<Entry> before = new ArrayList<>(entries);
            return () -> entries = before;
        });
    }

    public void failWith(RuntimeException failure) {
        this.failure = failure;
    }

    @Override
    public void log(UUID orderId, String eventType, String actorId, Instant eventTime) {
        if (failure != null) {
            throw failure;
        }
        entries.add(new Entry(orderId, eventType, actorId));
    }

    public List<Entry> entries() {
        return entries;
    }
}
