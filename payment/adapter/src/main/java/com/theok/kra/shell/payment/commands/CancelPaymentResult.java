package com.theok.kra.shell.payment.commands;

public sealed interface CancelPaymentResult
    permits CancelPaymentResult.Requested,
        CancelPaymentResult.AlreadyRequested,
        CancelPaymentResult.Terminal,
        CancelPaymentResult.NotFound {
  record Requested() implements CancelPaymentResult {}

  record AlreadyRequested() implements CancelPaymentResult {}

  record Terminal() implements CancelPaymentResult {}

  record NotFound() implements CancelPaymentResult {}
}
