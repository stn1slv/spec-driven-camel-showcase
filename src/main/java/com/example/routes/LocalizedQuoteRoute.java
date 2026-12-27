package com.example.routes;

import com.example.api.AppConfig;
import com.example.mapping.LocalizedQuoteRecords.BasePriceResponse;
import com.example.mapping.LocalizedQuoteRecords.ExchangeRateResponse;
import com.example.mapping.LocalizedQuoteRecords.LocalizedOrderQuote;
import com.example.mapping.LocalizedQuoteRecords.ShippingQuoteResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.apache.camel.AggregationStrategy;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.springframework.stereotype.Component;

/**
 * Route for generating localized product quotes using JSONata for transformation.
 */
@Component
public class LocalizedQuoteRoute extends RouteBuilder {

  private final AppConfig appConfig;
  private final ObjectMapper objectMapper = new ObjectMapper();

  public LocalizedQuoteRoute(AppConfig appConfig) {
    this.appConfig = appConfig;
  }

  @Override
  public void configure() throws Exception {
    from("direct:localized-quote")
        .routeId("localized-quote-route")
        .routeConfigurationId("global-error")
        .process(exchange -> {
          String targetCurrency = exchange.getIn().getHeader("targetCurrency", String.class);
          String destinationZip = exchange.getIn().getHeader("destinationZip", String.class);
          Integer productId = exchange.getIn().getHeader("productId", Integer.class);

          if (productId == null || productId <= 0) {
            throw new IllegalArgumentException("productId must be a positive integer");
          }
          if (targetCurrency == null || !targetCurrency.matches("^[A-Z]{3}$")) {
            throw new IllegalArgumentException("targetCurrency must be a valid 3-letter code");
          }
          if (destinationZip == null || destinationZip.trim().isEmpty()) {
            throw new IllegalArgumentException("destinationZip is required");
          }
        })
        .removeHeaders("CamelHttp*")
        .removeHeader("Accept-Encoding")
        .multicast(new QuoteAggregationStrategy())
        .parallelProcessing()
        .timeout(10000)
        .shareUnitOfWork()
        .stopOnException()
        .to("direct:call-base-price", "direct:call-exchange-rate", "direct:call-shippo")
        .end()
        .process(exchange -> {
          @SuppressWarnings("unchecked")
          Map<String, Object> results = exchange.getIn().getBody(Map.class);
          if (results == null
              || !results.keySet().containsAll(Set.of("basePrice", "exchangeRate", "shipping"))) {
            // Failed calls stop the multicast, so a result is missing only after its timeout.
            throw new TimeoutException("Not all downstream services answered in time");
          }
          ExchangeRateResponse exchangeRate = (ExchangeRateResponse) results.get("exchangeRate");
          String targetCurrency = (String) results.get("targetCurrency");

          if (!exchangeRate.rates().containsKey(targetCurrency)) {
            throw new HttpOperationFailedException("http://exchangerate", 422,
                "Unsupported currency", null, null, "");
          }

          // Convert the Map of POJOs to a pure Map tree for JSONata
          Map<String, Object> jsonTree = objectMapper.convertValue(results,
              new TypeReference<Map<String, Object>>() {});
          exchange.getIn().setBody(jsonTree);
        })
        .to("jsonata:mapping/localized-quote.jsonata")
        .unmarshal().json(org.apache.camel.model.dataformat.JsonLibrary.Jackson,
            LocalizedOrderQuote.class)
        .removeHeaders("*", "CamelHttpResponseCode");

    from("direct:call-base-price")
        .routeId("call-base-price")
        .routeConfigurationId("global-error")
        .setHeader(Exchange.HTTP_METHOD, constant("GET"))
        .circuitBreaker().id("baseprice").inheritErrorHandler(true)
          .resilience4jConfiguration().throwExceptionWhenHalfOpenOrOpenState(true).end()
          .toD(appConfig.baseprice().baseUrl()
              + "/v1/products/${header.productId}/base-price"
              + "?connectionTimeout=5000&socketTimeout=5000")
          .convertBodyTo(String.class)
          .unmarshal().json(org.apache.camel.model.dataformat.JsonLibrary.Jackson,
              BasePriceResponse.class)
          .process(LocalizedQuoteRoute::checkBasePrice)
        .end();

    from("direct:call-exchange-rate")
        .routeId("call-exchange-rate")
        .routeConfigurationId("global-error")
        .setHeader(Exchange.HTTP_METHOD, constant("GET"))
        .circuitBreaker().id("exchangerate").inheritErrorHandler(true)
          .resilience4jConfiguration().throwExceptionWhenHalfOpenOrOpenState(true).end()
          .toD(appConfig.exchangerate().baseUrl()
              + "/v4/latest/USD?connectionTimeout=5000&socketTimeout=5000")
          .convertBodyTo(String.class)
          .unmarshal().json(org.apache.camel.model.dataformat.JsonLibrary.Jackson,
              ExchangeRateResponse.class)
          .process(LocalizedQuoteRoute::checkExchangeRate)
        .end();

    from("direct:call-shippo")
        .routeId("call-shippo")
        .routeConfigurationId("global-error")
        .setHeader(Exchange.HTTP_METHOD, constant("POST"))
        .process(exchange -> {
          String zip = exchange.getIn().getHeader("destinationZip", String.class);
          exchange.getIn().setBody(
              objectMapper.writeValueAsString(Map.of("address_to", Map.of("zip", zip))));
          exchange.getIn().setHeader(Exchange.CONTENT_TYPE, "application/json");
        })
        .circuitBreaker().id("shippo").inheritErrorHandler(true)
          .resilience4jConfiguration().throwExceptionWhenHalfOpenOrOpenState(true).end()
          .toD(appConfig.shippo().baseUrl()
              + "/shipments/?connectionTimeout=5000&socketTimeout=5000")
          .convertBodyTo(String.class)
          .unmarshal().json(org.apache.camel.model.dataformat.JsonLibrary.Jackson,
              ShippingQuoteResponse.class)
          .process(LocalizedQuoteRoute::checkShippingQuote)
        .end();
  }

