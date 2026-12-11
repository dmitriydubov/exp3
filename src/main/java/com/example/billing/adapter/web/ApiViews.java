package com.example.billing.adapter.web;

import java.util.List;

/**
 * HTTP request and response payload records.
 */
public final class ApiViews {

    private ApiViews() {
    }

    public record ErrorView(String error, String detail) {
    }

    public record PlanRequest(
            String code,
            String name,
            String tier,
            String cycle,
            String basePrice,
            Long includedUnits,
            String overageUnitPrice
    ) {
    }

    public record PlanView(
            String code,
            String name,
            String tier,
            String cycle,
            String basePrice,
            long includedUnits,
            String overageUnitPrice,
            boolean active
    ) {
    }

    public record AccountRequest(String externalRef, String name) {
    }

    public record AccountView(
            String id,
            String externalRef,
            String name,
            String status,
            String creditBalance,
            String createdAt
    ) {
    }

    public record CreditGrantRequest(
            String idempotencyKey,
            String amount,
            String reason
    ) {
    }

    public record CreditEntryView(
            String id,
            String accountId,
            String type,
            String amount,
            String balanceAfter,
            String referenceId,
            String reason,
            String createdAt,
            boolean replayed
    ) {
    }

    public record SubscriptionRequest(
            String accountId,
            String planCode,
            Integer seats,
            String startDate
    ) {
    }

    public record SubscriptionView(
            String id,
            String accountId,
            String planCode,
            int seats,
            String status,
            String periodStart,
            String periodEnd,
            String createdAt
    ) {
    }

    public record SubscriptionCreatedView(
            SubscriptionView subscription,
            InvoiceView initialInvoice
    ) {
    }

    public record PlanChangeQuoteRequest(
            String targetPlanCode,
            Integer targetSeats,
            String effectiveAt
    ) {
    }

    public record PlanChangeRequest(
            String idempotencyKey,
            String targetPlanCode,
            Integer targetSeats,
            String effectiveAt
    ) {
    }

    public record PlanChangeQuoteView(
            String subscriptionId,
            String fromPlanCode,
            String toPlanCode,
            int fromSeats,
            int toSeats,
            String effectiveDate,
            String periodEnd,
            long totalDays,
            long remainingDays,
            String unusedCredit,
            String proratedCharge,
            String netAmount,
            String creditApplied,
            String creditAdded,
            String amountDue
    ) {
    }

    public record PlanChangeView(
            String id,
            String subscriptionId,
            String idempotencyKey,
            String fromPlanCode,
            String toPlanCode,
            int fromSeats,
            int toSeats,
            String effectiveDate,
            String periodEnd,
            long totalDays,
            long remainingDays,
            String unusedCredit,
            String proratedCharge,
            String netAmount,
            String creditApplied,
            String creditAdded,
            String amountDue,
            String prorationInvoiceId,
            String appliedAt,
            boolean replayed
    ) {
    }

    public record UsageRequest(
            String idempotencyKey,
            String metric,
            Long units,
            String recordedAt
    ) {
    }

    public record UsageView(
            String id,
            String subscriptionId,
            String idempotencyKey,
            String metric,
            long units,
            String recordedAt,
            boolean replayed
    ) {
    }

    public record QuotaView(
            String subscriptionId,
            String periodStart,
            String periodEnd,
            long includedUnits,
            long usedUnits,
            long remainingUnits,
            long overageUnits,
            String estimatedOverage
    ) {
    }

    public record InvoiceLineView(
            String type,
            String description,
            long quantity,
            String unitPrice,
            String amount
    ) {
    }

    public record InvoiceView(
            String id,
            String subscriptionId,
            String accountId,
            String kind,
            String periodStart,
            String periodEnd,
            List<InvoiceLineView> lines,
            String subtotal,
            String creditApplied,
            String total,
            String status,
            String issuedAt,
            String paidAt
    ) {
    }

    public record PeriodCloseView(
            SubscriptionView subscription,
            InvoiceView renewalInvoice,
            InvoiceView overageInvoice
    ) {
    }

    public record AuditEventView(
            String id,
            String entityType,
            String entityId,
            String eventType,
            String payload,
            String occurredAt
    ) {
    }
}
