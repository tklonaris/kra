package com.theok.kra.platform.web;

import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Maps exceptional HTTP failures to the API's stable problem-response contract. */
@RestControllerAdvice
public class ApiExceptionHandler {
  private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail invalidRequest(HttpMessageNotReadableException exception) {
    return problem(
        HttpStatus.BAD_REQUEST, "invalid-request", "Invalid request", "Request input is invalid");
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    HandlerMethodValidationException.class,
    ConstraintViolationException.class,
    MissingRequestHeaderException.class,
    MethodArgumentTypeMismatchException.class
  })
  ProblemDetail invalidInput(Exception exception) {
    return problem(
        HttpStatus.BAD_REQUEST, "invalid-request", "Invalid request", "Request input is invalid");
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ProblemDetail missingResource(NoResourceFoundException exception) {
    return problem(
        HttpStatus.NOT_FOUND, "resource-not-found", "Resource not found", "Resource not found");
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ProblemDetail unsupportedMethod(HttpRequestMethodNotSupportedException exception) {
    return problem(
        HttpStatus.METHOD_NOT_ALLOWED,
        "request-failed",
        "Request failed",
        "HTTP method is not supported");
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ProblemDetail unsupportedMediaType(HttpMediaTypeNotSupportedException exception) {
    return problem(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        "request-failed",
        "Request failed",
        "Content type is not supported");
  }

  @ExceptionHandler(ResponseStatusException.class)
  ProblemDetail responseStatus(ResponseStatusException exception) {
    var status = exception.getStatusCode();
    var notFound = status.value() == HttpStatus.NOT_FOUND.value();
    return problem(
        status,
        notFound ? "resource-not-found" : "request-failed",
        notFound ? "Resource not found" : "Request failed",
        exception.getReason() == null
            ? "The request could not be completed"
            : exception.getReason());
  }

  @ExceptionHandler(Exception.class)
  ProblemDetail internalError(Exception exception) {
    LOGGER.error("Unhandled API exception", exception);
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "internal-error",
        "Internal server error",
        "An unexpected error occurred");
  }

  private ProblemDetail problem(HttpStatusCode status, String code, String title, String detail) {
    var problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(URI.create("urn:kra:problem:" + code));
    problem.setTitle(title);
    problem.setProperty("code", code);
    return problem;
  }
}
