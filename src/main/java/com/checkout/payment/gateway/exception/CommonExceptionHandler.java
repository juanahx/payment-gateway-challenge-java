package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.model.ErrorResponse;
import com.checkout.payment.gateway.model.PaymentRejectionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Maps exceptions to merchant-facing HTTP responses.
 *
 * <p>Status semantics (see DESIGN.md):
 * <ul>
 *   <li>400 — request Rejected by the gateway; the bank was never called. The response
 *       carries status "Rejected" plus <em>all</em> validation violations.</li>
 *   <li>404 — unknown payment id.</li>
 *   <li>409 — idempotency key conflict.</li>
 *   <li>502 — the acquiring bank was unavailable. This is deliberately <em>not</em> a
 *       Declined status: the bank never made a decision, so no payment record is stored and
 *       the merchant must retry rather than treat the payment as failed.</li>
 * </ul>
 */
@ControllerAdvice
public class CommonExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(CommonExceptionHandler.class);

  @ExceptionHandler(EventProcessingException.class)
  public ResponseEntity<ErrorResponse> handleNotFound(EventProcessingException ex) {
    LOG.error("Exception happened", ex);
    return new ResponseEntity<>(new ErrorResponse("Page not found"), HttpStatus.NOT_FOUND);
  }

  @ExceptionHandler(PaymentRejectedException.class)
  public ResponseEntity<PaymentRejectionResponse> handleRejected(PaymentRejectedException ex) {
    LOG.info("Payment rejected: {}", ex.getErrors());
    return new ResponseEntity<>(PaymentRejectionResponse.of(ex.getErrors()), HttpStatus.BAD_REQUEST);
  }

  @ExceptionHandler(BankUnavailableException.class)
  public ResponseEntity<ErrorResponse> handleBankUnavailable(BankUnavailableException ex) {
    LOG.error("Acquiring bank unavailable", ex);
    return new ResponseEntity<>(
        new ErrorResponse(ex.getMessage()), HttpStatus.BAD_GATEWAY);
  }

  @ExceptionHandler(IdempotencyConflictException.class)
  public ResponseEntity<ErrorResponse> handleIdempotencyConflict(IdempotencyConflictException ex) {
    LOG.warn("Idempotency conflict: {}", ex.getMessage());
    return new ResponseEntity<>(new ErrorResponse(ex.getMessage()), HttpStatus.CONFLICT);
  }
}
