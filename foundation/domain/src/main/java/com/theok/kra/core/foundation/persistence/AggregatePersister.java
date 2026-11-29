package com.theok.kra.core.foundation.persistence;

/** Command-side persistence contract. Implementations return assigned IDs and versions. */
@FunctionalInterface
public interface AggregatePersister<A> {
  A save(A aggregate);
}
