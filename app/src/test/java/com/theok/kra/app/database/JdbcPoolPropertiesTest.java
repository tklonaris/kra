package com.theok.kra.app.database;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.zaxxer.hikari.HikariConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

class JdbcPoolPropertiesTest {
  @Test
  void poolSafeguardsBindToHikariProperties() throws Exception {
    var environment = new StandardEnvironment();
    var application =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yaml"))
            .getFirst();
    environment.getPropertySources().addFirst(application);
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource("pool-overrides", Map.of("KRA_JDBC_POOL_MAX_SIZE", "7")));
    var names =
        new String[] {
          "spring.datasource.hikari.minimum-idle",
          "spring.datasource.hikari.maximum-pool-size",
          "spring.datasource.hikari.connection-timeout",
          "spring.datasource.hikari.validation-timeout",
          "spring.datasource.hikari.idle-timeout",
          "spring.datasource.hikari.max-lifetime",
          "spring.datasource.hikari.keepalive-time"
        };
    var resolved = new java.util.HashMap<String, Object>();
    for (var name : names) resolved.put(name, environment.getRequiredProperty(name));
    var source =
        ConfigurationPropertySources.from(
            new MapPropertySource("resolved-pool-properties", resolved));
    var config =
        new Binder(source)
            .bind("spring.datasource.hikari", Bindable.of(HikariConfig.class))
            .orElseThrow(() -> new IllegalStateException("Hikari properties did not bind"));

    assertEquals(0, config.getMinimumIdle());
    assertEquals(7, config.getMaximumPoolSize());
    assertEquals(20_000, config.getConnectionTimeout());
    assertEquals(10_000, config.getValidationTimeout());
    assertEquals(180_000, config.getIdleTimeout());
    assertEquals(240_000, config.getMaxLifetime());
    assertEquals(120_000, config.getKeepaliveTime());
    assertEquals(null, config.getConnectionTestQuery());
  }
}
