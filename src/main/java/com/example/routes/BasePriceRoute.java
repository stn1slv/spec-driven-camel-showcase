package com.example.routes;

import com.example.api.AppConfig;
import com.example.mapping.ProblemDetail;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.concurrent.TimeoutException;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.stereotype.Component;

/**
 * Route for retrieving base product prices with local error handling.
 */
@Component
public class BasePriceRoute extends RouteBuilder {

  private final AppConfig appConfig;

  public BasePriceRoute(AppConfig appConfig) {
    this.appConfig = appConfig;
  }

  @Override
  public void configure() throws Exception {
    // Local error handling for connectivity issues, taking precedence over global config.
    onException(SocketTimeoutException.class, TimeoutException.class)
        .handled(true)
        .process(problem(504, "Gateway Timeout", "/problems/gateway-timeout",
            "Timeout waiting for downstream response"));

    onException(ConnectException.class, CallNotPermittedException.class)
        .handled(true)
        .process(problem(503, "Service Unavailable", "/problems/service-unavailable",
            "Downstream service is temporarily unavailable"));

    from("direct:base-price-route")
        .routeId("base-price-route")
        .routeConfigurationId("global-error")
        .process(exchange -> {
          Integer productId = exchange.getIn().getHeader("productId", Integer.class);
          if (productId == null || productId <= 0) {
            throw new IllegalArgumentException("Invalid product ID");
          }
        })
        .setProperty("originalUri", header(Exchange.HTTP_URI))
        .removeHeaders("CamelHttp*")
        .removeHeader("Accept-Encoding")
        .circuitBreaker().id("fakestore").inheritErrorHandler(true)
          .toD(appConfig.fakestore().baseUrl() + "/products/${header.productId}"
              + "?connectionTimeout=5000&socketTimeout=5000" + ClientErrors.AS_RESPONSE)
          .convertBodyTo(String.class)
        .end()
        .process(ClientErrors.reject("fakestore"))
        .unmarshal().json()
        .to("jsonata:mapping/base-price.jsonata")
        .removeHeader("Content-Encoding")
        .removeHeader("Transfer-Encoding")
        .removeHeader("Server");
  }

  private static Processor problem(int statusCode, String title, String type, String detail) {
    return exchange -> {
      String uriStr = (String) exchange.getProperty("originalUri");
      if (uriStr == null) {
        uriStr = exchange.getIn().getHeader(Exchange.HTTP_URI, String.class);
      }
      URI uri = (uriStr != null) ? URI.create(uriStr) : null;

      exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, statusCode);
      exchange.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/problem+json");
      exchange.getMessage().setBody(
          new ProblemDetail(URI.create(type), title, statusCode, detail, uri));
    };
  }
}
