package com.theok.kra.shell.payment.commands;

public final class InvalidStripeWebhook extends RuntimeException {
  public InvalidStripeWebhook() {
    super("Invalid Stripe webhook", null, false, false);
  }
}
