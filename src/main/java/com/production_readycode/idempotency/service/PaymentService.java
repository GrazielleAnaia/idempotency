package com.production_readycode.idempotency.service;

import com.production_readycode.idempotency.dto.PaymentRequest;
import com.production_readycode.idempotency.dto.PaymentResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.web.servlet.function.RequestPredicates.param;


@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final JdbcClient jdbcClient;
    private final JsonMapper jsonMapper;

    public PaymentService(JdbcClient jdbcClient, JsonMapper jsonMapper) {
        this.jdbcClient = jdbcClient;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public PaymentResponse processPaymentNaive(String idempotencyKey,
                                               PaymentRequest request) {
        // CHECK: is the key already there?
        boolean exists = jdbcClient.sql(
                        "SELECT EXISTS (SELECT 1 FROM naive_idempotency_keys " +
                                "WHERE key = :key)")
                .param("key", idempotencyKey)
                .query(Boolean.class)
                .single();

        log.info("CHECK key={} exists={}", idempotencyKey, exists);

        if (exists) {
            return new PaymentResponse(null, "ALREADY_PROCESSED",
                    request.amount());
        }

        // The race window: the other thread can run its CHECK right here
        pauseForDemo();

        // ACT: charge, then save the key
        Long paymentId = jdbcClient.sql("""
                        INSERT INTO payments (user_id, amount)
                        VALUES (:userId, :amount)
                        RETURNING id
                        """)
                .param("userId", request.userId())
                .param("amount", request.amount())
                .query(Long.class)
                .single();

        log.info("CHARGE key={} payment id={}", idempotencyKey, paymentId);

        jdbcClient.sql("INSERT INTO naive_idempotency_keys (key) VALUES (:key)")
                .param("key", idempotencyKey)
                .update();

        return new PaymentResponse(paymentId, "CHARGED", request.amount());
    }

    private void pauseForDemo() {
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during demo pause", e);
        }
    }

    @Transactional
    public PaymentResponse processPayment(String idempotencyKey, PaymentRequest request) {

        int claimed = jdbcClient.sql("""
                INSERT INTO idempotency_keys (key) VALUES (:key)
                ON CONFLICT (key) DO NOTHING
                """)
                .param("key", idempotencyKey)
                .update();
        log.info("CLAIM key={} claimed={}", idempotencyKey, claimed);

        if (claimed == 0) {
            return getCachedResponse(idempotencyKey);
        }

        pauseForDemo();

        Long paymentId = jdbcClient.sql("""
                INSERT INTO payments (user_id, amount)
                VALUES (:userId, :amount)
                RETURNING id
                """)
                .param("userId", request.userId())
                .param("amount", request.amount())
                .query(Long.class)
                .single();
        log.info("CHARGE key={} payment id={}", idempotencyKey, paymentId);

        PaymentResponse response = new PaymentResponse(paymentId, "CHARGED", request.amount());

        jdbcClient.sql("UPDATE idempotency_keys SET response_body = :body WHERE key = :key")
                .param("body", jsonMapper.writeValueAsString(response))
                .param("key", idempotencyKey)
                .update();

        return response;
    }

    private PaymentResponse getCachedResponse(String idempotencyKey) {
        String body = jdbcClient.sql("""
                        SELECT response_body FROM idempotency_keys WHERE key = :key
                        """)
                .param("key", idempotencyKey)
                .query(String.class)
                .single();
        return jsonMapper.readValue(body, PaymentResponse.class);
    }
}
