plugins {
  java
  alias(libs.plugins.spring.boot)
}

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

dependencies {
  implementation(project(":voucher-adapter"))
  implementation(project(":payment-adapter"))
  implementation(project(":platform-database"))
  implementation(project(":platform-web"))
  implementation("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-actuator")
  implementation("org.liquibase:liquibase-core")
  runtimeOnly("org.postgresql:postgresql")

  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
  testImplementation(libs.archunit.junit5)
  testImplementation(libs.testcontainers.postgres)
  testImplementation(libs.stripe.java)
  testImplementation(libs.temporal.sdk)
  testImplementation("com.rabbitmq:amqp-client")
  testImplementation("org.springframework.boot:spring-boot-starter-amqp")
  testImplementation("org.junit.jupiter:junit-jupiter")
}
