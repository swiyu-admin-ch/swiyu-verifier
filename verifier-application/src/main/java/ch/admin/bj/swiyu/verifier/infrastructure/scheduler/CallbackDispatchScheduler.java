package ch.admin.bj.swiyu.verifier.infrastructure.scheduler;

import ch.admin.bj.swiyu.verifier.common.config.WebhookProperties;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEvent;
import ch.admin.bj.swiyu.verifier.domain.callback.CallbackEventRepository;
import ch.admin.bj.swiyu.verifier.service.callback.CallbackMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.UUID;

/**
 * Sends the pending callback events to the configured webhook endpoint.
 *
 * <p>Events are sent oldest first. Each event is locked, sent and deleted in its own short transaction, so it is
 * marked as delivered as soon as the endpoint has accepted it: a failure later in the round (lost database
 * session, crash, ...) no longer causes events that were already delivered to be sent again. The row lock
 * ({@code SKIP LOCKED}) keeps several instances from sending the same event at the same time.</p>
 *
 * <p>If the endpoint answers with an HTTP error status, the event is kept for the next round and the round
 * continues. If the endpoint cannot be reached (connection refused, dropped or timed out), the round stops: the
 * remaining events are kept for the next round instead of each waiting for a timeout, and younger events do not
 * overtake older ones. Delivery is at-least-once, so receivers must be able to handle duplicates.</p>
 */
@Service
@Slf4j
public class CallbackDispatchScheduler {

    private final WebhookProperties webhookProperties;
    private final CallbackEventRepository callbackEventRepository;
    private final WebClient webClient;
    private final TransactionTemplate eventTransaction;

    public CallbackDispatchScheduler(WebhookProperties webhookProperties,
                                     CallbackEventRepository callbackEventRepository,
                                     WebClient webClient,
                                     PlatformTransactionManager transactionManager) {
        this.webhookProperties = webhookProperties;
        this.callbackEventRepository = callbackEventRepository;
        this.webClient = webClient;
        this.eventTransaction = new TransactionTemplate(transactionManager);
        this.eventTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Runs one dispatch round over all pending callback events in timestamp order.
     */
    @Scheduled(initialDelay = 0, fixedDelayString = "${webhook.callback-interval}")
    public void triggerProcessCallback() {
        if (StringUtils.isBlank(webhookProperties.getCallbackUri())) {
            // No Callback URI defined; We do not need to do callbacks
            return;
        }

        var eventIds = callbackEventRepository.findAllIdsOrderByTimestamp();
        for (int i = 0; i < eventIds.size(); i++) {
            var eventId = eventIds.get(i);
            var result = eventTransaction.execute(status -> deliver(eventId));
            if (result == DeliveryResult.ENDPOINT_UNREACHABLE) {
                log.warn("Stopping callback round: endpoint {} is not reachable, {} event(s) remain queued",
                        webhookProperties.getCallbackUri(), eventIds.size() - i);
                return;
            }
        }
    }

    /**
     * Sends a single event and deletes it once the endpoint has accepted it. Runs in its own transaction, which
     * holds the row lock while the event is being sent.
     */
    private DeliveryResult deliver(UUID eventId) {
        var event = callbackEventRepository.findByIdForDelivery(eventId);
        if (event.isEmpty()) {
            // Already delivered, or another instance is delivering it right now
            return DeliveryResult.SKIPPED;
        }
        try {
            send(event.get());
        } catch (WebClientResponseException e) {
            // Note; If delivery failed we will keep retrying to send the message ad-infinitum.
            // This is intended behaviour as we have to guarantee an at-least-once delivery.
            log.error(
                    "Callback to {} for event {} failed with status code {} with message {}",
                    webhookProperties.getCallbackUri(),
                    eventId,
                    e.getStatusCode(),
                    e.getMessage()
            );
            return DeliveryResult.REJECTED;
        } catch (WebClientRequestException e) {
            // Connection level failures (refused, closed channel, timeout, ...). Keep the event for retry.
            log.error(
                    "Callback to {} for event {} failed due to an I/O error: {}",
                    webhookProperties.getCallbackUri(),
                    eventId,
                    e.getMessage()
            );
            return DeliveryResult.ENDPOINT_UNREACHABLE;
        }
        callbackEventRepository.delete(event.get());
        return DeliveryResult.DELIVERED;
    }

    private void send(CallbackEvent event) {
        var request = webClient.post().uri(webhookProperties.getCallbackUri());
        var authHeader = webhookProperties.getApiKeyHeader();
        if (!StringUtils.isBlank(authHeader)) {
            request = request.header(authHeader, webhookProperties.getApiKeyValue());
        }
        request
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(CallbackMapper.toWebhookCallbackDto(event))
                .retrieve()
                .toBodilessEntity()
                .block();
    }

    private enum DeliveryResult {
        DELIVERED,
        REJECTED,
        SKIPPED,
        ENDPOINT_UNREACHABLE
    }
}
