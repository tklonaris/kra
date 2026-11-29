plugins {
  `java-library`
}

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

dependencies {
  testImplementation("org.junit.jupiter:junit-jupiter")
}
