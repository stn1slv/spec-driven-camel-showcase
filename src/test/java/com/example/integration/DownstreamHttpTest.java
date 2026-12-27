package com.example.integration;

import com.example.mapping.ProblemDetail;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.camel.CamelContext;
import org.apache.camel.component.resilience4j.ResilienceProcessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Calls the routes with a real HTTP server as the downstream systems. The circuit breaker wraps the
 * exceptions of the HTTP component, and tests that throw from a mock endpoint do not show this.
 */
// The servlet name must be unique, because the other tests keep their own context in the same JVM.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "camel.servlet.mapping.servlet-name=DownstreamHttpTestServlet",
    "camel.component.servlet.servlet-name=DownstreamHttpTestServlet"
})
public class DownstreamHttpTest {

    private static final String BASE_PRICE = "/api/v1/products/1/base-price";
    private static final String QUOTE = "/api/v1/products/1/localized-quote?targetCurrency=EUR&destinationZip=21000";

    private static final Map<String, Integer> STATUS = new ConcurrentHashMap<>();
    private static HttpServer server;
    private static ExecutorService executor;

    @Autowired
    private CamelContext camelContext;

    @Autowired
    private TestRestTemplate restTemplate;

    @DynamicPropertySource
    static void startDownstream(DynamicPropertyRegistry registry) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        stub(registry, "fakestore", "{\"id\": 1, \"price\": 100.0}");
        stub(registry, "baseprice", "{\"productId\": 1, \"basePrice\": 100.0, \"currency\": \"USD\"}");
        stub(registry, "exchangerate", "{\"base\": \"USD\", \"rates\": {\"EUR\": 0.95}}");
        stub(registry, "shippo", "{\"amount\": \"15.00\", \"estimated_days\": 3}");
        server.start();
    }

    @AfterAll
    static void stopDownstream() {
        server.stop(0);
        executor.shutdownNow();
    }

    @BeforeEach
    void allSystemsAnswer() {
        STATUS.clear();
    }

    @Test
    void testSuccess() {
        assertEquals(200, restTemplate.getForEntity(BASE_PRICE, String.class).getStatusCode().value());
        assertEquals(200, restTemplate.getForEntity(QUOTE, String.class).getStatusCode().value());
    }

    @ParameterizedTest
    @CsvSource({
        "fakestore, 404, 404", "fakestore, 500, 502", "fakestore, 503, 503",
        "baseprice, 404, 404", "exchangerate, 500, 502", "shippo, 422, 422", "shippo, 503, 503"
    })
    void testDownstreamStatus(String system, int downstream, int expected) {
        STATUS.put(system, downstream);

        assertProblem(expected, system);
    }

    @ParameterizedTest
    @CsvSource({"fakestore", "baseprice", "exchangerate", "shippo"})
    void testOpenCircuitBreaker(String system) {
        ResilienceProcessor breaker = camelContext.getProcessor(system, ResilienceProcessor.class);
        breaker.transitionToOpenState();
        try {
            assertProblem(503, system);
        } finally {
            breaker.transitionToCloseState();
        }
    }

    private void assertProblem(int status, String system) {
        ResponseEntity<ProblemDetail> response =
            restTemplate.getForEntity("fakestore".equals(system) ? BASE_PRICE : QUOTE, ProblemDetail.class);

        assertEquals(status, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(status, response.getBody().status());
    }

    private static void stub(DynamicPropertyRegistry registry, String system, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        server.createContext("/" + system, exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(STATUS.getOrDefault(system, 200), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/" + system;
        registry.add("app." + system + ".base-url", () -> url);
    }
}