  private static void checkBasePrice(Exchange exchange) {
    BasePriceResponse response = exchange.getIn().getBody(BasePriceResponse.class);
    if (response == null || response.productId() == null || response.basePrice() == null) {
      throw new MalformedResponseException("Base Price: productId or basePrice is missing");
    }
  }

  private static void checkExchangeRate(Exchange exchange) {
    ExchangeRateResponse response = exchange.getIn().getBody(ExchangeRateResponse.class);
    if (response == null || response.rates() == null) {
      throw new MalformedResponseException("ExchangeRate: rates is missing");
    }
  }

  private static void checkShippingQuote(Exchange exchange) {
    ShippingQuoteResponse response = exchange.getIn().getBody(ShippingQuoteResponse.class);
    if (response == null || response.amount() == null || response.estimatedDays() == null) {
      throw new MalformedResponseException("Shippo: amount or estimated_days is missing");
    }
    if (!response.amount().matches("\\d+(\\.\\d+)?")) {
      throw new MalformedResponseException("Shippo: amount is not a number");
    }
  }

  private static class QuoteAggregationStrategy implements AggregationStrategy {
    @Override
    public Exchange aggregate(Exchange oldExchange, Exchange newExchange) {
      Object body = newExchange.getIn().getBody();
      Map<String, Object> results;

      if (oldExchange == null) {
        results = new HashMap<>();
        results.put("targetCurrency", newExchange.getIn().getHeader("targetCurrency"));
        oldExchange = newExchange;
      } else {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = oldExchange.getIn().getBody(Map.class);
        results = map;
      }

      if (body instanceof BasePriceResponse) {
        results.put("basePrice", body);
      } else if (body instanceof ExchangeRateResponse) {
        results.put("exchangeRate", body);
      } else if (body instanceof ShippingQuoteResponse) {
        results.put("shipping", body);
      }

      oldExchange.getIn().setBody(results);
      return oldExchange;
    }
  }
}
