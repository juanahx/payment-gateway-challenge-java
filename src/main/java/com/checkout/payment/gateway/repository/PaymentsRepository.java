package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.model.PostPaymentResponse;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * In-memory payment store (the challenge explicitly allows a test double here).
 *
 * <p>Thread-safe: payments are processed concurrently. In production this would be a durable
 * store; the persistence boundary stays behind this class, so swapping it for a database
 * does not affect the service or controller layers.
 */
@Repository
public class PaymentsRepository {

  private final Map<UUID, PostPaymentResponse> payments = new java.util.concurrent.ConcurrentHashMap<>();

  public void add(PostPaymentResponse payment) {
    payments.put(payment.getId(), payment);
  }

  public Optional<PostPaymentResponse> get(UUID id) {
    return Optional.ofNullable(payments.get(id));
  }
}
