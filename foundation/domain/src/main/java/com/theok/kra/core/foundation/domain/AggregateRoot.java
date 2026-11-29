package com.theok.kra.core.foundation.domain;

/** A root owns its identity without prescribing a backing persistence entity. */
public interface AggregateRoot<ID> extends Entity<ID> {
  default AggregateIdentifier<ID> identifier() {
    var version = versionOrNull();
    return new AggregateIdentifier<>(requireId(), version == null ? 0 : version);
  }
}
