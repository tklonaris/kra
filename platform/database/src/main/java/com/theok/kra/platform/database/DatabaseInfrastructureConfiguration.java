package com.theok.kra.platform.database;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import com.theok.kra.platform.database.json.JooqJsonSupport.JooqJsonConverterProvider;
import javax.sql.DataSource;
import org.jooq.ConverterProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
public class DatabaseInfrastructureConfiguration {
  @Bean
  PlatformTransactionManager transactionManager(DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean
  TransactionalJooqExecutor transactionalJooqExecutor(
      DataSource dataSource, ConverterProvider jooqJsonConverterProvider) {
    return new TransactionalJooqExecutor(dataSource, jooqJsonConverterProvider);
  }

  @Bean
  ObjectMapper objectMapper() {
    return JooqJsonSupport.objectMapper();
  }

  @Bean
  ConverterProvider jooqJsonConverterProvider(ObjectMapper objectMapper) {
    return new JooqJsonConverterProvider(objectMapper);
  }
}
