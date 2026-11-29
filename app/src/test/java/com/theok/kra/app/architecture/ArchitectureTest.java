package com.theok.kra.app.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

class ArchitectureTest {
  private final com.tngtech.archunit.core.domain.JavaClasses classes =
      new ClassFileImporter().importPackages("com.theok.kra");

  @Test
  void functionalCoreDoesNotDependOnInfrastructureOrFrameworks() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.core..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework..",
            "org.jooq..",
            "io.r2dbc..",
            "io.temporal..",
            "com.rabbitmq..",
            "com.stripe..",
            "com.fasterxml.jackson..",
            "tools.jackson..",
            "reactor..",
            "kotlinx.coroutines..")
        .check(classes);
  }

  @Test
  void domainModelsDoNotDependOnDtos() {
    noClasses()
        .that()
        .resideInAPackage("com.theok.kra.core..domain..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("com.theok.kra.core..dto..")
        .check(classes);
  }

  @Test
  void functionalCoreDoesNotDependOnImperativeArchitecture() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.core..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.platform..", "com.theok.kra.shell..", "com.theok.kra.app..")
        .check(classes);
  }

  @Test
  void sharedPlatformDoesNotDependOnApplicationOrFeatureCode() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.platform..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("com.theok.kra.core..", "com.theok.kra.shell..", "com.theok.kra.app..")
        .check(classes);
  }

  @Test
  void featureAdaptersDoNotDependOnEachOther() {
    slices().matching("com.theok.kra.shell.(*)..").should().notDependOnEachOther().check(classes);
  }

  @Test
  void featureAdaptersDoNotDependOnApplication() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("com.theok.kra.app..")
        .check(classes);
  }

  @Test
  void productionCodeDoesNotUseR2dbcOrReactor() {
    noClasses()
        .that()
        .resideInAnyPackage(
            "com.theok.kra.shell..", "com.theok.kra.platform..", "com.theok.kra.app..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("io.r2dbc..", "reactor.core..")
        .check(classes);
  }

  @Test
  void controllersDoNotDependOnPersistenceOrTransactions() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..controller..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.shell..persistence..",
            "com.theok.kra.platform.database..",
            "com.theok.kra.shell..generated.jooq..",
            "org.jooq..",
            "org.springframework.transaction..")
        .check(classes);
  }

  @Test
  void persistenceDoesNotDependOnControllers() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..persistence..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("com.theok.kra.shell..controller..")
        .check(classes);
  }

  @Test
  void persistenceDoesNotDependOnHigherFeatureLayers() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..persistence..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.shell..commands..",
            "com.theok.kra.shell..queries..",
            "com.theok.kra.shell..workflow..",
            "com.theok.kra.shell..messaging..")
        .check(classes);
  }

  @Test
  void controllersUseCommandsAndQueriesWithoutFeatureOrchestration() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..controller..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.shell..configuration..",
            "com.theok.kra.shell..crypto..",
            "com.theok.kra.shell..workflow..",
            "com.theok.kra.shell..messaging..")
        .check(classes);
  }

  @Test
  void queriesDoNotDependOnCommandsOrPersistence() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..queries..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("com.theok.kra.shell..commands..", "com.theok.kra.shell..persistence..")
        .check(classes);
  }

  @Test
  void commandsDoNotDependOnReadOrAsyncOrchestration() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..commands..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.shell..controller..",
            "com.theok.kra.shell..queries..",
            "com.theok.kra.shell..workflow..",
            "com.theok.kra.shell..messaging..")
        .check(classes);
  }

  @Test
  void queriesDoNotDependOnAsyncOrchestration() {
    noClasses()
        .that()
        .resideInAnyPackage("com.theok.kra.shell..queries..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "com.theok.kra.shell..controller..",
            "com.theok.kra.shell..workflow..",
            "com.theok.kra.shell..messaging..")
        .check(classes);
  }

  @Test
  void featureOrchestrationDoesNotDependOnJooqOrGeneratedTables() {
    noClasses()
        .that()
        .resideInAnyPackage(
            "..shell..commands..",
            "..shell..controller..",
            "..shell..messaging..",
            "..shell..workflow..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage("org.jooq..", "..generated.jooq..")
        .check(classes);
  }
}
