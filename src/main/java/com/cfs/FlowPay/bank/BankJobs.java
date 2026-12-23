package com.cfs.FlowPay.bank;


import com.cfs.FlowPay.payment.Payment;
import com.cfs.FlowPay.payment.PaymentRepository;
import com.cfs.FlowPay.payment.PaymentService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@ConditionalOnProperty(name="app.jobs-enabled",havingValue = "true")
public class BankJobs {

    private final PaymentRepository repo;
    private final PaymentService service;

    public BankJobs(PaymentRepository repo, PaymentService service) {
        this.repo = repo;
        this.service = service;
    }

    @Scheduled(fixedDelay = 2000)
    public void completeDelayed()
    {
        for (Payment p : repo.findTop50ByStatusAndScenarioAndResolveAtBeforeOrderByCreatedAtAsc(
                "PENDING", "DELAYED_SUCCESS", Instant.now())) {
            service.reconcile(p.merchantId, p.id);
        }
    }
}
