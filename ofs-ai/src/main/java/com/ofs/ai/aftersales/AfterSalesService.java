package com.ofs.ai.aftersales;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import static com.ofs.ai.aftersales.AfterSalesTask.Status.*;

/**
 * 【人工确认 B 的任务执行器：纯 Java 业务流程，不调用大模型】
 * propose → WAITING_APPROVAL；approve → APPROVED；resume → 执行/查询结果。
 * 每次转换都保存 TaskStore 文件检查点；这不是 PendingActionStore 的 Map 方案。
 * approve 与 resume 当前是两次显式请求，没有后台自动衔接；循环控制方式（/chat 或 /agent/manual）不影响它。
 * 已发出写请求但结果未知时只查询，禁止自动重发。
 */
@Service
public class AfterSalesService {
    private final TaskStore store;
    private final OrderGateway orders;
    private final String owner;
    private final Clock clock;

    @Autowired
    public AfterSalesService(TaskStore store, OrderGateway orders,
            @Value("${after-sales.operator-user-id:user1}") String owner) {
        this(store, orders, owner, Clock.systemUTC());
    }
    AfterSalesService(TaskStore store, OrderGateway orders, String owner, Clock clock) {
        this.store = store; this.orders = orders; this.owner = owner; this.clock = clock;
    }

    public AfterSalesTask propose(String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid order ID");
        return store.exclusive(() -> {
            AfterSalesTask task = new AfterSalesTask("task-" + UUID.randomUUID(), orderId, owner, PLANNING,
                    null, null, List.of());
            task = record(task, PLANNING, null, null, "REQUESTED", "申请取消订单；尚未执行任何写操作");
            return plan(task);
        });
    }

    public AfterSalesTask get(String id) { return store.get(id); }

    /** Called only by the authenticated human endpoint, never registered as a model tool. */
    public AfterSalesTask approve(String id, long version) {
        return store.exclusive(() -> {
            AfterSalesTask t = store.get(id);
            if (t.status() != WAITING_APPROVAL || t.approvedPlan().version() != version) {
                throw new IllegalArgumentException("No matching plan awaiting approval");
            }
            if (!clock.instant().isBefore(t.approvalExpiresAt())) {
                return record(t, NEEDS_REVIEW, t.approvedPlan(), null, "APPROVAL_EXPIRED", "审批已过期，请重新规划");
            }
            // Save approval BEFORE execution, so a restart cannot lose it.
            return record(t, APPROVED, t.approvedPlan(), t.approvalExpiresAt(), "HUMAN_APPROVED",
                    "人工批准版本 " + version + "；尚未执行，请调用 resume");
        });
    }

    public AfterSalesTask withdraw(String id) {
        return store.exclusive(() -> {
            AfterSalesTask t = store.get(id);
            if (t.status() == EXECUTING || t.status() == COMPLETED) throw new IllegalArgumentException("Cannot withdraw an attempted operation");
            return record(t, WITHDRAWN, t.approvedPlan(), null, "WITHDRAWN", "用户撤回");
        });
    }

    public AfterSalesTask replan(String id) {
        return store.exclusive(() -> {
            AfterSalesTask t = store.get(id);
            if (t.status() != NEEDS_REVIEW && t.status() != WAITING_APPROVAL && t.status() != PLANNING) {
                throw new IllegalArgumentException("Cannot replan this task");
            }
            // An attempted write may not be re-approved under the same task.
            if (t.history().stream().anyMatch(e -> e.step().equals("WRITE_INTENT"))) {
                throw new IllegalArgumentException("Attempted task requires manual reconciliation, not another write");
            }
            return plan(t);
        });
    }

