package com.theok.kra.app;

import java.sql.DriverManager;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Applies application-owned schema changes before the HTTP server and feature workers start. */
@Configuration(proxyBeanMethods = false)
public class LiquibaseMigrationConfiguration {
  @Bean
  InitializingBean applicationSchemaMigrator(Environment environment) {
    return () -> {
      if (!environment.getProperty("spring.liquibase.enabled", Boolean.class, true)) return;
      try (var connection =
          DriverManager.getConnection(
              environment.getRequiredProperty("spring.liquibase.url"),
              environment.getRequiredProperty("spring.liquibase.user"),
              environment.getRequiredProperty("spring.liquibase.password"))) {
        var database =
            DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
        database.setDefaultSchemaName(
            environment.getProperty("spring.liquibase.default-schema", "kra"));
        try (var liquibase =
            new Liquibase(
                "db/changelog/app-master.yaml", new ClassLoaderResourceAccessor(), database)) {
          liquibase.update(new Contexts(), new LabelExpression());
        }
      }
    };
  }
}
