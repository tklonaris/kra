package com.theok.kra.app.testsupport.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;

/** Repository-owned operational files used by integration tests. */
public final class InfrastructureFiles {
  private InfrastructureFiles() {}

  public static Path postgresBootstrapSql() {
    return repositoryFile("infrastructure/postgres/bootstrap.sql");
  }

  public static Path debeziumConfiguration() {
    return repositoryFile("infrastructure/debezium/application.properties");
  }

  private static Path repositoryFile(String relativePath) {
    for (var directory = Path.of("").toAbsolutePath();
        directory != null;
        directory = directory.getParent()) {
      var candidate = directory.resolve(relativePath);
      if (Files.isRegularFile(candidate)) return candidate;
    }
    throw new IllegalStateException("Repository file not found: " + relativePath);
  }
}
