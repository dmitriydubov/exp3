package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Money;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End-to-end HTTP, relational SQL, and concurrency integration tests for account credits
 * and mid-period plan/seat changes with proration.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditsAndPlanChangeIntegrationTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    private int port;

    @Test
    void fullCreditsAutoApplyVoidAndMidPeriodPlanChangeLifecycle() throws Exception {
        String sfx = randomSuffix();
        String starterCode = "STARTER_" + sfx;
        String entCode = "ENT_" + sfx;
        String annualCode = "ANN_" + sfx;

        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + starterCode + "\",\"name\":\"Starter\",\"tier\":\"STARTER\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"30.00\",\"includedUnits\":100,\"overageUnitPrice\":\"0.20\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + entCode + "\",\"name\":\"Enterprise\",\"tier\":\"ENTERPRISE\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"50.00\",\"includedUnits\":500,\"overageUnitPrice\":\"0.10\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + annualCode + "\",\"name\":\"Annual\",\"tier\":\"GROWTH\","
                        + "\"cycle\":\"ANNUAL\",\"basePrice\":\"300.00\",\"includedUnits\":1000,\"overageUnitPrice\":\"0.10\"}").status());

        // Account creation and status transitions expose creditBalance
        Reply accCreated = post("/api/accounts", "{\"externalRef\":\"org-cr-" + sfx + "\",\"name\":\"Credit Corp\"}");
        assertEquals(201, accCreated.status());
        assertEquals("0.00", accCreated.json().get("creditBalance").asString());
        String accountId = accCreated.json().get("id").asString();

        assertEquals("0.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());
        assertEquals("0.00", post("/api/accounts/" + accountId + "/suspend", "").json().get("creditBalance").asString());
        assertEquals("0.00", post("/api/accounts/" + accountId + "/activate", "").json().get("creditBalance").asString());

        // Manual credit grant validation, idempotency, conflict, and suspended behavior
        Reply badGrant = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"g-1\",\"amount\":\"0.00\",\"reason\":\"\"}");
        assertEquals(400, badGrant.status());
        assertEquals("VALIDATION", badGrant.json().get("error").asString());
        assertEquals("amount", badGrant.json().get("detail").asString());

        Reply grant1 = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"grant-1\",\"amount\":\"80.00\",\"reason\":\"  SLA compensation  \"}");
        assertEquals(201, grant1.status());
        assertEquals("GRANT", grant1.json().get("type").asString());
        assertEquals("80.00", grant1.json().get("amount").asString());
        assertEquals("80.00", grant1.json().get("balanceAfter").asString());
        assertTrue(grant1.json().get("referenceId").isNull());
        assertEquals("SLA compensation", grant1.json().get("reason").asString());
        assertFalse(grant1.json().get("replayed").asBoolean());

        Reply grant1Replay = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"grant-1\",\"amount\":\"80\",\"reason\":\"SLA compensation\"}");
        assertEquals(200, grant1Replay.status());
        assertTrue(grant1Replay.json().get("replayed").asBoolean());
        assertEquals(grant1.json().get("id").asString(), grant1Replay.json().get("id").asString());

        Reply grant1Conflict = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"grant-1\",\"amount\":\"90.00\",\"reason\":\"SLA compensation\"}");
        assertEquals(409, grant1Conflict.status());
        assertEquals("IDEMPOTENCY_CONFLICT", grant1Conflict.json().get("error").asString());
        assertEquals("grant-1", grant1Conflict.json().get("detail").asString());

        // Subscription initial invoice (2 * 30.00 = 60.00) auto-paid from 80.00 balance -> 20.00 left
        Reply subRes = post("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + starterCode + "\",\"seats\":2,\"startDate\":\"2025-03-01\"}");
        assertEquals(201, subRes.status());
        String subId = subRes.json().get("subscription").get("id").asString();
        JsonNode initInv = subRes.json().get("initialInvoice");
        assertEquals("60.00", initInv.get("subtotal").asString());
        assertEquals("60.00", initInv.get("creditApplied").asString());
        assertEquals("0.00", initInv.get("total").asString());
        assertEquals("PAID", initInv.get("status").asString());
        assertEquals(initInv.get("issuedAt").asString(), initInv.get("paidAt").asString());
        assertEquals("20.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Dry-run quote: STARTER(2) -> ENT(4) on 2025-03-17 (15/31 days)
        Reply quote = post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + entCode.toLowerCase() + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-03-17T10:00:00Z\"}");
        assertEquals(200, quote.status());
        assertEquals(subId, quote.json().get("subscriptionId").asString());
        assertEquals(starterCode, quote.json().get("fromPlanCode").asString());
        assertEquals(entCode, quote.json().get("toPlanCode").asString());
        assertEquals(2, quote.json().get("fromSeats").asInt());
        assertEquals(4, quote.json().get("toSeats").asInt());
        assertEquals("2025-03-17", quote.json().get("effectiveDate").asString());
        assertEquals("2025-04-01", quote.json().get("periodEnd").asString());
        assertEquals(31L, quote.json().get("totalDays").asLong());
        assertEquals(15L, quote.json().get("remainingDays").asLong());
        assertEquals("29.03", quote.json().get("unusedCredit").asString());
        assertEquals("96.77", quote.json().get("proratedCharge").asString());
        assertEquals("67.74", quote.json().get("netAmount").asString());
        assertEquals("20.00", quote.json().get("creditApplied").asString());
        assertEquals("0.00", quote.json().get("creditAdded").asString());
        assertEquals("47.74", quote.json().get("amountDue").asString());

        // Cycle mismatch rejected with 422 CYCLE_CHANGE_NOT_SUPPORTED
        Reply cycleErr = post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + annualCode + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-03-17T10:00:00Z\"}");
        assertEquals(422, cycleErr.status());
        assertEquals("CYCLE_CHANGE_NOT_SUPPORTED", cycleErr.json().get("error").asString());
        assertEquals("MONTHLY->ANNUAL", cycleErr.json().get("detail").asString());

        // Apply upgrade -> 201, creates OPEN PRORATION invoice with 20.00 credit applied (47.74 due)
        Reply upgrade = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-up\",\"targetPlanCode\":\"" + entCode + "\",\"targetSeats\":4,\"effectiveAt\":\"2025-03-17T10:00:00Z\"}");
        assertEquals(201, upgrade.status());
        assertFalse(upgrade.json().get("replayed").asBoolean());
        String prorationInvId = upgrade.json().get("prorationInvoiceId").asString();
        assertNotNull(prorationInvId);
        assertEquals("0.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Replay upgrade -> 200 with replayed: true (omitting effectiveAt)
        Reply upgradeReplay = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-up\",\"targetPlanCode\":\"" + entCode + "\",\"targetSeats\":4}");
        assertEquals(200, upgradeReplay.status());
        assertTrue(upgradeReplay.json().get("replayed").asBoolean());
        assertEquals(upgrade.json().get("id").asString(), upgradeReplay.json().get("id").asString());

        // Verify PRORATION invoice details
        Reply prorInv = get("/api/invoices/" + prorationInvId);
        assertEquals(200, prorInv.status());
        assertEquals("PRORATION", prorInv.json().get("kind").asString());
        assertEquals("2025-03-17", prorInv.json().get("periodStart").asString());
        assertEquals("2025-04-01", prorInv.json().get("periodEnd").asString());
        assertEquals("67.74", prorInv.json().get("subtotal").asString());
        assertEquals("20.00", prorInv.json().get("creditApplied").asString());
        assertEquals("47.74", prorInv.json().get("total").asString());
        assertEquals("OPEN", prorInv.json().get("status").asString());
        assertTrue(prorInv.json().get("paidAt").isNull());
        assertEquals("PRORATION_CREDIT", prorInv.json().get("lines").get(0).get("type").asString());
        assertEquals("Unused time on plan " + starterCode, prorInv.json().get("lines").get(0).get("description").asString());
        assertEquals("-29.03", prorInv.json().get("lines").get(0).get("amount").asString());
        assertEquals("PRORATION_CHARGE", prorInv.json().get("lines").get(1).get("type").asString());
        assertEquals("Remaining time on plan " + entCode, prorInv.json().get("lines").get(1).get("description").asString());
        assertEquals("96.77", prorInv.json().get("lines").get(1).get("amount").asString());

        // Another plan change blocked while PRORATION invoice is OPEN
        Reply blocked = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-down\",\"targetPlanCode\":\"" + starterCode + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-03-22T10:00:00Z\"}");
        assertEquals(422, blocked.status());
        assertEquals("UNPAID_INVOICE_EXISTS", blocked.json().get("error").asString());
        assertEquals(prorationInvId, blocked.json().get("detail").asString());

        // Voiding the OPEN proration invoice restores 20.00 to creditBalance AND unblocks downgrade!
        Reply voided = post("/api/invoices/" + prorationInvId + "/void", "");
        assertEquals(200, voided.status());
        assertEquals("VOID", voided.json().get("status").asString());
        assertEquals("20.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Downgrade: ENT(4 * 50 = 200) -> STARTER(1 * 30 = 30) on 2025-03-22 (10/31 days) -> earns 54.84 credit
        Reply downgrade = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"chg-down\",\"targetPlanCode\":\"" + starterCode + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-03-22T10:00:00Z\"}");
        assertEquals(201, downgrade.status());
        assertTrue(downgrade.json().get("prorationInvoiceId").isNull());
        assertEquals("-54.84", downgrade.json().get("netAmount").asString());
        assertEquals("54.84", downgrade.json().get("creditAdded").asString());
        assertEquals("0.00", downgrade.json().get("amountDue").asString());
        // Balance = 20.00 (restored) + 54.84 (earned) = 74.84
        assertEquals("74.84", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Usage and quota reflect new plan STARTER(1 seat -> 100 included units)
        assertEquals(201, post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u-1\",\"metric\":\"API\",\"units\":150,\"recordedAt\":\"2025-03-25T10:00:00Z\"}").status());
        Reply quota = get("/api/subscriptions/" + subId + "/quota");
        assertEquals(100L, quota.json().get("includedUnits").asLong());
        assertEquals(50L, quota.json().get("overageUnits").asLong());
        assertEquals("10.00", quota.json().get("estimatedOverage").asString());

        // Close period: OVERAGE (10.00 -> PAID) then RECURRING (30.00 -> PAID), leaving 34.84
        Reply closed = post("/api/subscriptions/" + subId + "/close-period", "");
        assertEquals(200, closed.status());
        assertEquals("PAID", closed.json().get("overageInvoice").get("status").asString());
        assertEquals("10.00", closed.json().get("overageInvoice").get("creditApplied").asString());
        assertEquals("0.00", closed.json().get("overageInvoice").get("total").asString());
        assertEquals("PAID", closed.json().get("renewalInvoice").get("status").asString());
        assertEquals("30.00", closed.json().get("renewalInvoice").get("creditApplied").asString());
        assertEquals("0.00", closed.json().get("renewalInvoice").get("total").asString());
        assertEquals("34.84", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Verify full credit ledger order with all 4 entry types and replayed: false
        Reply creditHistory = get("/api/accounts/" + accountId + "/credits");
        assertEquals(200, creditHistory.status());
        assertEquals(7, creditHistory.json().size());
        assertEquals("GRANT", creditHistory.json().get(0).get("type").asString());
        assertEquals("80.00", creditHistory.json().get(0).get("balanceAfter").asString());
        assertEquals("INVOICE_APPLIED", creditHistory.json().get(1).get("type").asString());
        assertEquals("20.00", creditHistory.json().get(1).get("balanceAfter").asString());
        assertEquals("INVOICE_APPLIED", creditHistory.json().get(2).get("type").asString());
        assertEquals("0.00", creditHistory.json().get(2).get("balanceAfter").asString());
        assertEquals("INVOICE_VOID_RESTORED", creditHistory.json().get(3).get("type").asString());
        assertEquals("20.00", creditHistory.json().get(3).get("balanceAfter").asString());
        assertEquals("PLAN_CHANGE_CREDIT", creditHistory.json().get(4).get("type").asString());
        assertEquals("74.84", creditHistory.json().get(4).get("balanceAfter").asString());
        assertEquals("INVOICE_APPLIED", creditHistory.json().get(5).get("type").asString());
        assertEquals("64.84", creditHistory.json().get(5).get("balanceAfter").asString());
        assertEquals("INVOICE_APPLIED", creditHistory.json().get(6).get("type").asString());
        assertEquals("34.84", creditHistory.json().get(6).get("balanceAfter").asString());
        for (int i = 0; i < creditHistory.json().size(); i++) {
            assertFalse(creditHistory.json().get(i).get("replayed").asBoolean());
        }

        // Verify plan-changes history
        Reply changes = get("/api/subscriptions/" + subId + "/plan-changes");
        assertEquals(200, changes.status());
        assertEquals(2, changes.json().size());
        assertEquals("chg-up", changes.json().get(0).get("idempotencyKey").asString());
        assertEquals("chg-down", changes.json().get(1).get("idempotencyKey").asString());
        assertFalse(changes.json().get(0).get("replayed").asBoolean());
        assertFalse(changes.json().get(1).get("replayed").asBoolean());

        // Verify audit events for account and subscription
        Reply accAudits = get("/api/audit-events?entityType=ACCOUNT&entityId=" + accountId);
        List<String> accEvents = new ArrayList<>();
        accAudits.json().forEach(n -> accEvents.add(n.get("eventType").asString()));
        assertTrue(accEvents.contains("CREDITS_GRANTED"));
        assertTrue(accEvents.contains("CREDITS_APPLIED"));
        assertTrue(accEvents.contains("CREDITS_RESTORED"));
        assertTrue(accEvents.contains("CREDITS_EARNED"));

        Reply subAudits = get("/api/audit-events?entityType=SUBSCRIPTION&entityId=" + subId);
        List<String> subEvents = new ArrayList<>();
        subAudits.json().forEach(n -> subEvents.add(n.get("eventType").asString()));
        assertEquals(List.of("SUBSCRIPTION_CREATED", "SUBSCRIPTION_PLAN_CHANGED", "SUBSCRIPTION_PLAN_CHANGED", "PERIOD_CLOSED"), subEvents);
    }

    @Test
    void concurrentIdempotentGrantsVoidsAndPlanChangesMaintainStrictConsistency() throws Exception {
        String sfx = randomSuffix();
        String p1 = "CONC_A_" + sfx;
        String p2 = "CONC_B_" + sfx;
        String p3 = "CONC_C_" + sfx;

        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + p1 + "\",\"name\":\"A\",\"tier\":\"STARTER\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"31.00\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + p2 + "\",\"name\":\"B\",\"tier\":\"GROWTH\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"62.00\",\"includedUnits\":500,\"overageUnitPrice\":\"0.10\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + p3 + "\",\"name\":\"C\",\"tier\":\"ENTERPRISE\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"93.00\",\"includedUnits\":1000,\"overageUnitPrice\":\"0.10\"}").status());

        String accountId = post("/api/accounts",
                "{\"externalRef\":\"org-conc-" + sfx + "\",\"name\":\"Conc Corp\"}").json().get("id").asString();

        // 1. 8 parallel identical idempotent credit grants -> exactly 1 CREATED, 7 OK replayed, balance = 20.00
        List<Reply> grantReplies = runConcurrently(8, i -> post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"same-grant\",\"amount\":\"20.00\",\"reason\":\"Concurrent grant\"}"));
        long createdGrants = grantReplies.stream().filter(r -> r.status() == 201 && !r.json().get("replayed").asBoolean()).count();
        long replayedGrants = grantReplies.stream().filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count();
        assertEquals(1L, createdGrants);
        assertEquals(7L, replayedGrants);
        assertEquals("20.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Create subscription (cost 31.00): 20.00 credit applied -> OPEN invoice with 11.00 total, 0.00 balance
        Reply subRes = post("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + p1 + "\",\"seats\":1,\"startDate\":\"2027-03-01\"}");
        assertEquals(201, subRes.status());
        String subId = subRes.json().get("subscription").get("id").asString();
        String initInvId = subRes.json().get("initialInvoice").get("id").asString();
        assertEquals("0.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // 2. 8 parallel void requests on the SAME OPEN invoice -> exactly 1 succeeds, credit restored ONCE (20.00)
        List<Reply> voidReplies = runConcurrently(8, i -> post("/api/invoices/" + initInvId + "/void", ""));
        long voidOk = voidReplies.stream().filter(r -> r.status() == 200).count();
        long voidNotOpen = voidReplies.stream()
                .filter(r -> r.status() == 422 && "INVOICE_NOT_OPEN".equals(r.json().get("error").asString()))
                .count();
        assertEquals(1L, voidOk);
        assertEquals(7L, voidNotOpen);
        assertEquals("20.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // 3. 8 parallel identical idempotent plan changes -> exactly 1 CREATED, 7 OK replayed, invoice created once
        // p1(31.00) -> p2(62.00) on 2027-03-17 (15/31): unused=15.00, charge=30.00, net=15.00 -> covered by 20.00 -> PAID, 5.00 left
        List<Reply> sameChangeReplies = runConcurrently(8, i -> post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"same-chg\",\"targetPlanCode\":\"" + p2 + "\",\"targetSeats\":1,\"effectiveAt\":\"2027-03-17T10:00:00Z\"}"));
        long changeCreated = sameChangeReplies.stream().filter(r -> r.status() == 201 && !r.json().get("replayed").asBoolean()).count();
        long changeReplayed = sameChangeReplies.stream().filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count();
        assertEquals(1L, changeCreated);
        assertEquals(7L, changeReplayed);
        assertEquals("5.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());
        assertEquals(1, get("/api/subscriptions/" + subId + "/plan-changes").json().size());

        // 4. 8 parallel COMPETING plan changes with DISTINCT idempotency keys targeting p3 (net = 15.00 > 5.00 -> OPEN invoice!)
        // Only ONE can win; all others must fail cleanly (NO_EFFECTIVE_CHANGE or UNPAID_INVOICE_EXISTS), balance must stay 0.00 (>= 0)
        List<Reply> competingChanges = runConcurrently(8, i -> post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"comp-" + i + "\",\"targetPlanCode\":\"" + p3 + "\",\"targetSeats\":1,\"effectiveAt\":\"2027-03-17T12:00:00Z\"}"));
        long competingWins = competingChanges.stream().filter(r -> r.status() == 201).count();
        long competingRefusals = competingChanges.stream().filter(r -> r.status() == 422 || r.status() == 409).count();
        assertEquals(1L, competingWins);
        assertEquals(7L, competingRefusals);

        // Verify complete ledger reconciliation and non-negative balance
        Money finalBalance = Money.parse(get("/api/accounts/" + accountId).json().get("creditBalance").asString());
        assertFalse(finalBalance.isNegative());
        assertEquals("0.00", finalBalance.toString());

        JsonNode ledger = get("/api/accounts/" + accountId + "/credits").json();
        Money running = Money.ZERO;
        for (int i = 0; i < ledger.size(); i++) {
            JsonNode entry = ledger.get(i);
            String type = entry.get("type").asString();
            Money amt = Money.parse(entry.get("amount").asString());
            Money after = Money.parse(entry.get("balanceAfter").asString());
            if ("INVOICE_APPLIED".equals(type)) {
                running = running.subtract(amt);
            } else {
                running = running.add(amt);
            }
            assertFalse(running.isNegative());
            assertEquals(running, after);
        }
        assertEquals(finalBalance, running);
        assertEquals(2, get("/api/subscriptions/" + subId + "/plan-changes").json().size());
    }

    @Test
    void parallelCreditDeductionsAcrossMultipleGrantsNeverGoNegative() throws Exception {
        String sfx = randomSuffix();
        String planCode = "PAR_" + sfx;
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + planCode + "\",\"name\":\"Par\",\"tier\":\"GROWTH\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"30.00\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}").status());

        String accountId = post("/api/accounts",
                "{\"externalRef\":\"org-par-" + sfx + "\",\"name\":\"Parallel Corp\"}").json().get("id").asString();

        // 10 distinct concurrent grants of 10.00 each -> exact sum 100.00
        List<Reply> grants = runConcurrently(10, i -> post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"par-g-" + i + "\",\"amount\":\"10.00\",\"reason\":\"Grant " + i + "\"}"));
        assertEquals(10L, grants.stream().filter(r -> r.status() == 201).count());
        assertEquals("100.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // 6 concurrent subscription creation attempts on the same account: only 1 succeeds, 5 fail with 409 ACTIVE_SUBSCRIPTION_EXISTS
        List<Reply> subAttempts = runConcurrently(6, i -> post("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + planCode + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}"));
        assertEquals(1L, subAttempts.stream().filter(r -> r.status() == 201).count());
        assertEquals(5L, subAttempts.stream()
                .filter(r -> r.status() == 409 && "ACTIVE_SUBSCRIPTION_EXISTS".equals(r.json().get("error").asString()))
                .count());
        // Exactly 60.00 deducted once -> 40.00 remaining
        assertEquals("40.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());
    }

    @Test
    void verifiesEffectiveAtEdgeCasesAutoPaidProrationZeroNetAndConcurrentCloseOrPause() throws Exception {
        String sfx = randomSuffix();
        String baseCode = "BASE_" + sfx;
        String doubleCode = "DBL_" + sfx;
        String highCode = "HIGH_" + sfx;

        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + baseCode + "\",\"name\":\"Base\",\"tier\":\"STARTER\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"31.00\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + doubleCode + "\",\"name\":\"Double\",\"tier\":\"GROWTH\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"62.00\",\"includedUnits\":200,\"overageUnitPrice\":\"0.10\"}").status());
        assertEquals(201, post("/api/plans",
                "{\"code\":\"" + highCode + "\",\"name\":\"High\",\"tier\":\"ENTERPRISE\","
                        + "\"cycle\":\"MONTHLY\",\"basePrice\":\"93.00\",\"includedUnits\":500,\"overageUnitPrice\":\"0.10\"}").status());

        // 404 checks for credit history and plan-change history
        assertEquals(404, get("/api/accounts/missing-acc-" + sfx + "/credits").status());
        assertEquals(404, get("/api/subscriptions/missing-sub-" + sfx + "/plan-changes").status());

        String accountId = post("/api/accounts",
                "{\"externalRef\":\"org-edge-" + sfx + "\",\"name\":\"Edge Corp\"}").json().get("id").asString();
        assertEquals(201, post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"g-edge\",\"amount\":\"200.00\",\"reason\":\"Prepaid\"}").status());

        // Suspended account rejects new grant (422) but replays existing grant (200)
        assertEquals(200, post("/api/accounts/" + accountId + "/suspend", "").status());
        Reply suspendedGrant = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"g-new\",\"amount\":\"10.00\",\"reason\":\"Blocked\"}");
        assertEquals(422, suspendedGrant.status());
        assertEquals("ACCOUNT_SUSPENDED", suspendedGrant.json().get("error").asString());
        assertEquals(accountId, suspendedGrant.json().get("detail").asString());
        Reply suspendedReplay = post("/api/accounts/" + accountId + "/credits",
                "{\"idempotencyKey\":\"g-edge\",\"amount\":\"200.00\",\"reason\":\"Prepaid\"}");
        assertEquals(200, suspendedReplay.status());
        assertTrue(suspendedReplay.json().get("replayed").asBoolean());
        assertEquals(200, post("/api/accounts/" + accountId + "/activate", "").status());

        // Create subscription (2 * 31.00 = 62.00 -> auto-PAID, 138.00 left)
        String subId = post("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + baseCode + "\",\"seats\":2,\"startDate\":\"2025-03-01\"}")
                .json().get("subscription").get("id").asString();

        // Blank effectiveAt -> 400 VALIDATION detail=effectiveAt; explicit null effectiveAt -> uses clock.instant() -> 422 CHANGE_OUTSIDE_PERIOD
        Reply blankEff = post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + highCode + "\",\"targetSeats\":2,\"effectiveAt\":\"\"}");
        assertEquals(400, blankEff.status());
        assertEquals("VALIDATION", blankEff.json().get("error").asString());
        assertEquals("effectiveAt", blankEff.json().get("detail").asString());

        Reply nullEff = post("/api/subscriptions/" + subId + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + highCode + "\",\"targetSeats\":2,\"effectiveAt\":null}");
        assertEquals(422, nullEff.status());
        assertEquals("CHANGE_OUTSIDE_PERIOD", nullEff.json().get("error").asString());

        // Zero-net change: baseCode (2 * 31 = 62) -> doubleCode (1 * 62 = 62)
        Reply zeroNet = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"z-1\",\"targetPlanCode\":\"" + doubleCode + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-03-10T08:00:00Z\"}");
        assertEquals(201, zeroNet.status());
        assertTrue(zeroNet.json().get("prorationInvoiceId").isNull());
        assertEquals("0.00", zeroNet.json().get("netAmount").asString());
        assertEquals("0.00", zeroNet.json().get("creditApplied").asString());
        assertEquals("0.00", zeroNet.json().get("creditAdded").asString());
        assertEquals("0.00", zeroNet.json().get("amountDue").asString());
        assertEquals("138.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Fully credit-covered upgrade: doubleCode (1 * 62 = 62) -> highCode (1 * 93 = 93) on 2025-03-17 (15/31)
        // unused = 30.00, charge = 45.00, net = 15.00 -> fully covered by 138.00 -> PAID with paidAt == effectiveAt
        String effAt = "2025-03-17T10:00:00Z";
        Reply fullPaidChange = post("/api/subscriptions/" + subId + "/plan-change",
                "{\"idempotencyKey\":\"up-paid\",\"targetPlanCode\":\"" + highCode + "\",\"targetSeats\":1,\"effectiveAt\":\"" + effAt + "\"}");
        assertEquals(201, fullPaidChange.status());
        assertEquals("15.00", fullPaidChange.json().get("creditApplied").asString());
        assertEquals("0.00", fullPaidChange.json().get("amountDue").asString());
        String paidProrId = fullPaidChange.json().get("prorationInvoiceId").asString();
        Reply paidPror = get("/api/invoices/" + paidProrId);
        assertEquals("PAID", paidPror.json().get("status").asString());
        assertEquals(effAt, paidPror.json().get("issuedAt").asString());
        assertEquals(effAt, paidPror.json().get("paidAt").asString());
        assertEquals("123.00", get("/api/accounts/" + accountId).json().get("creditBalance").asString());

        // Race: concurrent plan-change vs close-period on the SAME subscription -> both stay consistent, no negative balance
        List<Reply> race = runConcurrently(2, i -> i == 0
                ? post("/api/subscriptions/" + subId + "/plan-change",
                        "{\"idempotencyKey\":\"race-chg\",\"targetPlanCode\":\"" + baseCode + "\",\"targetSeats\":1,\"effectiveAt\":\"2025-03-20T10:00:00Z\"}")
                : post("/api/subscriptions/" + subId + "/close-period", ""));
        // close-period ALWAYS succeeds (either before or after plan-change); plan-change either succeeds (201) or fails cleanly (422 CHANGE_OUTSIDE_PERIOD / 409)
        Reply chgReply = race.get(0);
        Reply closeReply = race.get(1);
        assertEquals(200, closeReply.status());
        assertTrue(chgReply.status() == 201 || chgReply.status() == 422 || chgReply.status() == 409);

        // Verify ledger consistency and non-negative balance after the race
        Money finalBal = Money.parse(get("/api/accounts/" + accountId).json().get("creditBalance").asString());
        assertFalse(finalBal.isNegative());
        JsonNode ledger = get("/api/accounts/" + accountId + "/credits").json();
        Money running = Money.ZERO;
        for (int i = 0; i < ledger.size(); i++) {
            JsonNode e = ledger.get(i);
            Money amt = Money.parse(e.get("amount").asString());
            running = "INVOICE_APPLIED".equals(e.get("type").asString()) ? running.subtract(amt) : running.add(amt);
            assertEquals(running, Money.parse(e.get("balanceAfter").asString()));
        }
        assertEquals(finalBal, running);
    }

    private List<Reply> runConcurrently(int threads, IntAction action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Reply>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                Callable<Reply> task = () -> {
                    ready.countDown();
                    go.await();
                    return action.run(idx);
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            go.countDown();
            List<Reply> replies = new ArrayList<>(threads);
            for (Future<Reply> f : futures) {
                replies.add(f.get());
            }
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    private static String randomSuffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private Reply get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    private Reply post(String path, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    @FunctionalInterface
    private interface IntAction {
        Reply run(int index) throws Exception;
    }

    private record Reply(int status, JsonNode json) {
    }
}
