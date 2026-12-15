package ch.admin.bj.swiyu.verifier.infrastructure.webhook;

import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEvent;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.logstash.logback.util.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

@Service
@Slf4j
public class WebhookEventProcessor {

    private final WebhookProperties webhookProperties;
    private final CallbackEventRepository callbackEventRepository;
    private final WebClient webClient;
    private final WebhookRequestAuthenticator webhookRequestAuthenticator;

    public WebhookEventProcessor(WebhookProperties webhookProperties,
                                 CallbackEventRepository callbackEventRepository,
                                 @Qualifier("webhookWebClient") WebClient webClient,
                                 WebhookRequestAuthenticator webhookRequestAuthenticator) {
        this.webhookProperties = webhookProperties;
        this.callbackEventRepository = callbackEventRepository;
        this.webClient = webClient;
        this.webhookRequestAuthenticator = webhookRequestAuthenticator;
    }

    private static void logDeliveryFailure(String callbackUri, Exception e) {
        // Note: If delivery failed we will keep retrying to send the message ad-infinitum.
        // This is intended behaviour as we have to guarantee an at-least-once delivery.
        log.warn("Callback to {} failed with status code with message {}", callbackUri, e.getMessage());
    }

    /**
     * Periodically processes all pending callback events and sends them to the configured callback URI.
     * Events are deleted from the database after successful delivery.
     * Failed deliveries are retried on the next scheduled execution to guarantee at-least-once delivery.
     */
    @Scheduled(initialDelay = 0, fixedDelayString = "${webhook.callback-interval}")
    @Transactional
    public void triggerProcessCallback() {
        if (StringUtils.isBlank(webhookProperties.getCallbackUri())) {
            // No Callback URI defined; We do not need to do callbacks
            return;
        }

        var events = callbackEventRepository.findAll();
        if (!events.isEmpty()) {
            log.debug("Processing {} pending callback event(s)", events.size());
        }

        events.forEach(this::processCallbackEvent);
    }

    private void processCallbackEvent(CallbackEvent event) {
        var callbackUri = webhookProperties.getCallbackUri();
        try {
            sendCallbackEvent(event, callbackUri);
        } catch (WebClientResponseException.Unauthorized unauthorized) {
            // The cached credentials were rejected by the receiver (e.g. revoked token).
            // Discard them and retry once with freshly obtained credentials.
            log.info("Callback event {} to {} was rejected with 401 Unauthorized. Retrying once with refreshed credentials.",
                    event.getId(), callbackUri);
            webhookRequestAuthenticator.onUnauthorized();
            try {
                sendCallbackEvent(event, callbackUri);
            } catch (WebClientException | WebhookAuthenticationException e) {
                logDeliveryFailure(callbackUri, e);
            }
        } catch (WebClientException | WebhookAuthenticationException e) {
            logDeliveryFailure(callbackUri, e);
        }
    }

    private void sendCallbackEvent(CallbackEvent event, String callbackUri) {
        var request = webhookRequestAuthenticator.authenticate(
                webClient.post()
                        .uri(callbackUri)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(CallbackMapper.toWebhookCallbackDto(event)));

        request
                .retrieve()
                .toBodilessEntity()
                .block();

        callbackEventRepository.delete(event);
        log.debug("Successfully sent callback event {} to {}", event.getId(), callbackUri);
    }
}