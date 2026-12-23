# FlowPay

FlowPay is a simulated payment gateway and merchant dashboard built with **Spring Boot 4.1 (Java 21)**, **MySQL**, **Apache Kafka**, and **React 19 (Vite)**. It models the core lifecycle of a payment platform—merchants, orders, idempotent payments, mock bank scenarios, refunds with proportional fee returns, ledger accounting, settlements, and asynchronous HMAC-signed webhooks delivered via the **Transactional Outbox** pattern.

> **Note:** All payments, refunds, and settlements are **simulated** in INR (stored as integer **paise**). No real money moves.

---

## Features

- **Merchant Management & API Key Auth**
  - Register merchants to receive a one-time `fp_test_...` API key (stored as a SHA-256 hash) and a webhook signing secret (`whsec_...`).
  - Authenticate API requests using the `X-Api-Key` header.
  - Configure business details and webhook URL (validated against `app.webhook-hosts`).
- **Orders**
  - Create INR orders (stored in paise; ₹1.00–₹1,00,000.00) with a receipt/description.
  - List and inspect orders per merchant.
- **Payments & Mock Bank Simulator**
  - Idempotent payment creation using the `Idempotency-Key` header (`8–100` chars: letters, digits, `_`, `-`). Reusing a key with a different payload returns `409 Conflict`.
  - Supported methods: `UPI`, `CARD`, `WALLET`, `NETBANKING`.
  - Supported simulation scenarios:
    - `SUCCESS` — succeeds immediately.
    - `FAILURE` — fails immediately.
    - `DELAYED_SUCCESS` — starts `PENDING` and auto-resolves to `SUCCESS` after ~8 seconds via scheduled job (`BankJobs`).
    - `TIMEOUT` — starts `PENDING` and resolves to `SUCCESS` when manually checked after ~20 seconds (`POST /api/payments/{id}/check`).
  - Flat **2% processing fee** (rounded up to the nearest paise) deducted before crediting the merchant balance.
- **Refunds**
  - Full or partial refunds on `SUCCESS` payments, protected by `Idempotency-Key`.
  - Proportional fee return calculation and balance sufficiency check.
- **Settlements**
  - Idempotent settlement of the merchant's full available balance to a simulated bank account.
  - Uses pessimistic row locking inside a DB transaction.
- **Ledger & Transaction History**
  - Immutable ledger entries (`PAYMENT`, `REFUND`, `SETTLEMENT`) recording delta and `balanceAfter`.
  - Filter transactions by `status`, `from`, and `to` (UTC dates).
- **Transactional Outbox & Kafka Pipeline**
  - Events (`payment.succeeded`, `payment.failed`, `refund.succeeded`) are written to the MySQL `events` table in the **same transaction** as the business update.
  - `OutBoxJobs` polls unpublished events every 3s and `OutBoxPublisher` sends them to Kafka topic `flowpay.events` (3 partitions, keyed by `merchantId`, value = `eventId`, idempotent producer enabled).
  - `EventListener` (`flowpay-webhooks` consumer group) consumes events idempotently and records `webhooks` rows.
- **Webhooks with Retries**
  - `WebhookJobs` delivers `PENDING` webhooks every 2s via HTTP POST with headers:
    - `X-FlowPay-Event`: event ID (`evt_...`)
    - `X-FlowPay-Signature`: HMAC-SHA256 hex digest of the raw JSON body signed with `merchant.webhookSecret`
  - Exponential backoff (`2^attempts` seconds), up to **5 attempts**, plus manual retry endpoint.
  - If no webhook URL is configured, deliveries are marked `SKIPPED`.
- **Merchant Dashboard UI**
  - Built with React 19, Vite 6, Tailwind CSS 4, and `lucide-react`.
  - Pages for Overview, Orders, Checkout simulator, Transactions, Refunds, Settlements, Webhooks, and Settings.

---

## Architecture

```mermaid
flowchart LR
    UI["React Dashboard<br/>(localhost:5173)"] -->|"/api proxy"| API["Spring Boot Backend<br/>(localhost:8080)"]
    API --> DB[("MySQL 8.4<br/>flow-pay")]
    DB -->|"OutBoxJobs (3s)"| PUB["OutBoxPublisher"]
    PUB -->|"key=merchantId<br/>val=eventId"| K["Kafka 3.9<br/>flowpay.events"]
    K -->|"group: flowpay-webhooks"| CON["EventListener /<br/>EventConsumerService"]
    CON --> DB
    DB -->|"WebhookJobs (2s)"| WH["WebhookService<br/>(HMAC-SHA256 POST)"]
    WH --> EXT["Merchant Webhook URL"]
```

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 4.1.1, Web MVC, Data JPA (Hibernate), Bean Validation, Spring Kafka, Spring Actuator |
| Database | MySQL 8.4 (H2 in-memory for tests) |
| Messaging | Apache Kafka 3.9 (KRaft mode — no ZooKeeper) |
| Frontend | React 19.1, Vite 6.4, Tailwind CSS 4.3, Nginx 1.27 (in Docker) |
| Containers | Docker & Docker Compose |

