package com.theok.kra.core.foundation.persistence;

/** Command-side aggregate loading contract; it is not a query projection API. */
@FunctionalInterface
public interface AggregateLoader<ID, A> {
  A load(ID id);
}
