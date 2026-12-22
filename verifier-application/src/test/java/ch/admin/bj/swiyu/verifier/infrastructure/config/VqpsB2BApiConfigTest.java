package ch.admin.bj.swiyu.verifier.infrastructure.config;

import ch.admin.bj.swiyu.verifier.common.config.TrustRegistryProperties;
import ch.admin.bj.swiyu.verifier.service.vqps.VqpsTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.MalformedURLException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for the 401 handling of the TMS B2B API client built by {@link VqpsB2BApiConfig}.
 */
class VqpsB2BApiConfigTest {

    private static final String REJECTED_TOKEN = "rejected-token";
    private static final String NEW_TOKEN = "new-token";

    private final List<ClientRequest> requests = new CopyOnWriteArrayList<>();
    private final AtomicBoolean rejectedResponseReleased = new AtomicBoolean();
    private VqpsTokenService vqpsTokenService;
    private WebClient tmsWebClient;

    @BeforeEach
    void setUp() throws MalformedURLException {
        vqpsTokenService = mock(VqpsTokenService.class);
        when(vqpsTokenService.getAccessToken()).thenReturn(REJECTED_TOKEN);
        when(vqpsTokenService.forceRefreshAccessToken(REJECTED_TOKEN)).thenReturn(NEW_TOKEN);

        var properties = new TrustRegistryProperties();
        properties.setTmsAuthoringUrl(URI.create("https://tms.example.com").toURL());
        var webClient = WebClient.builder().exchangeFunction(this::respond).build();
        tmsWebClient = new VqpsB2BApiConfig(properties, webClient, vqpsTokenService).vqpsB2bApiClient().getWebClient();
    }

    @Test
    void vqpsB2bApiClient_tokenRejectedOnGet_retriesOnceWithTokenReplacingTheRejectedOne() {
        var status = tmsWebClient.get().uri("https://tms.example.com/api/v1/test")
                .exchangeToMono(response -> Mono.just(response.statusCode()))
                .block();

        assertThat(status).isEqualTo(HttpStatus.OK);
        verify(vqpsTokenService).forceRefreshAccessToken(REJECTED_TOKEN);
        assertThat(requests).extracting(request -> request.headers().getFirst(HttpHeaders.AUTHORIZATION))
                .containsExactly("Bearer " + REJECTED_TOKEN, "Bearer " + NEW_TOKEN);
        assertThat(rejectedResponseReleased).isTrue();
    }

    @Test
    void vqpsB2bApiClient_tokenRejectedOnPost_returnsUnauthorizedWithoutRefresh() {
        var status = tmsWebClient.post().uri("https://tms.example.com/api/v1/test")
                .exchangeToMono(response -> Mono.just(response.statusCode()))
                .block();

        assertThat(status).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(vqpsTokenService, never()).forceRefreshAccessToken(any());
        assertThat(requests).hasSize(1);
    }

    private Mono<ClientResponse> respond(ClientRequest request) {
        requests.add(request);
        var authorization = request.headers().getFirst(HttpHeaders.AUTHORIZATION);
        if (("Bearer " + NEW_TOKEN).equals(authorization)) {
            return Mono.just(ClientResponse.create(HttpStatusCode.valueOf(200)).build());
        }
        Flux<DataBuffer> body = Flux.defer(() -> {
            rejectedResponseReleased.set(true);
            return Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(
                    "invalid_token".getBytes(StandardCharsets.UTF_8)));
        });
        return Mono.just(ClientResponse.create(HttpStatusCode.valueOf(401)).body(body).build());
    }
}
