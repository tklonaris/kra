package com.theok.kra.platform.database;

import java.sql.SQLException;
import javax.sql.DataSource;
import org.jooq.ConverterProvider;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.springframework.jdbc.datasource.DataSourceUtils;

/**
 * Runs jOOQ against Spring's transaction-bound JDBC connection.
 *
 * <p>Every statement is executed synchronously inside {@link #execute(JooqWork)}, so a declarative
 * {@code @Transactional} boundary and jOOQ use the same database transaction.
 */
public final class TransactionalJooqExecutor {
  private final DataSource dataSource;
  private final ConverterProvider converterProvider;

  public TransactionalJooqExecutor(DataSource dataSource, ConverterProvider converterProvider) {
    this.dataSource = dataSource;
    this.converterProvider = converterProvider;
  }

  public <T> T execute(JooqWork<T> work) {
    var connection = DataSourceUtils.getConnection(dataSource);
    try {
      var dsl = DSL.using(connection, SQLDialect.POSTGRES);
      dsl.configuration().set(converterProvider);
      dsl.configuration()
          .set(
              new ExecuteListener() {
                @Override
                public void executeStart(ExecuteContext context) {
                  try {
                    DataSourceUtils.applyTransactionTimeout(context.statement(), dataSource);
                  } catch (SQLException exception) {
                    throw new org.jooq.exception.DataAccessException(
                        "Could not apply transaction timeout to jOOQ statement", exception);
                  }
                }
              });
      return work.apply(dsl);
    } finally {
      DataSourceUtils.releaseConnection(connection, dataSource);
    }
  }

  @FunctionalInterface
  public interface JooqWork<T> {
    T apply(DSLContext dsl);
  }
}
