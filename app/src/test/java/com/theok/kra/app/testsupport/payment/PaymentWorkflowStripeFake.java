package com.theok.kra.app.testsupport.payment;

import static java.util.Objects.requireNonNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.ApiException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Deterministic, in-memory Stripe boundary for payment-worker integration tests. */
public final class PaymentWorkflowStripeFake {
  private final Consumer<PaymentIntent> afterCreate;
  private final Map<String, CreatedIntent> createdByKey = new HashMap<>();
  private final Map<String, CancellationRequest> cancellationsByKey = new HashMap<>();
  private final Map<String, StoredIntent> intentsById = new HashMap<>();
  private long nextIntentNumber;
  private int cancellationCount;
  private int cancellationFailuresRemaining;
  private final V1Services services = mock(V1Services.class);
  private final PaymentIntentService intents = mock(PaymentIntentService.class);
  private final StripeClient client = mock(StripeClient.class);

  public PaymentWorkflowStripeFake() throws StripeException {
    this(null);
  }

  public PaymentWorkflowStripeFake(Consumer<PaymentIntent> afterCreate) throws StripeException {
    this.afterCreate = afterCreate;
    when(client.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    when(intents.create(any(PaymentIntentCreateParams.class), any(RequestOptions.class)))
        .thenAnswer(invocation -> create(invocation.getArgument(0), invocation.getArgument(1)));
    when(intents.retrieve(anyString()))
        .thenAnswer(invocation -> retrieve(invocation.getArgument(0)));
    when(intents.cancel(
            anyString(), any(PaymentIntentCancelParams.class), any(RequestOptions.class)))
        .thenAnswer(
            invocation ->
                cancel(
                    invocation.getArgument(0),
                    invocation.getArgument(1),
                    invocation.getArgument(2)));
  }

  public StripeClient client() {
    return client;
  }

  public synchronized void reset() {
    createdByKey.clear();
    cancellationsByKey.clear();
    intentsById.clear();
    nextIntentNumber = 0;
    cancellationCount = 0;
    cancellationFailuresRemaining = 0;
    clearInvocations(client, services, intents);
  }

  public void markSucceeded(String intentId) {
    setStatus(intentId, "succeeded");
  }

  public void markProcessing(String intentId) {
    setStatus(intentId, "processing");
  }

  public synchronized int createCount() {
    return createdByKey.size();
  }

  public synchronized int cancellationCount() {
    return cancellationCount;
  }

  public synchronized CancellationRequest cancellationRequest(String intentId) {
    return cancellationsByKey.values().stream()
        .filter(request -> request.intentId().equals(intentId))
        .findFirst()
        .orElse(null);
  }

  public synchronized void failNextCancellation() {
    cancellationFailuresRemaining++;
  }

  public synchronized void setAmount(String intentId, long amount) {
    updateIntent(
        intentId,
        intent ->
            new StoredIntent(
                intent.id(),
                intent.clientSecret(),
                amount,
                intent.currency(),
                intent.metadata(),
                intent.status(),
                intent.cancellationReason()));
  }

  public synchronized void setStatus(String intentId, String status) {
    updateIntent(
        intentId,
        intent ->
            new StoredIntent(
                intent.id(),
                intent.clientSecret(),
                intent.amount(),
                intent.currency(),
                intent.metadata(),
                status,
                intent.cancellationReason()));
  }

  private PaymentIntent create(PaymentIntentCreateParams params, RequestOptions options) {
    var key =
        requireNonNull(options.getIdempotencyKey(), "Stripe create must use an idempotency key");
    var metadata =
        params.getMetadata() == null ? Map.<String, String>of() : Map.copyOf(params.getMetadata());
    var fingerprint =
        new CreateParameters(
            params.getAmount(),
            params.getCurrency(),
            params.getCaptureMethod(),
            params.getAllowedPaymentMethodTypes() == null
                ? List.of()
                : List.copyOf(params.getAllowedPaymentMethodTypes()),
            metadata);
    PaymentIntent response;
    boolean created;
    synchronized (this) {
      var existing = createdByKey.get(key);
      if (existing != null) {
        if (!existing.parameters().equals(fingerprint)) {
          throw new IllegalStateException(
              "Stripe idempotency key was reused with different parameters");
        }
        response = requireIntent(existing.intentId()).toPaymentIntent();
        created = false;
      } else {
        var number = ++nextIntentNumber;
        var intent =
            new StoredIntent(
                "pi_test_" + number,
                "pi_test_" + number + "_secret_test",
                params.getAmount(),
                params.getCurrency(),
                metadata,
                "requires_payment_method",
                null);
        createdByKey.put(key, new CreatedIntent(fingerprint, intent.id()));
        intentsById.put(intent.id(), intent);
        response = intent.toPaymentIntent();
        created = true;
      }
    }
    if (created && afterCreate != null) afterCreate.accept(response);
    return response;
  }

  private synchronized PaymentIntent retrieve(String intentId) {
    return requireIntent(intentId).toPaymentIntent();
  }

  private synchronized PaymentIntent cancel(
      String intentId, PaymentIntentCancelParams params, RequestOptions options)
      throws ApiException {
    var key =
        requireNonNull(
            options.getIdempotencyKey(), "Stripe cancellation must use an idempotency key");
    var reason =
        requireNonNull(params.getCancellationReason(), "Stripe cancellation must include a reason");
    if (cancellationFailuresRemaining > 0) {
      cancellationFailuresRemaining--;
      throw new ApiException("temporary cancellation failure", null, null, 500, null);
    }
    var existing = cancellationsByKey.get(key);
    if (existing != null) {
      if (!existing.intentId().equals(intentId) || existing.reason() != reason) {
        throw new IllegalStateException(
            "Stripe cancellation idempotency key was reused with different parameters");
      }
      return requireIntent(intentId).toPaymentIntent();
    }
    var intent = requireIntent(intentId);
    var cancelled =
        new StoredIntent(
            intent.id(),
            intent.clientSecret(),
            intent.amount(),
            intent.currency(),
            intent.metadata(),
            "canceled",
            reason.getValue());
    cancellationsByKey.put(key, new CancellationRequest(intentId, key, reason));
    intentsById.put(intentId, cancelled);
    cancellationCount++;
    return cancelled.toPaymentIntent();
  }

  private void updateIntent(String intentId, UnaryOperator<StoredIntent> update) {
    intentsById.put(intentId, update.apply(requireIntent(intentId)));
  }

  private StoredIntent requireIntent(String intentId) {
    return requireNonNull(
        intentsById.get(intentId), "Unknown test Stripe PaymentIntent " + intentId);
  }

  public record CancellationRequest(
      String intentId,
      String idempotencyKey,
      PaymentIntentCancelParams.CancellationReason reason) {}

  private record CreatedIntent(CreateParameters parameters, String intentId) {}

  private record CreateParameters(
      Long amount,
      String currency,
      PaymentIntentCreateParams.CaptureMethod captureMethod,
      List<PaymentIntentCreateParams.AllowedPaymentMethodType> allowedPaymentMethodTypes,
      Map<String, String> metadata) {}

  private record StoredIntent(
      String id,
      String clientSecret,
      Long amount,
      String currency,
      Map<String, String> metadata,
      String status,
      String cancellationReason) {
    PaymentIntent toPaymentIntent() {
      var intent = new PaymentIntent();
      intent.setId(id);
      intent.setClientSecret(clientSecret);
      intent.setAmount(amount);
      intent.setCurrency(currency);
      intent.setMetadata(metadata);
      intent.setStatus(status);
      intent.setCancellationReason(cancellationReason);
      return intent;
    }
  }
}
