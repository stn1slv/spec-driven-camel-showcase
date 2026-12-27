package com.example.routes;

import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.http.base.HttpOperationFailedException;

/**
 * Handles 4xx responses outside the circuit breaker.
 *
 * <p>A 4xx response, such as 404 for an unknown product, does not mean that the downstream system
 * is down, so it must not open the circuit breaker. The ignore-exception option of Camel does not
 * help here, because it removes the exception and the route continues as after a success.
 */
final class ClientErrors {

  /** HTTP endpoint option that stops 4xx responses from being exceptions. */
  static final String AS_RESPONSE = "&okStatusCodeRange=200-299,400-499";

  private ClientErrors() {
    // Utility class
  }

  /**
   * Fails the exchange if the last response was a 4xx. Use it directly after the circuit breaker.
   */
  static Processor reject(String system) {
    return exchange -> {
      Integer status = exchange.getMessage().getHeader(Exchange.HTTP_RESPONSE_CODE, Integer.class);
      if (status != null && status >= 400) {
        throw new HttpOperationFailedException(system, status, null, null, null, null);
      }
    };
  }
}
