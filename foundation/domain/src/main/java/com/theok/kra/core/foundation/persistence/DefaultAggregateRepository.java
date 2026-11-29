package com.theok.kra.core.foundation.persistence;

/** Thin composition only. It intentionally does not add CRUD, retries, transactions, or mapping. */
public final class DefaultAggregateRepository<ID, A> implements AggregateRepository<ID, A> {
  private final AggregateLoader<ID, A> loader;
  private final AggregatePersister<A> persister;

  public DefaultAggregateRepository(
      AggregateLoader<ID, A> loader, AggregatePersister<A> persister) {
    this.loader = loader;
    this.persister = persister;
  }

  @Override
  public A load(ID id) {
    return loader.load(id);
  }

  @Override
  public A save(A aggregate) {
    return persister.save(aggregate);
  }
}
