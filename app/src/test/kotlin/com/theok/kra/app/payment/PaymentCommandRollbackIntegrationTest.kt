package com.theok.kra.app.payment

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.kotlinModule
import com.theok.kra.app.testsupport.payment.PaymentApplicationFixture
import com.theok.kra.platform.database.json.JooqJsonSupport
import com.theok.kra.shell.payment.commands.PaymentCommands
import com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_OUTBOX
import com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST
import com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST_LIFECYCLE_EVENT
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.runBlocking
import org.jooq.Table
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.testcontainers.DockerClientFactory
import reactor.core.publisher.Flux

/** Confirms an unexpected persistence exception rolls back the complete payment command. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class PaymentCommandRollbackIntegrationTest {
  private val fixture =
      PaymentApplicationFixture(
          additionalApplicationSource = UnexpectedPersistenceFailureConfiguration::class.java,
      )

  @BeforeAll
  fun startApplication() {
    assumeTrue(DockerClientFactory.instance().isDockerAvailable, "requires Docker")
    fixture.start()
  }

  @AfterAll fun stopApplication() = fixture.close()

  @Test
  fun `unexpected failure after request insertion rolls back every write`() = runBlocking {
    fixture.database.reset()
    (fixture.objectMapper as FailingObjectMapper).failOnObjectNode = true
    val spec =
        PaymentCommands.SubmitRequestSpec(
            fixture.paymentOwner,
            UUID.randomUUID(),
            UUID.randomUUID(),
            100,
            "AUD",
        )

    assertFailsWith<IllegalArgumentException> { fixture.commands.submitRequest(spec) }

    assertEquals(0, rowCount(PAYMENT_REQUEST))
    assertEquals(0, rowCount(PAYMENT_REQUEST_LIFECYCLE_EVENT))
    assertEquals(0, rowCount(PAYMENT_OUTBOX))
  }

  private suspend fun rowCount(table: Table<*>): Int =
      fixture.jooq.execute { dsl ->
        Flux.from(dsl.selectCount().from(table)).map { it.value1() }.single().awaitSingle()
      }
}

@TestConfiguration(proxyBeanMethods = false)
internal class UnexpectedPersistenceFailureConfiguration {
  @Bean @Primary fun failingObjectMapper(): ObjectMapper = FailingObjectMapper()
}

internal class FailingObjectMapper : ObjectMapper() {
  var failOnObjectNode: Boolean = false

  init {
    registerModule(kotlinModule())
    registerModule(JavaTimeModule())
    registerModule(JooqJsonSupport.jacksonModule())
  }

  override fun createObjectNode(): ObjectNode {
    if (failOnObjectNode) throw IllegalArgumentException("simulated persistence failure")
    return super.createObjectNode()
  }
}
