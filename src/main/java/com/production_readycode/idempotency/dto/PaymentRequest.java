package com.production_readycode.idempotency.dto;

import java.math.BigDecimal;

public record PaymentRequest(String userId, BigDecimal amount) {
}
