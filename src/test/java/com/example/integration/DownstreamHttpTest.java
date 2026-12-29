package com.example.integration;

import com.example.mapping.ProblemDetail;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
import org.junit.jupiter.params.provider.FieldSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Calls the routes with a real HTTP server as the downstream systems. The circuit breaker wraps the
 * exceptions of the HTTP component, and tests that throw from a mock endpoint do not show this.
 */
// The servlet name must be unique, because the other tests keep their own context in the same JVM.
@AutoConfigureTestRestTemplate
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "camel.servlet.mapping.servlet-name=DownstreamHttpTestServlet",
    "camel.component.servlet.servlet-name=DownstreamHttpTestServlet"
})
public class DownstreamHttpTest {

    private static final String BASE_PRICE = "/api/v1/products/1/base-price";
    private static final String QUOTE = "/api/v1/products/1/localized-quote?targetCurrency=EUR&destinationZip=21000";

    private static final List<String> SYSTEMS = List.of("fakestore", "baseprice", "exchangerate", "shippo");
    private static final Map<String, Integer> STATUS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> CALLS = new ConcurrentHashMap<>();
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
        CALLS.clear();
        for (String system : SYSTEMS) {
            breaker(system).transitionToCloseState();
        }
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
    @FieldSource("SYSTEMS")
    void testServerErrorsOpenCircuitBreaker(String system) {
        STATUS.put(system, 500);
        for (int i = 0; i < 5; i++) {
            assertProblem(502, system);
        }

        assertProblem(503, system);

        assertEquals(5, CALLS.get(system), "an open circuit breaker must not call the system");
    }

    @ParameterizedTest
    @FieldSource("SYSTEMS")
    void testClientErrorsDoNotOpenCircuitBreaker(String system) {
        STATUS.put(system, 404);
        for (int i = 0; i < 10; i++) {
            assertProblem(404, system);
        }

        STATUS.clear();

        assertEquals(200, restTemplate.getForEntity(path(system), String.class).getStatusCode().value());
    }

    private ResilienceProcessor breaker(String system) {
        return camelContext.getProcessor(system, ResilienceProcessor.class);
    }

    private static String path(String system) {
        return "fakestore".equals(system) ? BASE_PRICE : QUOTE;
    }

    private void assertProblem(int status, String system) {
        ResponseEntity<ProblemDetail> response = restTemplate.getForEntity(path(system), ProblemDetail.class);

        assertEquals(status, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(status, response.getBody().status());
    }

    private static void stub(DynamicPropertyRegistry registry, String system, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        server.createContext("/" + system, exchange -> {
            CALLS.merge(system, 1, Integer::sum);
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
