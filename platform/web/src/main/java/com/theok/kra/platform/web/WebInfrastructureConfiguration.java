package com.theok.kra.platform.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Explicit application-composition entry point for reusable MVC infrastructure. */
@Configuration(proxyBeanMethods = false)
@Import({ApiExceptionHandler.class, DefaultApiSecurityConfiguration.class})
public class WebInfrastructureConfiguration {}
