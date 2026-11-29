package com.theok.kra.core.foundation.domain;

/** Minimal identity and optimistic-version contract for a domain entity. */
public interface Entity<ID> {
  ID idOrNull();

  Long versionOrNull();

  default ID requireId() {
    var id = idOrNull();
    if (id == null) {
      throw new IllegalStateException("Entity ID has not been assigned");
    }
    return id;
  }
}
