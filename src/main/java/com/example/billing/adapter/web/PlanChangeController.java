package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.ApiViews.PlanChangeRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeView;
import com.example.billing.application.ApplyPlanChangeCommand;
import com.example.billing.application.PlanChangeResult;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.QuotePlanChangeCommand;
import com.example.billing.domain.PlanChangeQuote;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for quoting, applying, and listing mid-period subscription plan changes.
 */
@RestController
@RequestMapping("/api/subscriptions/{subscriptionId}")
public class PlanChangeController {

    private final PlanChangeService planChanges;

    public PlanChangeController(PlanChangeService planChanges) {
        this.planChanges = planChanges;
    }

    @PostMapping("/plan-change/quote")
    public PlanChangeQuoteView quote(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeQuoteRequest req
    ) {
        QuotePlanChangeCommand cmd = new QuotePlanChangeCommand(
                subscriptionId,
                req.targetPlanCode(),
                req.targetSeats(),
                req.effectiveAt()
        );
        PlanChangeQuote quote = planChanges.quote(cmd);
        return BillingViewMapper.toPlanChangeQuoteView(quote);
    }

    @PostMapping("/plan-change")
    public ResponseEntity<PlanChangeView> apply(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        ApplyPlanChangeCommand cmd = new ApplyPlanChangeCommand(
                subscriptionId,
                req.idempotencyKey(),
                req.targetPlanCode(),
                req.targetSeats(),
                req.effectiveAt()
        );
        PlanChangeResult result = planChanges.apply(cmd);
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .body(BillingViewMapper.toPlanChangeView(result.planChange(), result.replayed()));
    }

    @GetMapping("/plan-changes")
    public List<PlanChangeView> list(@PathVariable("subscriptionId") String subscriptionId) {
        return planChanges.listBySubscription(subscriptionId).stream()
                .map(change -> BillingViewMapper.toPlanChangeView(change, false))
                .toList();
    }
}
