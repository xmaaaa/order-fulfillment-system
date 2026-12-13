package com.ofs.ai.aftersales;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record AfterSalesTask(String id, String orderId, String owner, Status status,
        Snapshot approvedPlan, Instant approvalExpiresAt, List<Entry> history) {
    public enum Status { PLANNING, WAITING_APPROVAL, APPROVED, EXECUTING, COMPLETED, NEEDS_REVIEW, WITHDRAWN }
    public record Snapshot(String state, long version, BigDecimal totalAmount) {}
    public record Entry(Instant at, String step, String detail) {}
}

