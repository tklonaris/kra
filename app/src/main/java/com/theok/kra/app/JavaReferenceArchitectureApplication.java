package com.theok.kra.app;

import com.theok.kra.platform.database.DatabaseInfrastructureConfiguration;
import com.theok.kra.platform.web.WebInfrastructureConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication(scanBasePackages = "com.theok.kra.shell")
@Import({
  DatabaseInfrastructureConfiguration.class,
  WebInfrastructureConfiguration.class,
  LiquibaseMigrationConfiguration.class
})
public class JavaReferenceArchitectureApplication {
  public static void main(String[] args) {
    SpringApplication.run(JavaReferenceArchitectureApplication.class, args);
  }
}
