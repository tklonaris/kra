package com.theok.kra.core.voucher.domain;

public enum RejectionReason {
  CAPACITY_EXHAUSTED,
  VOUCHER_NOT_FOUND,
  IDEMPOTENCY_CONFLICT
}
