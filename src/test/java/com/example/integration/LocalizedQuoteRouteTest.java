package com.example.integration;

import com.example.mapping.LocalizedQuoteRecords.LocalizedOrderQuote;
import com.example.mapping.ProblemDetail;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import org.apache.camel.EndpointInject;
import org.apache.camel.component.mock.MockEndpoint;
import org.apache.camel.component.resilience4j.ResilienceProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;
import org.apache.camel.http.base.HttpOperationFailedException;

import static org.junit.jupiter.api.Assertions.*;

public class LocalizedQuoteRouteTest extends BaseIntegrationTest {

    @EndpointInject("mock:base-price")
    private MockEndpoint mockBasePrice;

    @EndpointInject("mock:exchange-rate")
    private MockEndpoint mockExchangeRate;

    @EndpointInject("mock:shippo")
    private MockEndpoint mockShippo;

    @BeforeEach
    public void setup() throws Exception {
        mockBasePrice.reset();
        mockExchangeRate.reset();
        mockShippo.reset();
        for (String id : new String[] {"baseprice", "exchangerate", "shippo"}) {
            camelContext.getProcessor(id, ResilienceProcessor.class).transitionToCloseState();
        }
    }

    @Test
    public void testHappyPath() throws Exception {
        expectCalls(1);
        mockBasePrice.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"productId\": 1, \"basePrice\": 100.0, \"currency\": \"USD\"}"));
        mockExchangeRate.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"base\": \"USD\", \"rates\": {\"EUR\": 0.95}}"));
        mockShippo.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"amount\": \"15.00\", \"estimated_days\": 3}"));

        ResponseEntity<LocalizedOrderQuote> response = restTemplate.getForEntity("/api/v1/products/1/localized-quote?targetCurrency=EUR&destinationZip=21000", LocalizedOrderQuote.class);

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(1, response.getBody().productId());
        assertEquals(95.0f, response.getBody().convertedPrice());
        assertEquals("EUR", response.getBody().currency());
        assertEquals(15.0f, response.getBody().shippingCost());
        assertEquals(3, response.getBody().estimatedDays());
        MockEndpoint.assertIsSatisfied(mockBasePrice, mockExchangeRate, mockShippo);
    }

    @Test
    public void testBadRequestInvalidCurrency() throws Exception {
        expectCalls(0);
        ResponseEntity<ProblemDetail> response = restTemplate.getForEntity("/api/v1/products/1/localized-quote?targetCurrency=euro&destinationZip=21000", ProblemDetail.class);

        assertEquals(400, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(400, response.getBody().status());
        MockEndpoint.assertIsSatisfied(mockBasePrice, mockExchangeRate, mockShippo);
    }

    @Test
    public void testDownstreamFailure() throws Exception {
        mockBasePrice.whenAnyExchangeReceived(e -> {
            throw new HttpOperationFailedException("http://baseprice", 500, "Server Error", null, null, "");
        });
        mockExchangeRate.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"base\": \"USD\", \"rates\": {\"EUR\": 0.95}}"));
        mockShippo.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"amount\": \"15.00\", \"estimated_days\": 3}"));

        ResponseEntity<ProblemDetail> response = restTemplate.getForEntity("/api/v1/products/1/localized-quote?targetCurrency=EUR&destinationZip=21000", ProblemDetail.class);

        assertEquals(502, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(502, response.getBody().status());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    public void testBadRequestNonPositiveProductId(int productId) throws Exception {
        expectCalls(0);

        assertProblem(400, get(productId, "EUR", "21000"));

        MockEndpoint.assertIsSatisfied(mockBasePrice, mockExchangeRate, mockShippo);
    }

    @Test
    public void testUnsupportedCurrency() {
        stubSuccess();

        assertProblem(422, get(1, "XYZ", "21000"));
    }

    @Test
    public void testZipIsEscapedInShippoRequest() throws Exception {
        stubSuccess();
        String zip = "1\",\"x\":\"y";
        mockShippo.expectedMessageCount(1);

        assertEquals(200, get(1, "EUR", zip, LocalizedOrderQuote.class).getStatusCode().value());

        mockShippo.assertIsSatisfied();
        JsonNode sent = new ObjectMapper().readTree(
            mockShippo.getReceivedExchanges().get(0).getIn().getBody(String.class));
        assertEquals(1, sent.path("address_to").size());
        assertEquals(zip, sent.path("address_to").path("zip").asText());
    }

    @ParameterizedTest
    @CsvSource({"400, 400", "404, 404", "422, 422", "500, 502", "503, 503", "504, 504"})
    public void testDownstreamStatusMapping(int downstream, int expected) {
        for (MockEndpoint mock : new MockEndpoint[] {mockBasePrice, mockExchangeRate, mockShippo}) {
            stubSuccess();
            mock.whenAnyExchangeReceived(e -> {
                throw new HttpOperationFailedException("http://downstream", downstream, "Error", null, null, "");
            });

            assertProblem(expected, get(1, "EUR", "21000"));
        }
    }

    @Test
    public void testDownstreamTimeout() {
        stubSuccess();
        mockShippo.whenAnyExchangeReceived(e -> {
            throw new SocketTimeoutException("Read timed out");
        });

        assertProblem(504, get(1, "EUR", "21000"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"amount\": \"abc\", \"estimated_days\": 3}", "{\"amount\": \"15.00\"}", "not json", ""})
    public void testMalformedShippoResponse(String body) {
        stubSuccess();
        mockShippo.whenAnyExchangeReceived(e -> e.getMessage().setBody(body));

        assertMalformed(get(1, "EUR", "21000"));
    }

    @Test
    public void testMalformedBasePriceAndExchangeRateResponse() {
        stubSuccess();
        mockBasePrice.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"productId\": 1}"));
        assertMalformed(get(1, "EUR", "21000"));

        stubSuccess();
        mockExchangeRate.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"base\": \"USD\"}"));
        assertMalformed(get(1, "EUR", "21000"));
    }

    private void expectCalls(int count) {
        mockBasePrice.expectedMessageCount(count);
        mockExchangeRate.expectedMessageCount(count);
        mockShippo.expectedMessageCount(count);
    }

    private void stubSuccess() {
        mockBasePrice.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"productId\": 1, \"basePrice\": 100.0, \"currency\": \"USD\"}"));
        mockExchangeRate.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"base\": \"USD\", \"rates\": {\"EUR\": 0.95}}"));
        mockShippo.whenAnyExchangeReceived(e -> e.getMessage().setBody("{\"amount\": \"15.00\", \"estimated_days\": 3}"));
    }

    private ResponseEntity<ProblemDetail> get(int productId, String currency, String zip) {
        return get(productId, currency, zip, ProblemDetail.class);
    }

    private <T> ResponseEntity<T> get(int productId, String currency, String zip, Class<T> type) {
        return restTemplate.getForEntity("/api/v1/products/{id}/localized-quote?targetCurrency={currency}&destinationZip={zip}",
            type, productId, currency, zip);
    }

    private static void assertProblem(int status, ResponseEntity<ProblemDetail> response) {
        assertEquals(status, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(status, response.getBody().status());
    }

    private static void assertMalformed(ResponseEntity<ProblemDetail> response) {
        assertProblem(500, response);
        assertEquals("Malformed Downstream Response", response.getBody().title());
        assertEquals("A downstream service returned an unusable response", response.getBody().detail());
    }
}
