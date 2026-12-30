package com.ofs.ai.aftersales;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class AfterSalesServiceTest {
    @TempDir Path directory;
    private static final Clock NOW = Clock.fixed(Instant.parse("2026-11-28T00:00:00Z"), ZoneOffset.UTC);
    private TaskStore store() throws Exception {
        return new TaskStore(directory.toString(), new ObjectMapper().findAndRegisterModules());
    }
    private AfterSalesService service(TaskStore store, FakeOrders orders) {
        return new AfterSalesService(store, orders, "user1", NOW);
    }
    private AfterSalesTask approve(AfterSalesService service) {
        var task = service.propose("ORD-1");
        return service.approve(task.id(), task.approvedPlan().version());
    }

    @Test void approvalSurvivesRestartAndCompletesOnlyAfterReadback() throws Exception {
        FakeOrders orders = new FakeOrders();
        String id;
        try (var store = store()) {
            var service = service(store, orders);
            var task = approve(service);
            id = task.id();
            assertThat(orders.writes).isZero();
        }
        try (var store = store()) {
            var service = service(store, orders);
            assertThat(service.resume(id).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(service.resume(id).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(orders.writes).isEqualTo(1);
            assertThat(service.get(id).history()).extracting(AfterSalesTask.Entry::step)
                    .containsSubsequence("REQUESTED", "PLAN_READY", "HUMAN_APPROVED", "WRITE_INTENT", "RESULT_VERIFIED");
        }
    }

    @Test void waitingApprovalSurvivesRestartWithoutExecuting() throws Exception {
        String id;
        FakeOrders orders = new FakeOrders();
        try (var store = store()) { id = service(store, orders).propose("ORD-1").id(); }
        try (var store = store()) {
            assertThat(service(store, orders).resume(id).status()).isEqualTo(AfterSalesTask.Status.WAITING_APPROVAL);
            assertThat(orders.writes).isZero();
        }
    }

    @Test void lostResponseIsReconciledWithoutSecondWrite() throws Exception {
        FakeOrders orders = new FakeOrders();
        orders.loseResponse = true;
        try (var store = store()) {
            var service = service(store, orders);
            var t = approve(service);
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.EXECUTING);
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(orders.writes).isEqualTo(1);
        }
    }

    @Test void crashAfterSuccessfulWriteRecoversFromPersistedIntent() throws Exception {
        FakeOrders orders = new FakeOrders();
        orders.crash = true;
        String id;
        try (var store = store()) {
            var service = service(store, orders);
            id = approve(service).id();
            String taskId = id;
            assertThatThrownBy(() -> service.resume(taskId)).isInstanceOf(AssertionError.class);
        }
        try (var store = store()) {
            assertThat(service(store, orders).resume(id).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(orders.writes).isEqualTo(1);
        }
    }

    @Test void uncertainFailureNeverBlindlyRetriesOrAllowsReapproval() throws Exception {
        FakeOrders orders = new FakeOrders();
        orders.failBeforeWrite = true;
        try (var store = store()) {
            var service = service(store, orders);
            var t = approve(service);
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.EXECUTING);
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            service.resume(t.id());
            assertThatThrownBy(() -> service.replan(t.id())).isInstanceOf(IllegalArgumentException.class);
            assertThat(orders.writes).isEqualTo(1);
        }
    }

    @Test void staleApprovalAndRaceAtWriteCannotCancelPaidOrder() throws Exception {
        FakeOrders orders = new FakeOrders();
        try (var store = store()) {
            var service = service(store, orders);
            var t = approve(service);
            orders.state = "PAID"; orders.version++;
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            assertThat(orders.writes).isZero();
            orders.state = "SUBMITTED";
            var next = approve(service);
            orders.race = true;
            service.resume(next.id());
            assertThat(service.resume(next.id()).status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            assertThat(orders.state).isEqualTo("PAID");
        }
    }

    @Test void otherOwnersAndUnsupportedStatesNeverBecomeExecutable() throws Exception {
        FakeOrders orders = new FakeOrders();
        try (var store = store()) {
            var service = service(store, orders);
            orders.owner = "other";
            assertThat(service.propose("ORD-1").status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            orders.owner = "user1";
            for (String state : List.of("PAID", "SHIPPED", "CANCELLED")) {
                orders.state = state;
                assertThat(service.propose("ORD-1").status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            }
            assertThat(orders.writes).isZero();
        }
    }

    @Test void expiredApprovalsAndWithdrawalsDoNotWrite() throws Exception {
        FakeOrders orders = new FakeOrders();
        try (var store = store()) {
            var service = service(store, orders);
            var waiting = service.propose("ORD-1");
            var later = new AfterSalesService(store, orders, "user1", Clock.offset(NOW, Duration.ofMinutes(11)));
            assertThat(later.approve(waiting.id(), waiting.approvedPlan().version()).status())
                    .isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            var approved = approve(service);
            assertThat(later.resume(approved.id()).status()).isEqualTo(AfterSalesTask.Status.NEEDS_REVIEW);
            var withdrawn = approve(service);
            service.withdraw(withdrawn.id());
            assertThat(service.resume(withdrawn.id()).status()).isEqualTo(AfterSalesTask.Status.WITHDRAWN);
            assertThat(orders.writes).isZero();
        }
    }

    @Test void retriesAfterReadFailurePreserveApproval() throws Exception {
        FakeOrders orders = new FakeOrders();
        try (var store = store()) {
            var service = service(store, orders);
            var t = approve(service);
            orders.readFails = true;
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.APPROVED);
            orders.readFails = false;
            assertThat(service.resume(t.id()).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
        }
    }

    @Test void concurrentResumeSendsOnlyOneWrite() throws Exception {
        FakeOrders orders = new FakeOrders();
        try (var store = store(); var pool = Executors.newFixedThreadPool(2)) {
            var service = service(store, orders);
            var t = approve(service);
            var a = pool.submit(() -> service.resume(t.id()));
            var b = pool.submit(() -> service.resume(t.id()));
            assertThat(a.get(5, TimeUnit.SECONDS).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(b.get(5, TimeUnit.SECONDS).status()).isEqualTo(AfterSalesTask.Status.COMPLETED);
            assertThat(orders.writes).isEqualTo(1);
            assertThatThrownBy(() -> service.approve(t.id(), 1)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void secondWriterAndPathTraversalAreRejected() throws Exception {
        try (var store = store()) {
            assertThatThrownBy(this::store).isInstanceOf(java.nio.channels.OverlappingFileLockException.class);
            assertThatThrownBy(() -> store.get("../secrets")).isInstanceOf(IllegalArgumentException.class);
        }
    }

    static class FakeOrders implements OrderGateway {
        String state = "SUBMITTED", owner = "user1";
        long version = 1;
        int writes;
        boolean loseResponse, crash, failBeforeWrite, race, readFails;
        public OrderSnapshot read(String id) {
            if (readFails) throw new IllegalStateException("unavailable");
            return new OrderSnapshot(id, owner, state, version, new BigDecimal("99.00"));
        }
        public void cancelUnpaid(String id, String owner, long expectedVersion) {
            writes++;
            if (race) { state = "PAID"; version++; }
            if (failBeforeWrite || version != expectedVersion) throw new IllegalStateException("write failed");
            state = "CANCELLED"; version++;
            if (crash) throw new AssertionError("simulated process crash");
            if (loseResponse) throw new IllegalStateException("timeout after commit");
        }
    }
}

