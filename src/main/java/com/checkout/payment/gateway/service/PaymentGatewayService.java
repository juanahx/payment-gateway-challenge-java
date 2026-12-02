package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.client.AcquiringBankClient.BankResponse;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.EventProcessingException;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Core payment gateway logic.
 *
 * <p>Processing order: validate (Rejected before any bank interaction) → submit to the
 * acquiring bank → persist → return. A bank failure is never interpreted as a payment
 * decision; it propagates as {@link BankUnavailableException} and nothing is stored.
 *
 * <p>Idempotency: when a merchant supplies an {@code Idempotency-Key} header, a retry with
 * the same key and the same request body returns the original response instead of charging
 * again. Reusing a key with a different payload is a client bug and is rejected with 409.
 */
@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  /** Per-key record of the first request seen for it. Response is filled in on success. */
  private static final class IdempotentRecord {
    private final String fingerprint;
    private volatile PostPaymentResponse response;

    private IdempotentRecord(String fingerprint) {
      this.fingerprint = fingerprint;
    }
  }

  private final PaymentsRepository paymentsRepository;
  private final AcquiringBankClient acquiringBankClient;
  private final PaymentRequestValidator validator;

  /** Idempotency-Key → record (in-memory; see DESIGN.md for the production form). */
  private final Map<String, IdempotentRecord> idempotencyKeys = new ConcurrentHashMap<>();

  public PaymentGatewayService(
      PaymentsRepository paymentsRepository,
      AcquiringBankClient acquiringBankClient,
      PaymentRequestValidator validator) {
    this.paymentsRepository = paymentsRepository;
    this.acquiringBankClient = acquiringBankClient;
    this.validator = validator;
  }

  public PostPaymentResponse getPaymentById(UUID id) {
    LOG.debug("Requesting payment with ID {}", id);
    return paymentsRepository
        .get(id)
        .orElseThrow(() -> new EventProcessingException("Invalid ID"));
  }

  public PostPaymentResponse processPayment(
      PostPaymentRequest paymentRequest, String idempotencyKey) {
    List<String> errors = validator.validate(paymentRequest);
    if (!errors.isEmpty()) {
      // Rejected: invalid request — the acquiring bank is never called.
      throw new PaymentRejectedException(errors);
    }

    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
      PostPaymentResponse replay = replayIfKnown(idempotencyKey, paymentRequest);
      if (replay != null) {
        LOG.info("Idempotent replay for key {}, returning original response", idempotencyKey);
        return replay;
      }
    }

    BankResponse bankResponse;
    try {
      bankResponse = acquiringBankClient.submitPayment(paymentRequest);
    } catch (BankUnavailableException e) {
      // The outcome is unknown — release the idempotency reservation so the merchant's
      // retry (which we invited with 502) is not blocked by an in-flight record forever.
      if (idempotencyKey != null && !idempotencyKey.isBlank()) {
        idempotencyKeys.remove(idempotencyKey);
      }
      throw e;
    }
    PaymentStatus status =
        bankResponse.authorized() ? PaymentStatus.AUTHORIZED : PaymentStatus.DECLINED;

    PostPaymentResponse response = new PostPaymentResponse();
    response.setId(UUID.randomUUID());
    response.setStatus(status);
    response.setCardNumberLastFour(Integer.parseInt(paymentRequest.lastFourDigits()));
    response.setCardNumberMasked(paymentRequest.maskedCardNumber());
    response.setExpiryMonth(paymentRequest.expiryMonth());
    response.setExpiryYear(paymentRequest.expiryYear());
    response.setCurrency(paymentRequest.currency().toUpperCase());
    response.setAmount(paymentRequest.amount());

    paymentsRepository.add(response);
    completeIdempotentRecord(idempotencyKey, response);
    LOG.info("Payment {} processed with status {}", response.getId(), status);
    return response;
  }

  /**
   * Returns the original response for a retried request, or {@code null} if this
   * key has not been seen before (in which case it is now reserved for this request).
   *
   * @throws IdempotencyConflictException if the key is already in flight, or was used with a
   *     different payload
   */
  private PostPaymentResponse replayIfKnown(String idempotencyKey, PostPaymentRequest request) {
    String fingerprint = fingerprintOf(request);
    IdempotentRecord existing =
        idempotencyKeys.putIfAbsent(idempotencyKey, new IdempotentRecord(fingerprint));
    if (existing == null) {
      return null; // first time seeing this key — this request owns it now
    }
    if (!existing.fingerprint.equals(fingerprint)) {
      throw new IdempotencyConflictException(
          "Idempotency-Key was already used with a different request body");
    }
    if (existing.response == null) {
      throw new IdempotencyConflictException(
          "A request with this Idempotency-Key is still being processed");
    }
    return existing.response;
  }

  private void completeIdempotentRecord(String idempotencyKey, PostPaymentResponse response) {
    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
      IdempotentRecord record = idempotencyKeys.get(idempotencyKey);
      if (record != null) {
        record.response = response;
      }
    }
  }

  private String fingerprintOf(PostPaymentRequest request) {
    String raw =
        String.join(
            "|",
            request.cardNumber(),
            String.valueOf(request.expiryMonth()),
            String.valueOf(request.expiryYear()),
            request.currency(),
            String.valueOf(request.amount()),
            request.cvv());
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (Exception e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
