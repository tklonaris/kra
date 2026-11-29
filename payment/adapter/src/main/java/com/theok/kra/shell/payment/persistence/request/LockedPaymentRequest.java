package com.theok.kra.shell.payment.persistence.request;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.util.UUID;

public record LockedPaymentRequest(
    UUID id, PaymentRequestStatus status, TerminalReason cancellationOrigin) {}
