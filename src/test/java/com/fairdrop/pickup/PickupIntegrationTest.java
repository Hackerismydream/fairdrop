package com.fairdrop.pickup;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.auth.*;
import com.fairdrop.common.BizException;
import com.fairdrop.pickup.application.PickupService;
import com.fairdrop.pickup.domain.Pickups.*;
import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.user.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

@org.springframework.test.annotation.DirtiesContext
class PickupIntegrationTest extends IntegrationTestBase {
    @org.springframework.test.context.DynamicPropertySource
    static void syntheticKeys(org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("FAIRDROP_PICKUP_DERIVATION_KEY", () -> testKey(1));
        registry.add("FAIRDROP_PICKUP_INDEX_KEY", () -> testKey(2));
    }

    private static String testKey(int seed) {
        byte[] bytes = new byte[32];
        new Random(seed).nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Autowired JdbcClient db;
    @Autowired PickupService pickup;
    @Autowired UserService users;
    @Autowired TokenStore tokens;
    @LocalServerPort int port;

    private long store(String name) {
        db.sql(
                        "INSERT INTO fd_store(name,x,y,address,open_time,close_time) VALUES"
                                + " (?,0,0,'smoke','08:00','19:00')")
                .param(name)
                .update();
        return db.sql("SELECT id FROM fd_store WHERE name=?")
                .param(name)
                .query(Long.class)
                .single();
    }

    private long drop() {
        String title = "pickup-" + UUID.randomUUID();
        db.sql(
                        """
INSERT INTO fd_drop(title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status)
VALUES (?,'trendy-toy',NOW()-INTERVAL 2 HOUR,NOW()-INTERVAL 1 HOUR,NOW(),10,'DRAWN')
""")
                .param(title)
                .update();
        return db.sql("SELECT id FROM fd_drop WHERE title=?")
                .param(title)
                .query(Long.class)
                .single();
    }

    private String winner(long drop, long owner, int rank) {
        String no = "PK" + UUID.randomUUID().toString().substring(0, 18);
        db.sql(
                        """
INSERT INTO fd_order(order_no,drop_id,user_id,sku_id,source,bucket_key,slot_no,slot_round,bucket_rank,
                     amount_cents,status,expire_at,paid_at)
VALUES (?,?,?,1,'DRAW','sku:1',?,0,?,0,'PAID',NOW()+INTERVAL 1 HOUR,NOW())
""")
                .params(no, drop, owner, rank, rank)
                .update();
        return no;
    }

    @Test
    void concurrentScansReturnTheOriginalReceipt() throws Exception {
        long store = store("pickup smoke " + UUID.randomUUID());
        long other = store("pickup other " + UUID.randomUUID());
        long drop = drop();
        var terminals = new ArrayList<Long>();
        for (int n = 0; n < 4; n++) {
            long terminal = users.findOrCreateByPhone("1999900010" + n).getId();
            pickup.bind(terminal, store);
            terminals.add(terminal);
        }
        int count = 3;
        int returned = 0;
        int retries = 0;
        int firstReplies = 0;
        Set<String> codes = new HashSet<>();
        Set<String> originals = new HashSet<>();
        var pool = Executors.newFixedThreadPool(terminals.size());
        UUID previousKey = null;
        try {
            for (int i = 1; i <= count; i++) {
                long owner = 60000 + i;
                String no = winner(drop, owner, i);
                CyclicBarrier issueStart = new CyclicBarrier(2);
                Callable<Ticket> claim =
                        () -> {
                            issueStart.await(10, TimeUnit.SECONDS);
                            return pickup.issue(owner, no, store);
                        };
                var first = pool.submit(claim);
                var second = pool.submit(claim);
                var ticket = first.get(15, TimeUnit.SECONDS);
                assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo(ticket);
                assertThat(pickup.issue(owner, no, store)).isEqualTo(ticket);
                assertThatThrownBy(() -> pickup.current(owner + 1, no))
                        .isInstanceOf(BizException.class);
                assertThatThrownBy(() -> pickup.issue(owner, no, other))
                        .isInstanceOf(BizException.class);
                UUID code = UUID.fromString(ticket.code());
                var row =
                        db.sql("SELECT * FROM fd_pickup_ticket WHERE order_no=?")
                                .param(no)
                                .query()
                                .singleRow();
                assertThat(row.values().stream().anyMatch(value -> code.toString().equals(value)))
                        .isFalse();
                assertThat(row.get("code_hash").toString().length()).isEqualTo(64);
                assertThat(pickup.current(owner, no).orElseThrow()).isEqualTo(ticket);
                codes.add(ticket.code());
                UUID key = UUID.randomUUID();
                if (previousKey != null) {
                    UUID reused = previousKey;
                    assertThatThrownBy(() -> pickup.scan(terminals.get(0), code, reused))
                            .isInstanceOf(BizException.class)
                            .hasMessageContaining("其他订单");
                }
                previousKey = key;
                CyclicBarrier ready = new CyclicBarrier(terminals.size());
                List<Future<ScanResult>> futures = new ArrayList<>();
                for (long terminal : terminals) {
                    futures.add(
                            pool.submit(
                                    () -> {
                                        ready.await(10, TimeUnit.SECONDS);
                                        return pickup.scan(terminal, code, key);
                                    }));
                }
                Set<Receipt> observed = new HashSet<>();
                int firstCount = 0;
                for (var f : futures) {
                    var response = f.get(20, TimeUnit.SECONDS);
                    if (response.firstRedemption()) firstCount++;
                    observed.add(response.receipt());
                    returned++;
                }
                assertThat(firstCount).isOne();
                firstReplies += firstCount;
                assertThat(observed).hasSize(1);
                Receipt original = observed.iterator().next();
                assertThat(original.orderNo()).isEqualTo(no);
                assertThat(terminals).contains(original.terminalId());
                assertThat(original.storeId()).isEqualTo(store);
                assertThat(original.redeemedAt()).isNotNull();
                assertThat(pickup.scan(terminals.get(0), code, key))
                        .isEqualTo(new ScanResult(false, original));
                retries++;
                originals.add(no);
                assertThat(pickup.current(owner, no).orElseThrow().code()).isNull();
                pickup.bind(terminals.get(0), other);
                assertThatThrownBy(() -> pickup.scan(terminals.get(0), code, key))
                        .isInstanceOf(BizException.class);
                pickup.bind(terminals.get(0), store);
            }
        } finally {
            pool.shutdownNow();
        }
        var receipts =
                db.sql("SELECT order_no FROM fd_pickup_receipt WHERE store_id=?")
                        .param(store)
                        .query(String.class)
                        .list();
        assertThat(receipts).containsExactlyInAnyOrderElementsOf(originals);
        assertThat(codes).hasSize(count);
        int duplicates = receipts.size() - new HashSet<>(receipts).size();
        System.out.printf(
                "pickup smoke terminals=%d codes=%d concurrentReplies=%d sameKeyRetries=%d"
                        + " committed=%d duplicateRedemptions=%d firstHandover=%d%n",
                terminals.size(),
                codes.size(),
                returned,
                retries,
                receipts.size(),
                duplicates,
                firstReplies);

        if (Boolean.getBoolean("pickup.browser")) browser(store, terminals.get(0), drop);
    }

    private void browser(long store, long terminal, long drop) throws Exception {
        var admin = users.findOrCreateByPhone("19999000999");
        db.sql("UPDATE fd_user SET role='ADMIN' WHERE id=?").param(admin.getId()).update();
        long owner = 60100;
        String no = winner(drop, owner, 100);
        var ticket = pickup.issue(owner, no, store);
        var p =
                new ProcessBuilder("npm", "run", "e2e", "--", "e2e/pickup.spec.ts")
                        .directory(Path.of("web").toFile())
                        .redirectErrorStream(true);
        p.environment().put("FAIRDROP_API", "http://127.0.0.1:" + port);
        p.environment()
                .put(
                        "PICKUP_ADMIN",
                        tokens.issue(new LoginUser(admin.getId(), "smoke admin", UserRole.ADMIN)));
        p.environment()
                .put(
                        "PICKUP_TERMINAL",
                        tokens.issue(new LoginUser(terminal, "smoke terminal", UserRole.USER)));
        p.environment().put("PICKUP_CODE", ticket.code());
        p.environment().put("PICKUP_ORDER", no);
        p.environment().put("PICKUP_TERMINAL_ID", Long.toString(terminal));
        p.environment().put("PICKUP_STORE", storesName(store));
        var process = p.start();
        try (var output = process.inputReader()) {
            output.lines()
                    .map(line -> line.replace(ticket.code(), "[redacted]"))
                    .forEach(System.out::println);
        }
        assertThat(process.waitFor()).isZero();
    }

    private String storesName(long store) {
        return db.sql("SELECT name FROM fd_store WHERE id=?")
                .param(store)
                .query(String.class)
                .single();
    }

    @Autowired org.springframework.context.ApplicationContext parent;

    @org.springframework.boot.test.context.TestConfiguration
    @org.springframework.transaction.annotation.EnableTransactionManagement
    static class ReplicaTransactions {}

    @Test
    void newlyStartedNodeCanRecoverAndRedeemAnExistingTicket() {
        long store = store("restart " + UUID.randomUUID());
        String no = winner(drop(), 62000, 1);
        long terminal = users.findOrCreateByPhone("19999000998").getId();
        pickup.bind(terminal, store);
        var issued = pickup.issue(62000, no, store);
        var key = UUID.randomUUID();
        var code = UUID.fromString(issued.code());
        Receipt original;
        try (var replica =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            replica.setParent(parent);
            replica.register(ReplicaTransactions.class);
            replica.scan("com.fairdrop.pickup.application", "com.fairdrop.pickup.infrastructure");
            replica.refresh();
            var nextNode = replica.getBean(PickupService.class);
            assertThat(nextNode).isNotSameAs(pickup);
            assertThat(nextNode.current(62000, no).orElseThrow()).isEqualTo(issued);
            var first = nextNode.scan(terminal, code, key);
            assertThat(first.firstRedemption()).isTrue();
            original = first.receipt();
        }
        assertThat(pickup.scan(terminal, code, key)).isEqualTo(new ScanResult(false, original));
    }

    @Test
    void paidFcfsAndUnpaidWinnerCannotClaim() {
        long id = drop();
        long store = store("eligibility " + UUID.randomUUID());
        String no = winner(id, 61000, 1);
        db.sql("UPDATE fd_order SET paid_at=NULL,status='PENDING_PAYMENT' WHERE order_no=?")
                .param(no)
                .update();
        assertThatThrownBy(() -> pickup.issue(61000, no, store)).isInstanceOf(BizException.class);
        db.sql(
                        """
UPDATE fd_order SET paid_at=NOW(),status='PAID',source='FCFS',bucket_key=NULL,
                    slot_no=NULL,slot_round=NULL,bucket_rank=NULL WHERE order_no=?
""")
                .param(no)
                .update();
        assertThatThrownBy(() -> pickup.issue(61000, no, store)).isInstanceOf(BizException.class);
        assertThat(
                        db.sql("SELECT COUNT(*) FROM fd_pickup_ticket WHERE order_no=?")
                                .param(no)
                                .query(Integer.class)
                                .single())
                .isZero();
    }

    @Test
    void privateRoutesRequireTheCorrectIdentity() throws Exception {
        String token = tokens.issue(new LoginUser(99100, "smoke user", UserRole.USER));
        mvc.perform(get("/api/orders/test/pickup")).andExpect(status().isUnauthorized());
        mvc.perform(bearer(get("/api/admin/pickup/receipts"), token))
                .andExpect(status().isForbidden());
        mvc.perform(
                        bearer(post("/api/pickup/scan"), token)
                                .contentType("application/json")
                                .content(
                                        "{\"code\":\""
                                                + UUID.randomUUID()
                                                + "\",\"requestKey\":\""
                                                + UUID.randomUUID()
                                                + "\"}"))
                .andExpect(status().isForbidden());
    }
}
