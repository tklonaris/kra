plugins {
  `java-library`
}

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

dependencies {
  api(
      platform(
          "org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}",
      ),
  )
  api("org.springframework.boot:spring-boot-starter-jdbc")
  api("org.jooq:jooq:${libs.versions.jooq.get()}")
  api("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
  compileOnly("jakarta.xml.bind:jakarta.xml.bind-api")

  testImplementation("org.junit.jupiter:junit-jupiter")

  runtimeOnly("org.postgresql:postgresql")
}

// Compatibility entry point required by the project contract. The Voucher adapter owns the
// migration resources and generated table model; platform-database owns only reusable database
// infrastructure.
tasks.register("dbGenerateJooq") {
  group = "database"
  description = "Verifies jOOQ types owned by feature adapters."
  dependsOn(":voucher-adapter:dbGenerateJooq", ":payment-adapter:dbGenerateJooq")
}