    public AfterSalesTask resume(String id) {
        return store.exclusive(() -> {
            AfterSalesTask t = store.get(id);
            if (t.status() == PLANNING) return plan(t);
            if (t.status() == EXECUTING) return reconcile(t);
            if (t.status() != APPROVED) return t;
            if (!clock.instant().isBefore(t.approvalExpiresAt())) {
                return record(t, NEEDS_REVIEW, t.approvedPlan(), null, "APPROVAL_EXPIRED", "审批已过期，请重新规划");
            }
            OrderGateway.OrderSnapshot order;
            try { order = orders.read(t.orderId()); }
            catch (RuntimeException e) {
                return record(t, APPROVED, t.approvedPlan(), t.approvalExpiresAt(), "READ_RETRY", "订单读取失败；未执行，可恢复");
            }
            if (!matches(t, order)) {
                return record(t, NEEDS_REVIEW, t.approvedPlan(), null, "STALE_PLAN", "订单归属、状态、版本或金额变化，请重新规划并审批");
            }
            // Persist intent before side effects. A crash anywhere after this point goes to read-only reconciliation.
            t = record(t, EXECUTING, t.approvedPlan(), t.approvalExpiresAt(), "WRITE_INTENT",
                    "请求取消未支付订单；任务标识 " + t.id());
            try { orders.cancelUnpaid(t.orderId(), t.owner(), t.approvedPlan().version()); }
            catch (RuntimeException e) {
                return record(t, EXECUTING, t.approvedPlan(), t.approvalExpiresAt(), "OUTCOME_UNKNOWN",
                        "调用未确认成功；只允许查询结果，禁止自动重发");
            }
            return reconcile(t);
        });
    }

    private AfterSalesTask plan(AfterSalesTask t) {
        OrderGateway.OrderSnapshot order;
        try { order = orders.read(t.orderId()); }
        catch (RuntimeException e) { return record(t, PLANNING, null, null, "READ_RETRY", "查询失败，恢复后重试"); }
        if (!t.owner().equals(order.userId())) {
            return record(t, NEEDS_REVIEW, null, null, "DENIED", "订单不属于当前配置的运营用户");
        }
        if (!Set.of("DRAFT", "SUBMITTED").contains(order.state())) {
            return record(t, NEEDS_REVIEW, null, null, "MANUAL_REQUIRED",
                    "状态 " + order.state() + "：已支付订单需退款能力，已发货订单需退货能力；本版本转人工，不宣称退款或取消完成");
        }
        var snapshot = new AfterSalesTask.Snapshot(order.state(), order.version(), order.totalAmount());
        return record(t, WAITING_APPROVAL, snapshot, clock.instant().plus(Duration.ofMinutes(10)),
                "PLAN_READY", "取消未支付订单；不涉及退款；规则 unpaid-cancel-v1。请人工核对订单、金额及版本后审批");
    }

    private boolean matches(AfterSalesTask t, OrderGateway.OrderSnapshot o) {
        var p = t.approvedPlan();
        return t.owner().equals(o.userId()) && p.state().equals(o.state()) && p.version() == o.version()
                && p.totalAmount().compareTo(o.totalAmount()) == 0;
    }

    private AfterSalesTask reconcile(AfterSalesTask t) {
        OrderGateway.OrderSnapshot order;
        try { order = orders.read(t.orderId()); }
        catch (RuntimeException e) {
            return record(t, EXECUTING, t.approvedPlan(), t.approvalExpiresAt(), "RECONCILE_RETRY", "结果查询失败；稍后恢复，禁止重复写入");
        }
        if (t.owner().equals(order.userId()) && order.state().equals("CANCELLED")) {
            return record(t, COMPLETED, t.approvedPlan(), null, "RESULT_VERIFIED",
                    "查询确认订单已取消；不代表由本任务独立完成，不涉及退款或库存释放确认");
        }
        return record(t, NEEDS_REVIEW, t.approvedPlan(), null, "UNRESOLVED",
                "未查到取消结果，或订单归属变化；转人工核对，不自动重发");
    }

    private AfterSalesTask record(AfterSalesTask t, AfterSalesTask.Status status,
            AfterSalesTask.Snapshot plan, Instant expires, String step, String detail) {
        var history = new ArrayList<>(t.history());
        history.add(new AfterSalesTask.Entry(clock.instant(), step, detail));
        var updated = new AfterSalesTask(t.id(), t.orderId(), t.owner(), status, plan, expires, List.copyOf(history));
        store.save(updated);
        return updated;
    }
}

