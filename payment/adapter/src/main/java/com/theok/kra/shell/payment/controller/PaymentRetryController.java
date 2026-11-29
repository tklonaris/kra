package com.theok.kra.shell.payment.controller;

import com.theok.kra.shell.payment.commands.PaymentCommands;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("payments")
@RequestMapping("/internal/payment-requests")
public class PaymentRetryController {
  private final PaymentCommands commands;

  public PaymentRetryController(PaymentCommands commands) {
    this.commands = commands;
  }

  @PostMapping("/{paymentRequestId}/retries")
  public ResponseEntity<Void> retry(
      @PathVariable UUID paymentRequestId,
      @Valid @RequestBody PaymentRetryRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    if (jwt == null || jwt.getSubject() == null) {
      throw new IllegalStateException("Authenticated JWT subject is required");
    }
    return switch (commands.retry(paymentRequestId, jwt.getSubject(), request.reason())) {
      case ACCEPTED -> ResponseEntity.accepted().build();
      case NOT_FOUND ->
          throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment request not found");
      case NOT_ELIGIBLE ->
          throw new ResponseStatusException(
              HttpStatus.CONFLICT, "Payment request is not eligible for retry");
    };
  }

  public record PaymentRetryRequest(@Size(max = 512) String reason) {}
}
