package com.theok.kra.shell.payment.commands;

import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;

public sealed interface SubmitPaymentRequestResult
    permits SubmitPaymentRequestResult.Accepted,
        SubmitPaymentRequestResult.Conflict,
        SubmitPaymentRequestResult.Invalid {
  record Accepted(PaymentRequestAcceptance paymentRequest) implements SubmitPaymentRequestResult {}

  record Conflict() implements SubmitPaymentRequestResult {}

  record Invalid(String message) implements SubmitPaymentRequestResult {}
}
