package io.github.milczekt1.chassis.test.observability;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolutionException;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * JUnit 5 extension that injects {@link TraceVerifier} into test methods.
 * <p>
 * Creates a TraceVerifier instance that can be used to assert on
 * distributed tracing behavior.
 * </p>
 *
 * <h3>Example Usage:</h3>
 * <pre>
 * {@code
 * @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
 * @AutoConfigureRestTestClient
 * @ExtendWith(TraceVerifierExtension.class)
 * class TracingIT {
 *     @Autowired
 *     RestTestClient restTestClient;
 *
 *     @Test
 *     void testTracing(TraceVerifier traceVerifier) {
 *         HttpHeaders headers = restTestClient.get().uri("/api/test")
 *                 .exchange()
 *                 .returnResult()
 *                 .getResponseHeaders();
 *         traceVerifier.assertResponseHasValidTraceHeaders(headers);
 *
 *         String traceparent = "00-aaaabbbbccccdddd1111222233334444-0011223344556677-01";
 *         traceVerifier.assertTraceIdValid(traceVerifier.extractTraceIdFromTraceparent(traceparent));
 *         traceVerifier.assertSpanIdValid(traceVerifier.extractSpanIdFromTraceparent(traceparent));
 *     }
 * }
 * }
 * </pre>
 */
public class TraceVerifierExtension implements ParameterResolver {

    @Override
    public boolean supportsParameter(
            ParameterContext parameterContext,
            ExtensionContext extensionContext
    ) throws ParameterResolutionException {
        return parameterContext.getParameter().getType() == TraceVerifier.class;
    }

    @Override
    public Object resolveParameter(
            ParameterContext parameterContext,
            ExtensionContext extensionContext
    ) throws ParameterResolutionException {
        return new TraceVerifier();
    }
}
