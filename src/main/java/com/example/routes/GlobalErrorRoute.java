package com.example.routes;

import com.example.mapping.ProblemDetail;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.concurrent.TimeoutException;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteConfigurationBuilder;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Global fallback error handling using named RouteConfiguration.
 */
@Component
public class GlobalErrorRoute extends RouteConfigurationBuilder {

  private static final Logger LOG = LoggerFactory.getLogger(GlobalErrorRoute.class);

  @Override
  public void configuration() throws Exception {
    routeConfiguration("global-error")
        .onException(Exception.class)
        .handled(true)
        .process(exchange -> {
          Exception cause = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);

          // Find the most relevant exception in the cause chain. The circuit breaker wraps the
          // exceptions of the HTTP component, so the caught exception is often not the original.
          HttpOperationFailedException httpErr = null;
          IllegalArgumentException validationErr = null;
          SocketTimeoutException socketTimeoutErr = null;
          TimeoutException concurrentTimeoutErr = null;
          ConnectException connectErr = null;
          CallNotPermittedException circuitOpenErr = null;
          Exception malformedErr = null;

          Throwable current = cause;
          while (current != null) {
            if (current instanceof HttpOperationFailedException) {
              httpErr = (HttpOperationFailedException) current;
            }
            if (current instanceof IllegalArgumentException) {
              validationErr = (IllegalArgumentException) current;
            }
            if (current instanceof SocketTimeoutException) {
              socketTimeoutErr = (SocketTimeoutException) current;
            }
            if (current instanceof TimeoutException) {
              concurrentTimeoutErr = (TimeoutException) current;
            }
            if (current instanceof ConnectException) {
              connectErr = (ConnectException) current;
            }
            if (current instanceof CallNotPermittedException) {
              circuitOpenErr = (CallNotPermittedException) current;
            }
            if (current instanceof MalformedResponseException
                || current instanceof JsonProcessingException) {
              malformedErr = (Exception) current;
            }
            current = current.getCause();
          }

          int statusCode = 500;
          String title = "Internal Server Error";
          String detail = "Unexpected error";
          String type = "/problems/internal-server-error";

          if (malformedErr != null) {
            title = "Malformed Downstream Response";
            detail = "A downstream service returned an unusable response";
            type = "/problems/malformed-downstream-response";
            LOG.warn("Request rejected, malformed downstream response: {}",
                describe(malformedErr));
          } else if (validationErr != null) {
            statusCode = 400;
            title = "Bad Request";
            detail = validationErr.getMessage();
            type = "/problems/bad-request";
          } else if (httpErr != null) {
            statusCode = mapDownstreamStatus(httpErr.getStatusCode());
            title = "Downstream Error";
            type = "/problems/downstream-error";
            detail = "Downstream error: " + httpErr.getMessage();
          } else if (socketTimeoutErr != null || concurrentTimeoutErr != null) {
            statusCode = 504;
            title = "Gateway Timeout";
            detail = "Timeout waiting for downstream response";
            type = "/problems/gateway-timeout";
          } else if (connectErr != null || circuitOpenErr != null) {
            statusCode = 503;
            title = "Service Unavailable";
            detail = "Downstream service is unavailable";
            type = "/problems/service-unavailable";
          } else {
            LOG.error("Unexpected error", cause);
          }

          String uriStr = exchange.getIn().getHeader(Exchange.HTTP_URI, String.class);
          URI uri = (uriStr != null) ? URI.create(uriStr) : null;

          exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, statusCode);
          ProblemDetail problem = new ProblemDetail(
              URI.create(type),
              title,
              statusCode,
              detail,
              uri
          );
          exchange.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/problem+json");
          exchange.getMessage().setBody(problem);
        });
  }

  /**
   * Keeps the statuses that the API contract documents. All others become 502.
   */
  private static int mapDownstreamStatus(int status) {
    return switch (status) {
      case 400, 404, 422, 503, 504 -> status;
      default -> 502;
    };
  }

  /**
   * Describes the error without the text of Jackson, which can contain parts of the payload.
   */
  private static String describe(Exception error) {
    return error instanceof JsonProcessingException
        ? error.getClass().getSimpleName() : error.getMessage();
  }
}