---

## Quick Start (Docker Compose)

### Prerequisites
- Docker Desktop / Docker Engine running (with Docker Compose)

### Start Everything
From the `FlowPay` directory:

```bash
docker compose up -d --build
```

Check status:

```bash
docker compose ps
```

Once healthy, open:

| Service | URL / Address |
|---|---|
| **Frontend UI** | http://localhost:5173 |
| **Backend API** | http://localhost:8080 |
| **Health Check** | http://localhost:8080/actuator/health (also proxied at http://localhost:5173/actuator/health) |
| **MySQL** | `localhost:3307` (database: `flow-pay`, user: `root`) |
| **Kafka** | `localhost:29092` (internal Docker listener: `kafka:9092`) |

> MySQL is mapped to host port `3307` (container port `3306`) to avoid conflicts with any local MySQL instance on `3306`.

### Common Docker Commands

```bash
# View backend logs
docker compose logs -f backend

# Rebuild after code changes
docker compose up -d --build

# Stop all containers
docker compose down

# Stop and remove database volume (fresh state)
docker compose down -v
```

---

## Basic Usage Guide (UI)

1. Open **http://localhost:5173**.
2. Click **Create merchant**, enter a business name and email.
3. **Save your API key (`fp_test_...`) and webhook signing secret (`whsec_...`)**—they are shown once. Click **Open my workspace**.
4. Click **Create order**, enter a receipt description and an amount in INR (`₹1` to `₹1,00,000`).
5. On **Checkout**, choose a payment method and mock bank scenario (`SUCCESS`, `FAILURE`, `DELAYED_SUCCESS`, or `TIMEOUT`), then click **Pay**.
   - For `DELAYED_SUCCESS`, wait ~8 seconds and it auto-updates to `SUCCESS`.
   - For `TIMEOUT`, wait ~20 seconds and click **Check bank status**.
6. Explore **Transactions**, **Refunds** (full or partial), **Settlements**, **Webhooks** (events arrive a few seconds after payment/refund via Kafka), and **Settings**.

> The Settings page mentions an optional local webhook receiver at `http://localhost:8081/webhooks/flowpay`—that separate receiver app is not included in this repository.

---

## Local Development (Without Dockerizing App Code)

Requires **JDK 21** and **Node 20+**.

```bash
# 1. Start only MySQL and Kafka
docker compose up -d mysql kafka

# 2. Start the Spring Boot backend
SPRING_DATASOURCE_URL="jdbc:mysql://127.0.0.1:3307/flow-pay?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC" \
KAFKA_SERVERS=127.0.0.1:29092 \
./mvnw spring-boot:run

# 3. In another terminal, start the Vite dev server (proxies /api and /actuator to :8080)
cd frontend
npm install
npm run dev
```

If your default `java` on `PATH` is not Java 21, prefix `./mvnw` with `JAVA_HOME=/path/to/jdk-21`.

---

## Running Tests

Tests run against an in-memory H2 database (MySQL compatibility mode) with Kafka and scheduled jobs disabled:

```bash
./mvnw test
```

---

## Configuration

Key settings from [application.properties](src/main/resources/application.properties) and [docker-compose.yml](docker-compose.yml):

| Env Var / Property | Default | Description |
|---|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:mysql://127.0.0.1:3306/flow-pay?...` (Docker: `mysql:3306`) | MySQL JDBC URL |
| `SPRING_DATASOURCE_USERNAME` | `root` | MySQL username |
| `SPRING_DATASOURCE_PASSWORD` / `MYSQL_ROOT_PASSWORD` | `mynewsqlfix2026` | MySQL password (override outside local dev) |
| `KAFKA_SERVERS` | `127.0.0.1:9092` (Docker: `kafka:9092`) | Kafka bootstrap servers |
| `WEBHOOK_HOSTS` | `localhost,127.0.0.1,backend` (Docker adds `host.docker.internal`) | Allowed webhook destination hostnames |
| `DEMO_ENABLED` | `true` | Declared in properties (currently unused in code) |
| `app.jobs-enabled` | `true` | Enables scheduled jobs (`BankJobs`, `OutBoxJobs`, `WebhookJobs`) |
| `app.kafka-enabled` | `true` | Enables Kafka topic config, outbox publisher, and listener |

---

## REST API Reference

All endpoints except `POST /api/merchants` and `/actuator/*` require `X-Api-Key: <apiKey>`.  
Mutating payment, refund, and settlement endpoints also require `Idempotency-Key: <8-100 chars>`.

### Merchants
- `POST /api/merchants` — Register merchant. Body: `{ "name": "Acme", "email": "ops@acme.com" }`. Returns `{ merchant, apiKey, webhookSecret }`.
- `GET /api/merchants/me` — Fetch authenticated merchant profile & balance.
- `PUT /api/merchants/me` — Update merchant. Body: `{ "name", "email", "webhookUrl" }`.

