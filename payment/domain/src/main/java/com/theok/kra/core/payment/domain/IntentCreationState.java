package com.theok.kra.core.payment.domain;

public enum IntentCreationState {
  NOT_STARTED,
  ATTEMPTING,
  KNOWN,
  UNCERTAIN;

  public boolean mayHaveUnrecordedProviderIntent() {
    return this == ATTEMPTING || this == UNCERTAIN;
  }
}
