# Payment Gateway — Design Considerations & Assumptions

## Payment flow

```mermaid
sequenceDiagram
    participant M as Merchant
    participant GW as Payment Gateway
    participant B as Acquiring Bank (simulator)

    M->>GW: POST /payment (Idempotency-Key, card_number, ..., cvv)
    GW->>GW: Validate request
    alt invalid — bank is never called
        GW-->>M: 400 {status: "Rejected", errors: [...all violations]}
    else valid — first request
        GW->>B: POST /payments (card_number, expiry_date MM/YYYY, ...)
        alt bank authorizes (card ends odd)
            B-->>GW: 200 {authorized: true, authorization_code}
            GW->>GW: store payment (masked PAN, no CVV)
            GW-->>M: 200 {id, status: "Authorized", cardNumberMasked, ...}
        else bank declines (card ends even)
            B-->>GW: 200 {authorized: false}
            GW->>GW: store payment (masked PAN, no CVV)
            GW-->>M: 200 {id, status: "Declined", ...}
        else bank unavailable (card ends 0 / timeout)
            B-->>GW: 503 / connection failure
            GW-->>M: 502 — no payment record stored
        end
    else valid — retry with same Idempotency-Key
        GW-->>M: original response replayed (bank called once)
    end

    M->>GW: GET /payment/{id}
    GW-->>M: 200 {id, status, cardNumberMasked, ..., amount}
```

## Components

```mermaid
flowchart LR
    M[Merchant] -- POST / GET --> C[PaymentGatewayController]
    C --> S[PaymentGatewayService]
    S --> V[PaymentRequestValidator]
    S --> K[(Idempotency store<br/>key + request fingerprint + response)]
    S --> BC[AcquiringBankClient<br/>connect/read timeouts]
    BC -- POST /payments --> B[Bank Simulator :8080]
    S -- store/get by id --> R[PaymentsRepository<br/>in-memory, thread-safe]
```

**Layer responsibilities:** the controller owns HTTP semantics (status-code mapping), the
service owns business outcomes and idempotency, the validator owns product rules, the bank
client owns the bank's wire format and failure translation, and the repository owns the
persistence boundary — so swapping storage for a real database touches one class.

## Request validation — deliberately centralised

The request model (`PostPaymentRequest`) carries **no validation annotations**: every
product rule lives in `PaymentRequestValidator`. Three reasons:

1. **Aggregated errors** — merchants get *all* violations in one response. The spec does
   not mandate this (it only defines the three outcomes); it is a deliberate integration
   experience choice, so merchants fix their request in one round trip instead of
   discovering errors one at a time.
2. **Cross-field rules** — "expiry month + year must be in the future" spans two fields and
   cannot be expressed as a field-level annotation at all.
3. **Testability & one home for the contract** — the validator is a plain class,
   unit-testable without a Spring context, and one file documents every product rule.

The model's only job is faithful parsing (hence `cvv` is a `String`: an `int` would drop
the leading zero of a valid CVV like `012` and erase the length information the validator
needs).

## API surface

| Method | Path            | Purpose                                   |
|--------|-----------------|-------------------------------------------|
| POST   | `/payment`      | Process a card payment                     |
| GET    | `/payment/{id}` | Retrieve a previously processed payment    |