### Orders
- `POST /api/orders` — Create order. Body: `{ "amount": 10000, "receipt": "order-1" }` (`amount` in paise: `100`–`10000000`).
- `GET /api/orders` — List merchant orders.
- `GET /api/orders/{id}` — Get a single order.

### Payments
- `POST /api/payments` *(requires `Idempotency-Key`)* — Create payment. Body: `{ "orderId", "method": "UPI", "scenario": "SUCCESS" }`.
- `GET /api/payments/{id}` — Get payment details.
- `POST /api/payments/{id}/process` — Execute payment against the mock bank.
- `POST /api/payments/{id}/check` — Reconcile a `PENDING` payment with the mock bank.

### Refunds
- `POST /api/refunds` *(requires `Idempotency-Key`)* — Issue refund. Body: `{ "paymentId", "amount": 5000 }` (`amount` in paise: `1`–`10000000`).
- `GET /api/refunds` — List refunds.

### Settlements
- `POST /api/settlements` *(requires `Idempotency-Key`)* — Settle full available balance (must be `> 0`).
- `GET /api/settlements` — List settlements.

### Transactions & Ledger
- `GET /api/transactions?status=&from=&to=` — List payments with optional filters (`from`/`to` as `YYYY-MM-DD` UTC).
- `GET /api/transactions/ledger` — List immutable ledger entries.
- `GET /api/transactions/{id}` — Get payment details.

### Webhooks
- `GET /api/webhooks` — List webhook delivery records.
- `POST /api/webhooks/{id}/retry` — Re-queue a non-delivered webhook (requires a configured `webhookUrl`).

### Actuator
- `GET /actuator/health`
- `GET /actuator/info`

---

## Watching Kafka Events Live

To inspect messages published to `flowpay.events` while testing:

```bash
docker exec flowpay-kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic flowpay.events \
  --from-beginning \
  --property print.key=true
```

Each message prints `<merchantId>\t<eventId>`.

---

## Verifying Webhook Signatures

Every outgoing webhook includes `X-FlowPay-Signature`. Verify it by computing:

```
HMAC_SHA256(secret = merchant.webhookSecret, message = rawRequestBody)
```

and comparing the lowercase hex digest against `X-FlowPay-Signature`.

---

## Project Structure

```text
FlowPay/
├── Dockerfile                  # Multi-stage backend image (Maven + Temurin 21)
├── docker-compose.yml          # MySQL 8.4, Kafka 3.9, backend, frontend
├── pom.xml
├── src/main/java/com/cfs/FlowPay/
│   ├── FlowPayApplication.java # Spring Boot entry point (@EnableScheduling)
│   ├── bank/                   # MockBankService & BankJobs (delayed payments)
│   ├── common/                 # BaseEntity, ApiException, ErrorHandler, Idempotency, Ids
│   ├── kafka/                  # Outbox Event, EventService, OutBoxJobs, OutBoxPublisher, KafkaConfig, EventListener, EventConsumerService
│   ├── merchant/               # Registration, API key auth, profile & webhook URL validation
│   ├── order/                  # PaymentOrder CRUD
│   ├── payment/                # Idempotent payment creation, processing, reconciliation
│   ├── refund/                 # Idempotent full/partial refunds with proportional fee return
│   ├── settelment/             # Full-balance settlement (transactional, locked)
│   ├── transaction/            # Ledger entries & filtered transaction queries
│   └── webhook/                # HMAC-SHA256 WebhookService, WebhookJobs, WebhookController
├── src/main/resources/
│   └── application.properties
├── src/test/java/com/cfs/FlowPay/
│   └── FlowPayApplicationTests.java
└── frontend/
    ├── Dockerfile              # Multi-stage Vite build + Nginx
    ├── nginx.conf              # Serves SPA & proxies /api and /actuator to backend:8080
    ├── vite.config.js          # Dev proxy to http://localhost:8080
    └── src/
        ├── api.js
        ├── main.jsx
        └── style.css
```

---

## Troubleshooting

- **Port `3306` already in use**: Docker Compose intentionally maps MySQL to host port **`3307`**. Connect local tools to `127.0.0.1:3307`.
- **Docker build fails on Java version locally**: Make sure `JAVA_HOME` points to JDK 21 (the backend Dockerfile uses `eclipse-temurin:21` automatically).
- **Order or refund rejected above ₹1,00,000**: The frontend input helper allows up to ₹10,00,000, while backend DTO validation (`@Max(10000000)` paise) caps orders and refunds at **₹1,00,000**.
- **Webhooks stuck as `SKIPPED`**: Configure a webhook URL in **Settings** (with host allowed in `WEBHOOK_HOSTS`), then click **Retry** on the **Webhooks** page.
