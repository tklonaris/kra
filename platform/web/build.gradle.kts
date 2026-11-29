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
  api("org.springframework.boot:spring-boot-starter-webmvc")
  implementation("org.springframework.boot:spring-boot-starter-security")
  implementation("jakarta.validation:jakarta.validation-api")

  testImplementation("org.junit.jupiter:junit-jupiter")
}
