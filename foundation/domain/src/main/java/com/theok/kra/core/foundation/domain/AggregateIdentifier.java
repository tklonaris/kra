package com.theok.kra.core.foundation.domain;

import static java.util.Objects.requireNonNull;

/** Immutable aggregate identity and optimistic-lock version. */
public record AggregateIdentifier<ID>(ID id, long version) {
  public AggregateIdentifier {
    requireNonNull(id, "id");
    if (version < 0) {
      throw new IllegalArgumentException("Aggregate version must not be negative");
    }
  }

  public AggregateIdentifier(ID id) {
    this(id, 0);
  }
}
