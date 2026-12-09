package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/**
 * Client for the acquiring bank (simulated in this assessment via Mountebank).
 *
 * <p>Maps the gateway's internal representation to the bank's wire format
 * ({@code card_number}, {@code expiry_date} as {@code MM/YYYY}, ...) and the bank's
 * responses back to gateway statuses.
 *
 * <p>Bank semantics (documented in the challenge README):
 * <ul>
 *   <li>200 + {@code authorized: true}  → Authorized</li>
 *   <li>200 + {@code authorized: false} → Declined</li>
 *   <li>503 (or any unexpected error)   → {@link BankUnavailableException} — the outcome is
 *       <em>unknown</em>, not "declined". The caller must treat it as a failure to obtain an
 *       answer, never as a payment decision.</li>
 * </ul>
 */
@Component
public class AcquiringBankClient {

  private static final Logger LOG = LoggerFactory.getLogger(AcquiringBankClient.class);

  private final RestTemplate restTemplate;
  private final String bankUrl;

  public AcquiringBankClient(
      RestTemplate restTemplate,
      @Value("${acquiring-bank.url:http://localhost:8080}") String bankUrl) {
    this.restTemplate = restTemplate;
    this.bankUrl = bankUrl;
  }

  public BankResponse submitPayment(PostPaymentRequest request) {
    try {
      ResponseEntity<BankResponse> response =
          restTemplate.postForEntity(
              bankUrl + "/payments",
              bankRequest(request),
              BankResponse.class);
      BankResponse body = response.getBody();
      if (body == null) {
        throw new BankUnavailableException("Bank returned an empty response");
      }
      return body;
    } catch (HttpStatusCodeException e) {
      // The bank answered with an error status (e.g. 503 Service Unavailable).
      LOG.warn("Bank returned an error status for payment: {} {}", e.getStatusCode(), e.getMessage());
      throw new BankUnavailableException("Bank is unavailable: " + e.getStatusCode());
    } catch (ResourceAccessException e) {
      // Connect/read timeout or connection refused — the outcome is unknown.
      LOG.warn("Bank call failed (timeout/connection): {}", e.getMessage());
      throw new BankUnavailableException("Bank could not be reached");
    } catch (RestClientException e) {
      // Any other client failure — most notably a 200 whose body fails to deserialize.
      // Still an unknown outcome: the bank may have processed the payment.
      LOG.warn("Bank response could not be processed: {}", e.getMessage());
      throw new BankUnavailableException("Bank response could not be processed");
    }
  }

  private HttpEntity<Object> bankRequest(PostPaymentRequest request) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    BankPaymentBody body =
        new BankPaymentBody(
            request.cardNumber(),
            request.expiryDate(),
            request.currency(),
            request.amount(),
            request.cvv());
    return new HttpEntity<>(body, headers);
  }

  /** Wire format expected by the bank simulator (snake_case fields). */
  record BankPaymentBody(
      String card_number, String expiry_date, String currency, Integer amount, String cvv) {}

  /** Wire format returned by the bank simulator. */
  public record BankResponse(boolean authorized, String authorization_code) {}
}
