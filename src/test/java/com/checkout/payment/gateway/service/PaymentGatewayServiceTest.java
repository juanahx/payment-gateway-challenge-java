package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.client.AcquiringBankClient.BankResponse;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.BankUnavailableException;
import com.checkout.payment.gateway.exception.IdempotencyConflictException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentResponse;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Service behaviour contracts, with the bank mocked. The key contract under test: the bank
 * is only called for valid requests, and its three outcomes map to distinct gateway outcomes.
 */
class PaymentGatewayServiceTest {

  private AcquiringBankClient bankClient;
  private PaymentsRepository repository;
  private PaymentGatewayService service;

  @BeforeEach
  void setUp() {
    bankClient = mock(AcquiringBankClient.class);
    repository = mock(PaymentsRepository.class);
    service = new PaymentGatewayService(repository, bankClient, new PaymentRequestValidator());
  }

  private PostPaymentRequest validRequest() {
    return new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 100, "123");
  }

  @Test
  void authorizedBankResponseIsStoredAndReturned() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(true, "auth-code-1"));

    PostPaymentResponse response = service.processPayment(validRequest(), null);

    assertThat(response.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(response.getCardNumberMasked()).isEqualTo("************8877");
    assertThat(response.getCardNumberLastFour()).isEqualTo(8877);
    verify(repository).add(response);
  }

  @Test
  void declinedBankResponseIsStoredAndReturned() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(false, null));

    PostPaymentResponse response = service.processPayment(validRequest(), null);

    assertThat(response.getStatus()).isEqualTo(PaymentStatus.DECLINED);
    verify(repository).add(response);
  }

  @Test
  void invalidRequestIsRejectedWithoutCallingTheBank() {
    PostPaymentRequest invalid = new PostPaymentRequest("abc", 13, 2020, "JPY", -1, "1");

    assertThatThrownBy(() -> service.processPayment(invalid, null))
        .isInstanceOf(PaymentRejectedException.class)
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(PaymentRejectedException.class))
        .extracting(PaymentRejectedException::getErrors)
        .asList()
        .hasSize(6);

    verify(bankClient, never()).submitPayment(any());
    verify(repository, never()).add(any());
  }

  @Test
  void bankUnavailableIsNotInterpretedAsDeclinedAndNothingIsStored() {
    when(bankClient.submitPayment(any())).thenThrow(new BankUnavailableException("bank down"));

    assertThatThrownBy(() -> service.processPayment(validRequest(), null))
        .isInstanceOf(BankUnavailableException.class);

    verify(repository, never()).add(any());
  }

  @Test
  void sentToBankRequestUsesBankWireFormat() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(true, "code"));
    service.processPayment(validRequest(), null);

    ArgumentCaptor<PostPaymentRequest> captor = ArgumentCaptor.forClass(PostPaymentRequest.class);
    verify(bankClient).submitPayment(captor.capture());
    assertThat(captor.getValue().expiryDate()).isEqualTo("12/2030"); // zero-padded MM/YYYY
  }

  @Test
  void idempotencyKeyReplayReturnsOriginalResponseWithoutCallingBankTwice() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(true, "code"));

    PostPaymentResponse first = service.processPayment(validRequest(), "key-1");
    PostPaymentResponse second = service.processPayment(validRequest(), "key-1");

    verify(bankClient, org.mockito.Mockito.times(1)).submitPayment(any());
    assertThat(second).isSameAs(first);
  }

  @Test
  void sameIdempotencyKeyWithDifferentPayloadIsRejected() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(true, "code"));
    service.processPayment(validRequest(), "key-1");

    PostPaymentRequest differentPayload =
        new PostPaymentRequest("2222405343248877", 12, 2030, "GBP", 999, "123");

    assertThatThrownBy(() -> service.processPayment(differentPayload, "key-1"))
        .isInstanceOf(IdempotencyConflictException.class);
  }

  @Test
  void differentKeysAreIndependentPayments() {
    when(bankClient.submitPayment(any())).thenReturn(new BankResponse(true, "code"));

    PostPaymentResponse first = service.processPayment(validRequest(), "key-1");
    PostPaymentResponse second = service.processPayment(validRequest(), "key-2");

    verify(bankClient, org.mockito.Mockito.times(2)).submitPayment(any());
    assertThat(second.getId()).isNotEqualTo(first.getId());
  }

  @Test
  void bankUnavailableReleasesIdempotencyKeySoRetryCanProceed() {
    when(bankClient.submitPayment(any()))
        .thenThrow(new BankUnavailableException("bank down"))
        .thenReturn(new BankResponse(true, "code"));

    assertThatThrownBy(() -> service.processPayment(validRequest(), "key-9"))
        .isInstanceOf(BankUnavailableException.class);

    // The merchant was told to retry (502) — the retry must actually be allowed through.
    PostPaymentResponse retry = service.processPayment(validRequest(), "key-9");
    assertThat(retry.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
    verify(bankClient, org.mockito.Mockito.times(2)).submitPayment(any());
  }

  @Test
  void concurrentRetryWhileFirstIsInFlightGets409ThenReplaysAfterCompletion() throws Exception {
    // Deterministic two-thread race: the first request's bank call is held open by a
    // latch, so the second request with the same key arrives while the first is
    // genuinely in flight.
    CountDownLatch bankGate = new CountDownLatch(1);
    AtomicReference<PostPaymentResponse> firstResult = new AtomicReference<>();
    when(bankClient.submitPayment(any())).thenAnswer(inv -> {
      bankGate.await(5, TimeUnit.SECONDS);
      return new BankResponse(true, "code");
    });

    Thread first = new Thread(() -> firstResult.set(service.processPayment(validRequest(), "race-key")));
    first.start();
    Thread.sleep(300); // let the first request claim the key and block at the bank

    // Second merchant retry while the first is still at the bank → in-flight 409
    assertThatThrownBy(() -> service.processPayment(validRequest(), "race-key"))
        .isInstanceOf(IdempotencyConflictException.class);

    // First completes; now a third retry replays the original response
    bankGate.countDown();
    first.join(5000);
    PostPaymentResponse replay = service.processPayment(validRequest(), "race-key");

    verify(bankClient, org.mockito.Mockito.times(1)).submitPayment(any());
    assertThat(replay).isSameAs(firstResult.get());
  }

  @Test
  void getPaymentByIdReturnsStoredPayment() {
    PostPaymentResponse stored = new PostPaymentResponse();
    stored.setId(UUID.randomUUID());
    stored.setStatus(PaymentStatus.AUTHORIZED);
    when(repository.get(stored.getId())).thenReturn(Optional.of(stored));

    assertThat(service.getPaymentById(stored.getId())).isSameAs(stored);
  }

  @Test
  void getPaymentByIdWithUnknownIdThrowsNotFound() {
    when(repository.get(any())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.getPaymentById(UUID.randomUUID()))
        .isInstanceOf(com.checkout.payment.gateway.exception.EventProcessingException.class);
  }
}
