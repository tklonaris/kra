package com.theok.kra.platform.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ApiExceptionHandlerTest {
  private final ApiExceptionHandler handler = new ApiExceptionHandler();

  @Test
  void invalidInputReturnsStableBadRequestProblem() {
    var problem = handler.invalidInput(new IllegalArgumentException("Invalid UUID"));
    assertEquals(400, problem.getStatus());
    assertEquals("urn:kra:problem:invalid-request", problem.getType().toString());
    assertEquals("invalid-request", problem.getProperties().get("code"));
  }

  @Test
  void responseStatusPreservesMissingResourceSemantics() {
    var problem =
        handler.responseStatus(
            new ResponseStatusException(HttpStatus.NOT_FOUND, "Voucher not found"));
    assertEquals(404, problem.getStatus());
    assertEquals("urn:kra:problem:resource-not-found", problem.getType().toString());
    assertEquals("Voucher not found", problem.getDetail());
  }

  @Test
  void unexpectedErrorsDoNotExposeExceptionDetails() {
    var problem = handler.internalError(new IllegalStateException("database password leaked"));
    assertEquals(500, problem.getStatus());
    assertEquals("urn:kra:problem:internal-error", problem.getType().toString());
    assertEquals("An unexpected error occurred", problem.getDetail());
  }
}
