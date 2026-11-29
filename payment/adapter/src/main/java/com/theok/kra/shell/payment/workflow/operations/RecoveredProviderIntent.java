package com.theok.kra.shell.payment.workflow.operations;

public record RecoveredProviderIntent(
    String stripeEventId,
    String intentId,
    String providerStatus,
    String providerCancellationReason) {}
