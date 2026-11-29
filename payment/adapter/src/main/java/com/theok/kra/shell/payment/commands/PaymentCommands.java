package com.theok.kra.shell.payment.commands;

import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.domain.PaymentRequestRetryResult;
import com.theok.kra.core.payment.domain.PaymentSpec;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestCancellationPersister;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestPersistenceConflict;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestPersister;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestRetryPersister;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("payments")
public class PaymentCommands {
  private final PaymentRequestPersister requests;
  private final PaymentRequestCancellationPersister cancellations;
  private final PaymentRequestRetryPersister retries;

  public PaymentCommands(
      PaymentRequestPersister requests,
      PaymentRequestCancellationPersister cancellations,
      PaymentRequestRetryPersister retries) {
    this.requests = requests;
    this.cancellations = cancellations;
    this.retries = retries;
  }

  @Transactional
  public SubmitPaymentRequestResult submitRequest(SubmitRequestSpec spec) {
    final PaymentSpec paymentSpec;
    try {
      paymentSpec = new PaymentSpec(spec.purchaseReference(), spec.amountMinor(), spec.currency());
    } catch (IllegalArgumentException invalid) {
      return new SubmitPaymentRequestResult.Invalid(invalid.getMessage());
    }
    try {
      return new SubmitPaymentRequestResult.Accepted(
          requests.accept(spec.requestId(), spec.ownerId(), paymentSpec));
    } catch (PaymentRequestPersistenceConflict conflict) {
      return new SubmitPaymentRequestResult.Conflict();
    }
  }

  @Transactional
  public CancelPaymentResult cancel(PaymentOwnerId ownerId, UUID paymentRequestId) {
    return switch (cancellations.requestCancellation(ownerId, paymentRequestId)) {
      case REQUESTED -> new CancelPaymentResult.Requested();
      case ALREADY_REQUESTED -> new CancelPaymentResult.AlreadyRequested();
      case TERMINAL -> new CancelPaymentResult.Terminal();
      case NOT_FOUND -> new CancelPaymentResult.NotFound();
    };
  }

  @Transactional
  public PaymentRequestRetryResult retry(UUID requestId, String subject, String reason) {
    return retries.requestRetry(requestId, subject, reason);
  }

  public record SubmitRequestSpec(
      PaymentOwnerId ownerId,
      UUID requestId,
      UUID purchaseReference,
      long amountMinor,
      String currency) {}
}
