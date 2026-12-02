<h1 align="center">Idempotency in Spring Boot & PostgreSQL</h1>

<p align="center">
  <b>Part 1 · The Bug: naive check-then-act</b><br>
  A payment endpoint with an idempotency check that looks correct and still charges the customer twice.
</p>

<p align="center">
  <a href="https://youtu.be/FR8L04voyr0"><img src="https://img.youtube.com/vi/FR8L04voyr0/maxresdefault.jpg" alt="System Design: Idempotency Keys in Spring Boot & PostgreSQL (No Redis)" width="720"></a>
</p>

<p align="center">
  <a href="https://youtu.be/FR8L04voyr0"><img src="https://img.shields.io/badge/Watch-the%20video-FF0000?style=for-the-badge&logo=youtube&logoColor=white" alt="Watch the video"></a>
  <a href="https://www.youtube.com/@ProdReadyCodeBackend"><img src="https://img.shields.io/badge/YouTube-Production--Ready%20Code-FF0000?style=for-the-badge&logo=youtube&logoColor=white" alt="YouTube channel"></a>
  <a href="https://www.linkedin.com/in/grazielle-anaia/"><img src="https://img.shields.io/badge/LinkedIn-Connect-0A66C2?style=for-the-badge&logo=linkedin&logoColor=white" alt="LinkedIn"></a>
</p>

---

> **This branch is buggy on purpose.** The fix is on [`feature/02-postgres-unique-fix`](https://github.com/GrazielleAnaia/idempotency/tree/feature/02-postgres-unique-fix).

## What this branch shows

**Video:** [System Design: Idempotency Keys in Spring Boot & PostgreSQL (No Redis)](https://youtu.be/FR8L04voyr0)

- **The problem.** A user clicks *Pay $50*, the response is lost, the client retries. Without idempotency, the card is charged twice.
- **The naive fix.** Check the `Idempotency-Key` with a `SELECT`, then charge, then save the key.
- **Why it fails.** Two concurrent requests with the same key both see "no key", both pass the `if`, and both charge.
- **Why `@Transactional` doesn't save you.** Under READ COMMITTED, both transactions read "no row" and both are allowed to insert.

## The code

`PaymentService.processPaymentNaive` follows **check-then-act**:

```java
@Transactional
public PaymentResponse processPaymentNaive(String idempotencyKey, PaymentRequest request) {
    // CHECK: is the key already there?
    boolean exists = jdbcClient.sql(
                    "SELECT EXISTS (SELECT 1 FROM naive_idempotency_keys WHERE key = :key)")
            .param("key", idempotencyKey)
            .query(Boolean.class)
            .single();

    if (exists) {
        return new PaymentResponse(null, "ALREADY_PROCESSED", request.amount());
    }

    pauseForDemo();   // the race window

    // ACT: charge, then save the key
    Long paymentId = /* INSERT INTO payments ... RETURNING id */;
    jdbcClient.sql("INSERT INTO naive_idempotency_keys (key) VALUES (:key)")
            .param("key", idempotencyKey)
            .update();

    return new PaymentResponse(paymentId, "CHARGED", request.amount());
}
```

The keys table has **no `PRIMARY KEY` and no `UNIQUE` constraint**, so nothing in the database stops a duplicate:

```sql
CREATE TABLE IF NOT EXISTS naive_idempotency_keys (
    key VARCHAR(255) NOT NULL
);
```

## Why it fails

| Step | Thread 1 | Thread 2 |
|:-:|---|---|
| 1 | `SELECT EXISTS` → **false** | |
| 2 | passes the `if`, starts working | |
| 3 | | `SELECT EXISTS` → **false** (key not saved yet) |
| 4 | | passes the `if` |
| 5 | charges the card | charges the card **again** |
| 6 | saves the key | saves the key **again** |

**Result:** two rows in `payments`, the key saved twice, one customer charged **$100**.

`pauseForDemo()` is a `Thread.sleep(2000)` used **only for the demo**. It widens the race window so the bug shows up every time. In production, the window is real work: calling the card network, validation, network latency.

## Run it

Requires Git, Docker Desktop and JDK 25. The Maven Wrapper is included.

```
git clone -b feature/01-naive-check-then-act https://github.com/GrazielleAnaia/idempotency.git
cd idempotency
docker compose up -d          # PostgreSQL 18 on port 5433 (db: payments, user/password: demo)
mvnw.cmd spring-boot:run      # tables are created from schema.sql
```

Wait for `Started IdempotencyApplication`.

## Reproduce the double charge

In a Command Prompt (cmd), send the **same payment twice, at the same time**. The body comes from `payment.json`: `{"userId":"u1","amount":50}`.

```
start /b curl -s -X POST http://localhost:8080/api/naive/payments -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" -d @payment.json & start /b curl -s -X POST http://localhost:8080/api/naive/payments -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" -d @payment.json
```

Both responses say `"status":"CHARGED"`, with **different** payment ids.

Check the database:

```
docker exec -it idempotency-postgres psql -U demo -d payments -c "SELECT * FROM payments;"
docker exec -it idempotency-postgres psql -U demo -d payments -c "SELECT * FROM naive_idempotency_keys;"
```

**Two** payments, and key `demo-1` saved **twice**. The logs show both threads passing the check before either one saved the key:

```
[nio-8080-exec-1] CHECK  key=demo-1 exists=false
[nio-8080-exec-2] CHECK  key=demo-1 exists=false
[nio-8080-exec-1] CHARGE key=demo-1 payment id=1
[nio-8080-exec-2] CHARGE key=demo-1 payment id=2
```

Reset between runs, or just use a new key (`demo-2`, `demo-3`, …):

```
docker exec -it idempotency-postgres psql -U demo -d payments -c "TRUNCATE payments, naive_idempotency_keys RESTART IDENTITY;"
```

## API

| Method | Endpoint | Header | Body |
|---|---|---|---|
| `POST` | `/api/naive/payments` | `Idempotency-Key` (required, `400` if missing) | `{"userId":"u1","amount":50}` |

Response: `{"paymentId":1,"status":"CHARGED","amount":50}`, or `ALREADY_PROCESSED` when the key is found.

## Project layout

```
src/main/java/com/production_readycode/idempotency/
├── controller/PaymentController.java   POST /api/naive/payments
├── dto/PaymentRequest.java             userId, amount
├── dto/PaymentResponse.java            paymentId, status, amount
└── service/PaymentService.java         processPaymentNaive (check-then-act)

src/main/resources/
├── application.yaml                    datasource on localhost:5433
└── schema.sql                          payments + naive_idempotency_keys (no PRIMARY KEY)
```

## Next: the fix

An `if` in Java can't fix this. Not with one server, and even less with ten behind a load balancer. The protection has to move **into the database**.

▶ [Watch the fix](https://youtu.be/FR8L04voyr0) · 💻 [`feature/02-postgres-unique-fix`](https://github.com/GrazielleAnaia/idempotency/tree/feature/02-postgres-unique-fix): `PRIMARY KEY` + `INSERT … ON CONFLICT DO NOTHING`. No Redis, no distributed locks.

## Tech

![Java](https://img.shields.io/badge/Java%2025-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot%204-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL%2018-4169E1?style=flat-square&logo=postgresql&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white)
![Maven](https://img.shields.io/badge/Maven-C71A36?style=flat-square&logo=apachemaven&logoColor=white)

---

<p align="center">
  If this helped you write more resilient backend code, subscribe to <a href="https://www.youtube.com/@ProdReadyCodeBackend"><b>Production-Ready Code | Backend</b></a>.
</p>
