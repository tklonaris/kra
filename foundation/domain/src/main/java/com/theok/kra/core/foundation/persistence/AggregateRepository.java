package com.theok.kra.core.foundation.persistence;

public interface AggregateRepository<ID, A> extends AggregateLoader<ID, A>, AggregatePersister<A> {}
