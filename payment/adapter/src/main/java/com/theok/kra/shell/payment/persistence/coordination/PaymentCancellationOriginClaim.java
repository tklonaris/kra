package com.theok.kra.shell.payment.persistence.coordination;

/** Durable authorization result for a cancellation attempt against one known provider intent. */
public sealed interface PaymentCancellationOriginClaim
    permits PaymentCancellationOriginClaim.Claimed,
        PaymentCancellationOriginClaim.AlreadyClaimedAndActive,
        PaymentCancellationOriginClaim.NoLongerEligible,
        PaymentCancellationOriginClaim.ConflictingOrigin {
  record Claimed() implements PaymentCancellationOriginClaim {}

  record AlreadyClaimedAndActive() implements PaymentCancellationOriginClaim {}

  record NoLongerEligible() implements PaymentCancellationOriginClaim {}

  record ConflictingOrigin() implements PaymentCancellationOriginClaim {}
}
