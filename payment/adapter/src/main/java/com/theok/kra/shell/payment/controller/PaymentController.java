package com.theok.kra.shell.payment.controller;

import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.core.payment.dto.PaymentRequestSnapshot;
import com.theok.kra.shell.payment.commands.CancelPaymentResult;
import com.theok.kra.shell.payment.commands.InvalidStripeWebhook;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.commands.PaymentWebhookCommands;
import com.theok.kra.shell.payment.commands.SubmitPaymentRequestResult;
import com.theok.kra.shell.payment.queries.PaymentQueries;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("payments")
@RequestMapping("/payment-requests")
public class PaymentController {
  private final PaymentCommands commands;
  private final PaymentQueries queries;
  private final PaymentWebhookCommands webhookCommands;
  private final PaymentOwnerResolver ownerResolver;

  public PaymentController(
      PaymentCommands commands,
      PaymentQueries queries,
      PaymentWebhookCommands webhookCommands,
      PaymentOwnerResolver ownerResolver) {
    this.commands = commands;
    this.queries = queries;
    this.webhookCommands = webhookCommands;
    this.ownerResolver = ownerResolver;
  }

  @PostMapping
  public ResponseEntity<PaymentRequestAcceptance> createRequest(
      @RequestHeader("Idempotency-Key") UUID requestId,
      @Valid @RequestBody CreatePaymentRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    var result =
        commands.submitRequest(
            new PaymentCommands.SubmitRequestSpec(
                ownerResolver.resolve(jwt),
                requestId,
                request.purchaseReference(),
                request.amountMinor(),
                request.currency()));
    return switch (result) {
      case SubmitPaymentRequestResult.Accepted(var accepted) ->
          ResponseEntity.status(HttpStatus.ACCEPTED).body(accepted);
      case SubmitPaymentRequestResult.Conflict ignored ->
          throw new ResponseStatusException(
              HttpStatus.CONFLICT,
              "Idempotency key or purchase reference is already associated with different input");
      case SubmitPaymentRequestResult.Invalid(var message) ->
          throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    };
  }

  @GetMapping("/{paymentRequestId}")
  public PaymentRequestSnapshot requestDetails(
      @PathVariable UUID paymentRequestId, @AuthenticationPrincipal Jwt jwt) {
    var result = queries.requestDetails(ownerResolver.resolve(jwt), paymentRequestId);
    if (result == null)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
    return result;
  }

  @GetMapping("/{paymentRequestId}/setup")
  public ResponseEntity<PaymentRequestSetupResponse> setup(
      @PathVariable UUID paymentRequestId, @AuthenticationPrincipal Jwt jwt) {
    var setup = queries.requestSetup(ownerResolver.resolve(jwt), paymentRequestId);
    if (setup == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
    return switch (setup.status()) {
      case EXPIRED ->
          throw new ResponseStatusException(HttpStatus.GONE, "Payment setup has expired");
      case UNAVAILABLE ->
          throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment setup is unavailable");
      case PENDING ->
          ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).build();
      case AVAILABLE ->
          ResponseEntity.ok()
              .cacheControl(CacheControl.noStore())
              .body(new PaymentRequestSetupResponse(setup.clientSecret()));
    };
  }

  @PostMapping("/{paymentRequestId}/cancellations")
  public ResponseEntity<PaymentRequestSnapshot> cancel(
      @PathVariable UUID paymentRequestId, @AuthenticationPrincipal Jwt jwt) {
    var ownerId = ownerResolver.resolve(jwt);
    return switch (commands.cancel(ownerId, paymentRequestId)) {
      case CancelPaymentResult.Requested ignored ->
          ResponseEntity.status(HttpStatus.ACCEPTED)
              .body(queries.requestDetails(ownerId, paymentRequestId));
      case CancelPaymentResult.AlreadyRequested ignored ->
          ResponseEntity.status(HttpStatus.ACCEPTED)
              .body(queries.requestDetails(ownerId, paymentRequestId));
      case CancelPaymentResult.Terminal ignored ->
          throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment is already terminal");
      case CancelPaymentResult.NotFound ignored ->
          throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
    };
  }

  @PostMapping("/stripe/webhook")
  public ResponseEntity<Void> stripeWebhook(
      @RequestHeader("Stripe-Signature") String signature, @RequestBody String body) {
    try {
      webhookCommands.accept(body, signature);
      return ResponseEntity.ok().build();
    } catch (InvalidStripeWebhook invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Stripe webhook");
    }
  }

  public record CreatePaymentRequest(
      @NotNull UUID purchaseReference, @Positive long amountMinor, @NotNull String currency) {}

  public record PaymentRequestSetupResponse(String clientSecret) {
    @Override
    public String toString() {
      return "PaymentRequestSetupResponse[clientSecret=<redacted>]";
    }
  }
}
