package com.production_readycode.idempotency.controller;


import com.production_readycode.idempotency.dto.PaymentRequest;
import com.production_readycode.idempotency.dto.PaymentResponse;
import com.production_readycode.idempotency.service.PaymentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    /**
     * BEFORE: the naive check-then-act version, for the race-condition demo.
     */
    @PostMapping("/naive/payments")
    public ResponseEntity<PaymentResponse> createPaymentNaive(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PaymentRequest request) {
        return ResponseEntity.ok(paymentService.processPaymentNaive(idempotencyKey, request));
    }

    @PostMapping("/payments")
    public ResponseEntity<PaymentResponse> createPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PaymentRequest request) {
        return ResponseEntity.ok(paymentService.processPayment(idempotencyKey, request));
    }
}