Paths follow the existing skeleton convention (the skeleton's GET test targets `/payment/{id}`).
Interactive docs: http://localhost:8090/swagger-ui/index.html

## Outcome model

Three product outcomes map to distinct HTTP semantics:

| Outcome    | When                                                    | HTTP |
|------------|---------------------------------------------------------|------|
| Authorized | Acquiring bank authorized the payment                    | 200  |
| Declined   | Acquiring bank declined the payment                      | 200  |
| Rejected   | Gateway validation failed; **the bank is never called**  | 400  |
| (error)    | Acquiring bank unavailable (bank returns 503 / timeout)  | 502  |

**Key decision — bank unavailability is not Declined.** A declined payment is a bank
*decision* ("no"); a 503 or timeout is an *absence of decision* ("unknown"). Treating the
second as the first would be factually wrong and would leave the merchant without a path
to recover. Therefore:

- a bank 503/timeout maps to `502 Bad Gateway` with a descriptive error;
- **no payment record is stored** — there was no payment outcome to store;
- the merchant's correct action is to retry (with the same Idempotency-Key, see below).

Validation failures collect **all** violations and return them together in one response,
so merchants fix their request in a single round trip instead of one error at a time.

## Card data handling (PCI-DSS)

- The **full PAN is never persisted or logged** — it exists only in the request object for
  the duration of the bank call.
- The **CVV is never stored**; it is forwarded to the bank (which requires it) and dropped.
- Stored and returned card data is limited to: last four digits and a masked PAN
  (`************8877`).
- `PostPaymentRequest.toString()` is overridden to emit only the masked PAN, so accidental
  logging of the request object cannot leak card data.

## Idempotency

Retries are a fact of life for HTTP APIs (a merchant's timeout is not necessarily our
failure). The gateway therefore supports an optional `Idempotency-Key` header:

- First request with a given key is processed normally and its response remembered.
- A retry with the same key **and the same request body** returns the stored original
  response — no second bank call, no double charge.
- The same key with a **different body** is a client bug → `409 Conflict`.
- A retry arriving while the original is still in flight → `409 Conflict` (the merchant
  should retry shortly, after the first attempt settles).

Implementation is in-memory (matching the in-memory store): `PUT-if-absent` semantics on
the key (Redis `SET NX` in production), with a SHA-256 fingerprint of the request body to
detect key reuse with a different payload. The response is attached to the record only
after the bank answers, so a crash before completion leaves the key "in flight", which is
surfaced as 409 rather than silently re-charging.

## Bank interaction

- Request is translated to the simulator's wire format: `card_number`, `expiry_date` as
  zero-padded `MM/YYYY`, `currency`, `amount`, `cvv`.
- The bank response decides the status: `authorized: true` → Authorized, `false` → Declined.
- The bank client has explicit connect/read timeouts (10s each) — a gateway must never hang
  indefinitely on a downstream call.
- Bank error statuses and network failures both map to `BankUnavailableException` → 502,
  with nothing persisted (see Outcome model).

## Assumptions

1. **Currency whitelist**: USD, GBP, EUR (the requirement allows up to three codes).
2. **Amount must be positive** (`> 0`): the minor-unit requirement implies a real payment
   amount; zero/negative amounts are rejected.
3. **A card expiring during the current month is considered valid** — the standard
   interpretation of "expiry in the future" (the card is usable through the end of its
   expiry month).
4. **Currency comparison is case-insensitive** ("gbp" is accepted and normalised to "GBP").
5. **Storage**: in-memory, per the README. The repository is thread-safe
   (`ConcurrentHashMap`) since payments arrive concurrently. Persistence boundary is
   contained in `PaymentsRepository`, so a real database would not change service code.
6. **Single acquiring bank**, synchronous processing — per the challenge scope.
7. **No authentication on the gateway API** — per the challenge scope; in production this
   would be merchant-scoped OAuth2/API keys, and the idempotency key scope would include
   the merchant identity.

## Deliberately left out (kept simple per the README's "no over-engineering")

- Real persistence layer (README explicitly allows the test double).
- Async processing / polling API (out of scope; noted as the natural next step for real
  bank integrations where authorization is slow).
- **Status query against the bank for ambiguous outcomes.** The bank simulator is
  stateless, so a retry after 502 simply produces a fresh decision and cannot double-charge.
  With a real bank, the timeout case would need the PENDING pattern: generate our payment
  id *before* the bank call and send it as the bank's reference id, park the transaction as
  PENDING on timeout, then resolve asynchronously (bank status query by reference, late
  callback, daily reconciliation) before re-driving. The bank client is isolated in one
  class precisely so this can be added without touching the service contract.
  (Note: on bank failure the idempotency key reservation is released, so the retry that
  502 invites is actually allowed through.)
- Refunds, capture/settlement lifecycle (only authorization is in scope).
- Retry/resilience patterns (circuit breaker, backoff) toward the bank — a single attempt
  with clear 502 semantics is the simplest correct behaviour; adding a circuit breaker is
  the first thing I would reach for if this went to production, and the bank client is
  already isolated behind one class to make that easy.
- Full 3DS / SCA flows.
