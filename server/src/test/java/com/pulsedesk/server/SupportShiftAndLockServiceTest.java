package com.pulsedesk.server;

import com.pulsedesk.server.config.SqliteDatabaseManager;
import com.pulsedesk.server.repository.ConversationRepository;
import com.pulsedesk.server.service.SupportShiftAndLockService;
import com.pulsedesk.server.service.SupportShiftAndLockService.ShiftStatus;
import com.pulsedesk.server.service.SupportShiftAndLockService.TicketLockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SupportShiftAndLockServiceTest {

    @Test
    void atomicClaimAllowsOnlyOneConcurrentAgent() throws Exception {
        SupportShiftAndLockService service = new SupportShiftAndLockService();
        String convId = "support_buihaianh12_gmail_com";

        int threadCount = 8;
        for (int i = 0; i < threadCount; i++) {
            service.setShiftStatus(
                    "agent" + i + "@pulsedesk.vn",
                    "Tư vấn viên #" + i,
                    "STAFF",
                    "CA_SANG",
                    ShiftStatus.ON_DUTY,
                    true
            );
        }

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger(0);
        AtomicInteger conflicts = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {}
                var res = service.claimConversation(
                        convId,
                        "agent" + idx + "@pulsedesk.vn",
                        "Tư vấn viên #" + idx,
                        "STAFF",
                        "CA_SANG"
                );
                if (res.success()) {
                    winners.incrementAndGet();
                } else if ("CONVERSATION_LOCKED_BY_OTHER".equals(res.code())) {
                    conflicts.incrementAndGet();
                }
            }));
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        go.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(1, winners.get(), "Chỉ duy nhất 1 tư vấn viên được chiếm khóa.");
        assertEquals(threadCount - 1, conflicts.get(), "Tất cả luồng còn lại phải nhận CONVERSATION_LOCKED_BY_OTHER.");
        assertEquals(TicketLockState.ASSIGNED, service.getLock(convId).state());
    }

    @Test
    void enforcesOnDutyReleaseTransferAndDisconnectAutoUnlock() {
        SupportShiftAndLockService service = new SupportShiftAndLockService();
        String convId = "support_customer_one";

        service.setShiftStatus("leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG", ShiftStatus.OFF_DUTY, true);
        service.setShiftStatus("vu@test.vn", "Van Vu Nguyen", "ADMIN", "CA_SANG", ShiftStatus.ON_DUTY, true);

        // OFF_DUTY không được claim hoặc trả lời
        var offDutyClaim = service.claimConversation(convId, "leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG");
        assertFalse(offDutyClaim.success());
        assertEquals("SHIFT_NOT_ON_DUTY", offDutyClaim.code());

        var offDutySend = service.validateAndAcquireForSend(convId, false, "leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG");
        assertFalse(offDutySend.success());
        assertEquals("SHIFT_NOT_ON_DUTY", offDutySend.code());

        // Bật ON_DUTY cho Leo và claim thành công
        service.setShiftStatus("leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG", ShiftStatus.ON_DUTY, true);
        var leoClaim = service.claimConversation(convId, "leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG");
        assertTrue(leoClaim.success());
        assertEquals(TicketLockState.ASSIGNED, service.getLock(convId).state());

        // Vũ gửi tin vào phòng Leo đang giữ -> bị chặn CONVERSATION_LOCKED_BY_OTHER
        var vuSendBlocked = service.validateAndAcquireForSend(convId, false, "vu@test.vn", "Van Vu Nguyen", "ADMIN", "CA_SANG");
        assertFalse(vuSendBlocked.success());
        assertEquals("CONVERSATION_LOCKED_BY_OTHER", vuSendBlocked.code());

        // Chuyển giao sang Vũ đang ON_DUTY
        var transfer = service.transferConversation(convId, "leo@test.vn", "vu@test.vn");
        assertTrue(transfer.success());
        assertEquals("vu@test.vn", service.getLock(convId).assignedUserId());

        // Vũ ngắt kết nối đột ngột -> tự nhả về WAITING
        var released = service.handleAgentDisconnect("vu@test.vn");
        assertEquals(1, released.size());
        assertEquals(TicketLockState.WAITING, service.getLock(convId).state());
        assertEquals("", service.getLock(convId).assignedUserId());

        // Leo nhận lại -> resolve -> khách hàng nhắn tin lại tự mở về WAITING
        assertTrue(service.claimConversation(convId, "leo@test.vn", "Leo Bui", "ADMIN", "CA_SANG").success());
        assertTrue(service.resolveConversation(convId, "leo@test.vn", "ADMIN").success());
        assertEquals(TicketLockState.RESOLVED, service.getLock(convId).state());

        var custMsg = service.validateAndAcquireForSend(convId, true, "cust@test.vn", "Customer", "CUSTOMER", "");
        assertTrue(custMsg.success());
        assertEquals(TicketLockState.WAITING, service.getLock(convId).state());
        assertFalse(custMsg.changedLocks().isEmpty());
    }

    @Test
    void preservesLockAcrossSocketCloseAndKeepsResolverOnResolved() {
        SupportShiftAndLockService service = new SupportShiftAndLockService();
        String convId = "support_buihaianh12_gmail_com";

        service.setShiftStatus("leobui12@gmail.com", "Leo Bui", "ADMIN", "CA_SANG", ShiftStatus.ON_DUTY, true);
        assertTrue(service.claimConversation(convId, "leobui12@gmail.com", "Leo Bui", "ADMIN", "CA_SANG").success());

        // Đóng socket chuyển tài khoản sang Milcah Bui -> khóa ASSIGNED của Leo Bui phải được giữ nguyên
        var offlineSession = service.markAgentSocketClosed("leobui12@gmail.com");
        assertNotNull(offlineSession);
        assertFalse(offlineSession.online());
        assertEquals(TicketLockState.ASSIGNED, service.getLock(convId).state());
        assertEquals("Leo Bui", service.getLock(convId).assignedInternalName());

        // Xác nhận hoàn tất -> RESOLVED vẫn phải giữ assignedInternalName = "Leo Bui"
        service.setShiftStatus("leobui12@gmail.com", "Leo Bui", "ADMIN", "CA_SANG", ShiftStatus.ON_DUTY, true);
        var resolved = service.resolveConversation(convId, "leobui12@gmail.com", "ADMIN");
        assertTrue(resolved.success());
        assertEquals(TicketLockState.RESOLVED, service.getLock(convId).state());
        assertEquals("Leo Bui", service.getLock(convId).assignedInternalName());
        assertEquals("leobui12@gmail.com", service.getLock(convId).assignedUserId());
    }

    @Test
    void persistsAndReloadsAssignedAndResolvedLocksAcrossRestart(@TempDir Path tempDir) {
        SqliteDatabaseManager db = new SqliteDatabaseManager(tempDir.resolve("locks_test.db").toString());
        ConversationRepository repo = new ConversationRepository(db);

        SupportShiftAndLockService writerService = new SupportShiftAndLockService();
        writerService.setConversationRepository(repo);

        String assignedConvId = "support_kh1_gmail_com";
        String resolvedConvId = "support_kh2_gmail_com";

        writerService.setShiftStatus("staff1@pulsedesk.vn", "Ha My", "STAFF", "CA_SANG", ShiftStatus.ON_DUTY, true);
        var claimRes = writerService.claimConversation(assignedConvId, "staff1@pulsedesk.vn", "Ha My", "STAFF", "CA_SANG");
        assertTrue(claimRes.success());

        assertTrue(writerService.claimConversation(resolvedConvId, "staff1@pulsedesk.vn", "Ha My", "STAFF", "CA_SANG").success());
        var resolveRes = writerService.resolveConversation(resolvedConvId, "staff1@pulsedesk.vn", "STAFF");
        assertTrue(resolveRes.success());

        writerService.persistLocksSync(List.of(claimRes.lockRecord(), resolveRes.lockRecord()));

        SupportShiftAndLockService restartedService = new SupportShiftAndLockService();
        restartedService.setConversationRepository(repo);
        restartedService.loadPersistedLocksSync();

        var reloadedAssigned = restartedService.getLock(assignedConvId);
        assertNotNull(reloadedAssigned);
        assertEquals(TicketLockState.ASSIGNED, reloadedAssigned.state());
        assertEquals("Ha My", reloadedAssigned.assignedInternalName());
        assertEquals(claimRes.lockRecord().lockVersion(), reloadedAssigned.lockVersion());

        var reloadedResolved = restartedService.getLock(resolvedConvId);
        assertNotNull(reloadedResolved);
        assertEquals(TicketLockState.RESOLVED, reloadedResolved.state());
        assertEquals("staff1@pulsedesk.vn", reloadedResolved.assignedUserId());
        assertEquals(resolveRes.lockRecord().lockVersion(), reloadedResolved.lockVersion());
    }
}
