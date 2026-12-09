# Observability Design

How this payment gateway is instrumented for observability — what exists today, and the
production design it grows into. Written to be auditable: every claim maps to code or to
a concrete, named addition.

## Philosophy

A payment gateway's observability must answer three questions at 3am:

1. **Is the bank healthy?** (downstream dependency)
2. **Are payments flowing, and with what outcomes?** (business)
3. **Is any single merchant or payment stuck?** (drill-down)

Everything below maps to one of those three.

## Current state (implemented)

**Structured logging** — SLF4J at every lifecycle boundary, all four levels in use:

| Event | Level | Key fields |
|---|---|---|
| Payment lookup (debug) | DEBUG | payment id |
| Payment processed | INFO | payment id, outcome status |
| Idempotent replay served | INFO | idempotency key |
| Payment rejected | INFO | full violation list |
| Idempotency conflict | WARN | key |
| Bank error status (503 etc.) | WARN | bank status code |
| Bank call failed (timeout/IO) | WARN | failure kind |
| Bank unavailable → 502 | **ERROR** | full exception with stack trace |
| Unknown payment id → 404 | **ERROR** | full exception with stack trace |

Error-level discipline: ERROR is reserved for exceptional exits that produce a 4xx/5xx
with a preserved stack trace — business outcomes (Declined, Rejected) are logged at
INFO/WARN because they are decisions, not failures.

**PCI-safe logging by construction** — `PostPaymentRequest.toString()` is overridden to
emit only the masked PAN; the CVV has no `toString` path at all. Accidental logging of a
request object cannot leak card data (pinned by unit test).

**Known gap (deliberate, see DESIGN.md "left out")**: no metrics, tracing, or health
endpoints yet — the roadmap is below.

## Production roadmap

### 1. Metrics (Micrometer + Prometheus registry)

Spring Boot Actuator exposes `/actuator/prometheus`; Prometheus scrapes; Grafana renders.

| Metric | Type | Tags | Answers |
|---|---|---|---|
| `payment.processed` | Counter | `status` = Authorized/Declined | "Are payments flowing, and succeeding?" |
| `payment.rejected` | Counter | (violation count bucket) | "Are merchants integrating correctly?" |
| `payment.502` | Counter | — | "Is the bank degrading?" (earliest bank-incident signal) |
| `bank.client.duration` | Timer (percentile histogram) | — | "How slow is the bank right now?" (P50/P95/P99) |
| `idempotency.replay` | Counter | — | "Are merchants retrying?" (spike = their integration is broken) |
| `idempotency.conflict` | Counter | — | "Key misuse rate" (client bug detector) |

Sketch of the instrumentation (one dependency + one injected `MeterRegistry` + three
lines per metric):

```java
// PaymentGatewayService
registry.counter("payment.processed", "status", status.getName()).increment();

// AcquiringBankClient — wrap the bank call so duration includes serialization
return bankTimer.record(() -> { ...existing call... });
```

### 2. Tracing (Micrometer Tracing + Brave bridge)

- Every HTTP request gets a W3C `traceparent` context; the RestTemplate call to the bank
  is auto-instrumented into a client child-span with the context propagated in headers —
  ready for a real bank that participates in tracing.
- `traceId`/`spanId` are injected into every log line via the logging pattern, and
  `payment_id` rides as baggage — so one merchant complaint resolves to one trace **and**
  one log query.

### 3. Health probes (K8s)

`/actuator/health/liveness` and `/actuator/health/readiness` wired to pod probes.
Readiness must be a **separate** group: a starting pod should receive no traffic even
while liveness stays true.

## SLO and alerting

The observability design is only complete when metrics have owners and thresholds:

| Condition | Severity | Action |
|---|---|---|
| `payment.processed{status="Authorized"}` rate → 0 for 5 min | **P1 (page)** | Payments fully stopped — bank outage or ingestion dead |
| 502 rate spike | P2 | Bank degrading — check bank health, consider failover |
| Bank duration P99 > 5 s sustained | P2 | Bank latency drift — prep for degradation |
| `payment.rejected` rate > 30 % | P3 | Likely a merchant integration bug |
| `idempotency.conflict` rate > 1 % | P3 | Key reuse bug in a merchant's client |

Three-at-am mapping: bank health → metrics 1/3/4; payment flow → metric 1; stuck payment
→ drill down by payment id (trace + logs).

## Deployment view

- Local/demo: `docker-compose` gains Prometheus + Grafana side services scraping
  `/actuator/prometheus` — the whole stack runs on one laptop.
- Production: same instrumentation; the registry backend (Prometheus or managed service)
  is swappable *because instrumentation is Micrometer* — the SLF4J-of-metrics argument.
- Sampling: `management.tracing.sampling.probability` = 1.0 in dev, ~0.1 in production
  (cost control without losing the ability to resample specific merchants).

## Assumptions

1. Metric cardinality is kept bounded: tags only on status/kind, never on payment id or
   card data (cardinality explosion and PCI, respectively).
2. No PII/PAN/CVV in any metric tag or log field.
3. Alert thresholds start as stated, then get calibrated against observed baselines.
