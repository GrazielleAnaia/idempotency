<h1 align="center">Idempotency in Spring Boot & PostgreSQL</h1>

<p align="center">
  <b>Part 2 · The Fix: PRIMARY KEY + INSERT … ON CONFLICT DO NOTHING</b><br>
  One idempotency key, one charge, even under concurrent requests. No Redis, no distributed locks.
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

> **This branch is the fix.** The buggy version is on [`feature/01-naive-check-then-act`](https://github.com/GrazielleAnaia/idempotency/tree/feature/01-naive-check-then-act).

## What this branch shows

**Video:** [System Design: Idempotency Keys in Spring Boot & PostgreSQL (No Redis)](https://youtu.be/FR8L04voyr0)

- **The bug, in one line.** Check the key with `SELECT`, then charge: two concurrent requests both pass the `if` and both charge.
- **The fix.** Make the key a `PRIMARY KEY`, and let the `INSERT` be the check.
- **What PostgreSQL really does.** The second request waits at the unique index until the first one commits.
- **Live proof.** Two concurrent requests, one row in `payments`, identical responses.

## The fix

### 1. The key is a `PRIMARY KEY`

```sql
CREATE TABLE IF NOT EXISTS idempotency_keys (
    key           VARCHAR(255) PRIMARY KEY,   -- unique index: only ONE row per key
    response_body TEXT,                       -- saved response, replayed on retries
    created_at    TIMESTAMP NOT NULL DEFAULT NOW()
);
```

### 2. The `INSERT` is the check

```java
@Transactional
public PaymentResponse processPayment(String idempotencyKey, PaymentRequest request) {
    int claimed = jdbcClient.sql("""
            INSERT INTO idempotency_keys (key) VALUES (:key)
            ON CONFLICT (key) DO NOTHING
            """)
            .param("key", idempotencyKey)
            .update();                         // rows inserted: 1 or 0

    if (claimed == 0) {
        return getCachedResponse(idempotencyKey);
    }

    pauseForDemo();                            // demo only

    Long paymentId = /* INSERT INTO payments ... RETURNING id */;
    PaymentResponse response = new PaymentResponse(paymentId, "CHARGED", request.amount());

    jdbcClient.sql("UPDATE idempotency_keys SET response_body = :body WHERE key = :key")
            .param("body", jsonMapper.writeValueAsString(response))
            .param("key", idempotencyKey)
            .update();

    return response;
}
```

### 3. `claimed` is one or zero

| `claimed` | Meaning | Action |
|:-:|---|---|
| **1** | My insert worked. This request **owns** the payment. | Charge the card and save the response |
| **0** | The key was already there. The request that inserted it **first** owns it. | Don't charge, return the saved response |

## When two requests collide

| Step | Request A | Request B (same key) |
|:-:|---|---|
| 1 | `INSERT` key → **claimed = 1** | |
| 2 | charging… (transaction still open) | `INSERT` same key → **waits** at the unique index |
| 3 | charges, saves the response, **COMMIT** | |
| 4 | | wakes up, sees the conflict → **claimed = 0** |
| 5 | returns `CHARGED` | returns the **same** cached response |

**Why does B wait?** PostgreSQL can't report a conflict while A's transaction is still open, because A might roll back. So B waits on A's transaction. If A commits, B gets `0`. If A rolls back, B's insert goes through and B processes the payment itself.

**Why it works across servers.** `synchronized` only locks inside one JVM, and `SELECT … FOR UPDATE` can't lock a row that doesn't exist yet. Every instance behind the load balancer talks to the **same database**, and the unique index lets exactly **one** `INSERT` win.

`pauseForDemo()` is a `Thread.sleep(2000)` used **only for the demo**, so the race is visible at human speed. On interrupt, it restores the interrupt flag and throws an unchecked exception, so `@Transactional` rolls back.

## Run it

Requires Git, Docker Desktop and JDK 25. The Maven Wrapper is included.

```
git clone -b feature/02-postgres-unique-fix https://github.com/GrazielleAnaia/idempotency.git
cd idempotency
docker compose up -d          # PostgreSQL 18 on port 5433 (db: payments, user/password: demo)
mvnw.cmd spring-boot:run      # tables are created from schema.sql
```

Wait for `Started IdempotencyApplication`.

> **Coming from branch 01 with the same container?** `CREATE TABLE IF NOT EXISTS` never changes an existing table. If you see `column "response_body" does not exist`, drop the old table and restart the app:
> `docker exec -it idempotency-postgres psql -U demo -d payments -c "DROP TABLE IF EXISTS idempotency_keys;"`

## Prove it: one key, one charge

In a Command Prompt (cmd), send the **same payment twice, at the same time**. The body comes from `payment.json`: `{"userId":"u1","amount":50}`.

```
start /b curl -s -X POST http://localhost:8080/api/payments -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" -d @payment.json & start /b curl -s -X POST http://localhost:8080/api/payments -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" -d @payment.json
```

Both responses are **identical**: `{"paymentId":1,"status":"CHARGED","amount":50}`.

Check the database:

```
docker exec -it idempotency-postgres psql -U demo -d payments -c "SELECT * FROM payments;"
docker exec -it idempotency-postgres psql -U demo -d payments -c "SELECT * FROM idempotency_keys;"
```

**One** payment, and **one** key with its saved `response_body`. The logs show the second request waiting about 2 seconds at the unique index, until the first one commits:

```
19:31:27.898 [nio-8080-exec-2] CLAIM  key=demo-1 claimed=1
19:31:29.925 [nio-8080-exec-2] CHARGE key=demo-1 payment id=1
19:31:29.962 [nio-8080-exec-1] CLAIM  key=demo-1 claimed=0
```

`exec-1` and `exec-2` are just Tomcat pool threads. The winner can be either one: **whichever request inserts first wins**.

**Compare with the bug.** Both endpoints live on this branch. Send the same two requests to `/api/naive/payments` with a **new** key (for example `demo-2`), and you get **two** payments.

Reset between runs:

```
docker exec -it idempotency-postgres psql -U demo -d payments -c "TRUNCATE payments, naive_idempotency_keys, idempotency_keys RESTART IDENTITY;"
```

## API

| Method | Endpoint | Behavior |
|---|---|---|
| `POST` | `/api/payments` | Idempotent: one charge per `Idempotency-Key` |
| `POST` | `/api/naive/payments` | Naive check-then-act, kept for comparison |

Both require the `Idempotency-Key` header (`400` if missing) and the body `{"userId":"u1","amount":50}`.

## Project layout

```
src/main/java/com/production_readycode/idempotency/
├── controller/PaymentController.java   POST /api/payments + POST /api/naive/payments
├── dto/PaymentRequest.java             userId, amount
├── dto/PaymentResponse.java            paymentId, status, amount
└── service/PaymentService.java         processPayment (fix) + processPaymentNaive (bug)

src/main/resources/
├── application.yaml                    datasource on localhost:5433
└── schema.sql                          payments, naive_idempotency_keys, idempotency_keys (PRIMARY KEY)
```

## Before you ship this to production

This repository is a teaching demo. A production version should also handle:

- **Key expiry.** Delete old keys with a scheduled job, but keep them longer than clients keep retrying.
- **Payload mismatch.** The same key with a different body is a client bug. Store a hash of the request and return `422`.
- **Keys per client.** In a multi-tenant API, make the primary key `(client_id, key)`.
- **External payment gateways.** Don't hold a transaction open across a slow network call. Commit the key as `PROCESSING`, call the gateway **with the same idempotency key**, then mark it `COMPLETED`.
- **No demo pause.** Remove `pauseForDemo()`.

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
