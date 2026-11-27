package com.production_readycode.idempotency.dto;

import java.math.BigDecimal;

public record PaymentResponse(Long paymentId, String status, BigDecimal amount) {
}
