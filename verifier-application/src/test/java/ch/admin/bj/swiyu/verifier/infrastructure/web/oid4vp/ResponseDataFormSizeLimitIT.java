package ch.admin.bj.swiyu.verifier.infrastructure.web.oid4vp;

import ch.admin.bj.swiyu.verifier.PostgreSQLContainerInitializer;
import ch.admin.bj.swiyu.verifier.common.config.ApplicationProperties;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.util.unit.DataSize;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED_VALUE;

/**
 * Verifies the size limit for form-encoded bodies sent by the wallet to the response-data endpoint.
 * <p>
 * Form parameters are parsed by Tomcat, which MockMvc bypasses, so the application is started on a real embedded
 * server here. The bodies are made of random base64url characters: they cannot be compressed in transit and need no
 * URL encoding, so the server receives exactly the intended number of bytes.
 * <p>
 * Once a body is rejected, Tomcat reads at most {@code server.tomcat.max-swallow-size} (2 MiB by default) of the
 * remaining body and then closes the connection, so a client that is still sending may see a connection reset
 * instead of the response. This test lifts that limit so the client reliably receives the HTTP 413 response.
 * <p>
 * All requests use an unknown request id: a body that is parsed reaches the controller and is answered with HTTP 400
 * "Management entity not found", which shows that the size check passed.
 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.tomcat.max-swallow-size=-1")
@Testcontainers
@ContextConfiguration(initializers = PostgreSQLContainerInitializer.class)
class ResponseDataFormSizeLimitIT {

    /**
     * Tomcat's built-in form size limit, which used to apply to the response-data endpoint.
     */
    private static final int TOMCAT_DEFAULT_FORM_POST_SIZE = 2 * 1024 * 1024;

    /**
     * Allowance for the parts of a JWE response other than the ciphertext (header, encrypted key, IV, tag) and for
     * the parameter name.
     */
    private static final int JWE_OVERHEAD = 10_000;

    private static final String RESPONSE_PARAMETER = "response=";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    @LocalServerPort
    private int port;

    @Value("${server.tomcat.max-http-form-post-size}")
    private String maxFormPostSize;

    @Autowired
    private ApplicationProperties applicationProperties;

    /**
     * A body just above Tomcat's built-in 2 MiB form limit must be parsed instead of failing with HTTP 500.
     * <p>
     * Expected: HTTP 400 for the unknown request id, i.e. the body reached the controller.
     */
    @Test
    void givenFormBodyAboveTomcatDefaultLimit_whenPostResponseData_thenBodyIsParsed() throws Exception {
        // GIVEN
        var body = formBodyOfSize(TOMCAT_DEFAULT_FORM_POST_SIZE + 1_000_000);

        // WHEN
        var response = postResponseData(body);

        // THEN
        assertRequestObjectNotFound(response);
    }

    /**
     * An encrypted response carrying a ciphertext of the maximum accepted length
     * ({@code MAX_COMPRESSED_CIPHER_TEXT_LENGTH}) must fit into the form size limit, so the two limits stay
     * consistent.
     * <p>
     * Expected: HTTP 400 for the unknown request id, i.e. the body reached the controller.
     */
    @Test
    void givenFormBodyWithMaximumCipherTextLength_whenPostResponseData_thenBodyIsParsed() throws Exception {
        // GIVEN
        var body = formBodyOfSize(applicationProperties.getMaxCompressedCipherTextLength() + JWE_OVERHEAD);

        // WHEN
        var response = postResponseData(body);

        // THEN
        assertRequestObjectNotFound(response);
    }

    /**
     * A body one byte above the configured form size limit ({@code MAX_FORM_POST_SIZE}) is rejected before it is
     * parsed.
     * <p>
     * Expected: HTTP 413 with the usual JSON error body instead of HTTP 500.
     */
    @Test
    void givenFormBodyAboveConfiguredLimit_whenPostResponseData_thenPayloadTooLarge() throws Exception {
        // GIVEN
        var body = formBodyOfSize(DataSize.parse(maxFormPostSize).toBytes() + 1);

        // WHEN
        var response = postResponseData(body);

        // THEN
        assertThat(response.statusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE.value());
        assertThat(JsonPath.<String>read(response.body(), "$.error_description"))
                .isEqualTo("The request body exceeds the maximum allowed size");
    }

    private HttpResponse<String> postResponseData(String body) throws IOException, InterruptedException {
        var uri = URI.create("http://localhost:%d%s".formatted(port,
                AbstractVerificationControllerIT.RESPONSE_DATA_URI_FORMAT.formatted(UUID.randomUUID())));
        var request = HttpRequest.newBuilder(uri)
                .header("Content-Type", APPLICATION_FORM_URLENCODED_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void assertRequestObjectNotFound(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(JsonPath.<String>read(response.body(), "$.error_description"))
                .startsWith("Management entity not found");
    }

    /**
     * Creates a form body with a single {@code response} parameter whose encoded size is exactly {@code size} bytes.
     */
    private static String formBodyOfSize(long size) {
        var valueLength = Math.toIntExact(size - RESPONSE_PARAMETER.length());
        // 3 random bytes encode to 4 base64url characters
        var randomBytes = new byte[valueLength / 4 * 3 + 3];
        RANDOM.nextBytes(randomBytes);
        var value = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes).substring(0, valueLength);
        return RESPONSE_PARAMETER + value;
    }
}
