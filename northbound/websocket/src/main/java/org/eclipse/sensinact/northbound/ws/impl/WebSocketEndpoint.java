/*********************************************************************
* Copyright (c) 2025 Contributors to the Eclipse Foundation.
*
* This program and the accompanying materials are made
* available under the terms of the Eclipse Public License 2.0
* which is available at https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*
* Contributors:
*   Kentyou - initial implementation
**********************************************************************/
package org.eclipse.sensinact.northbound.ws.impl;

import static java.util.stream.Collectors.toMap;
import static org.eclipse.sensinact.filters.resource.selector.api.ResourceSelectorFilterFactory.RESOURCE_SELECTOR_FILTER;
import static org.eclipse.sensinact.northbound.query.dto.query.QuerySnapshotDTO.SnapshotLinkOption.FULL;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.jetty.websocket.api.Frame;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.StatusCode;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketConnect;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketFrame;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.eclipse.sensinact.core.notification.LifecycleNotification;
import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.eclipse.sensinact.core.notification.ResourceNotification;
import org.eclipse.sensinact.core.notification.TopicUtils;
import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceValueFilter;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.northbound.query.api.AbstractQueryDTO;
import org.eclipse.sensinact.northbound.query.api.AbstractResultDTO;
import org.eclipse.sensinact.northbound.query.api.IQueryHandler;
import org.eclipse.sensinact.northbound.query.api.StatusException;
import org.eclipse.sensinact.northbound.query.dto.SensinactPath;
import org.eclipse.sensinact.northbound.query.dto.notification.AbstractResultNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ErrorResultNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceDataNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceLifecycleNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResultResourceNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResultSnapshotNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.SnapshotUpdateNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySubscribeDTO.SubscriptionType;
import org.eclipse.sensinact.northbound.query.dto.query.QueryUnsubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ErrorResultDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultSubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultUnsubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.SnapshotProviderDTO;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SnapshotUpdate;
import org.eclipse.sensinact.northbound.ws.impl.OutboundMessageQueue.OfferResult;
import org.osgi.util.promise.Deferred;
import org.osgi.util.promise.Promise;
import org.osgi.util.promise.PromiseFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Websocket endpoint
 */
@WebSocket(idleTimeout = 0)
public class WebSocketEndpoint {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketEndpoint.class);

    private static final String DATA_PREFIX = "DATA/";

    /**
     * Default maximum number of messages waiting to be sent to a client before it
     * is disconnected
     */
    static final int DEFAULT_MAX_QUEUED_MESSAGES = 10_000;

    /**
     * Default maximum number of characters waiting to be sent to a client before
     * it is disconnected
     */
    static final long DEFAULT_MAX_QUEUED_CHARACTERS = 8L * 1024 * 1024;

    /**
     * JSON mapper
     */
    private final ObjectMapper mapper = JsonMapper.builder()
            .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, false).build();

    /**
     * Current WebSocket session
     */
    private final AtomicReference<Session> wsSession = new AtomicReference<>();

    /**
     * Current user session
     */
    private final SensiNactSession userSession;

    /**
     * Parent socket pool
     */
    private final WebSocketCreator pool;

    /**
     * Query handler
     */
    private final IQueryHandler queryHandler;

    /**
     * Active subscriptions
     */
    private final Set<String> subscriptions = Collections.newSetFromMap(new ConcurrentHashMap<>());

    /**
     * Activity check in progress flag
     */
    private final AtomicReference<Deferred<Boolean>> activityCheckInProgress = new AtomicReference<>();

    /**
     * Activity check ping payload
     */
    private final byte[] pingPayload = "liveness-check".getBytes();

    /**
     * Messages waiting to be sent to the client, so that event delivery never
     * waits for the network
     */
    private final OutboundMessageQueue outbound;

    /**
     * Maximum number of messages waiting to be sent before the client is
     * disconnected
     */
    private final int maxQueuedMessages;

    /**
     * Maximum number of characters waiting to be sent before the client is
     * disconnected
     */
    private final long maxQueuedCharacters;

    /**
     * Creates an endpoint with the default outbound queue limits
     *
     * @param pool             WebSocket connections pool
     * @param sensiNactSession User session manager
     * @param queryHandler     Query handler
     */
    public WebSocketEndpoint(final WebSocketCreator pool, final SensiNactSession sensiNactSession,
            final IQueryHandler queryHandler) {
        this(pool, sensiNactSession, queryHandler, DEFAULT_MAX_QUEUED_MESSAGES, DEFAULT_MAX_QUEUED_CHARACTERS);
    }

    /**
     * @param pool                WebSocket connections pool
     * @param sensiNactSession    User session manager
     * @param queryHandler        Query handler
     * @param maxQueuedMessages   Maximum number of messages waiting to be sent
     *                            before the client is disconnected
     * @param maxQueuedCharacters Maximum number of characters waiting to be sent
     *                            before the client is disconnected
     */
    public WebSocketEndpoint(final WebSocketCreator pool, final SensiNactSession sensiNactSession,
            final IQueryHandler queryHandler, final int maxQueuedMessages, final long maxQueuedCharacters) {
        this.pool = pool;
        this.userSession = sensiNactSession;
        this.queryHandler = queryHandler;
        this.maxQueuedMessages = maxQueuedMessages;
        this.maxQueuedCharacters = maxQueuedCharacters;
        this.outbound = new OutboundMessageQueue(maxQueuedMessages, maxQueuedCharacters);
    }

    /**
     * {@return the sensiNact session ID}
     */
    public String getSessionId() {
        return this.userSession.getSessionId();
    }

    /**
     * Explicit WebSocket closure
     */
    public void close() {
        final Session ws = release();
        if (ws != null && ws.isOpen()) {
            // Close websocket session
            try {
                ws.close();
            } catch (Throwable t) {
                logger.error("Error closing WebSocket: {}", t.getMessage(), t);
            }
        }
    }

    /**
     * Disconnects a client that does not read its messages fast enough. The
     * connection is aborted rather than closed, as a close frame would wait
     * behind the unread messages.
     */
    private void disconnectSlowClient(final Session ws) {
        logger.warn(
                "WebSocket client {} of session {} has more than {} messages or {} characters waiting to be sent. Disconnecting it.",
                ws.getRemoteAddress(), getSessionId(), maxQueuedMessages, maxQueuedCharacters);
        if (release() != null) {
            try {
                ws.disconnect();
            } catch (Throwable t) {
                logger.error("Error disconnecting WebSocket: {}", t.getMessage(), t);
            }
        }
    }

    /**
     * Releases the subscriptions and the user session
     *
     * @return the WebSocket session, or null if it was already released
     */
    private synchronized Session release() {
        final Session ws = wsSession.getAndSet(null);
        if (ws == null) {
            return null;
        }

        // Drop the messages not sent yet
        outbound.close();

        // Disable activity checking
        activityCheckInProgress.set(null);

        // Close subscriptions first
        if (userSession != null) {
            for (final String listenerId : subscriptions) {
                userSession.removeListener(listenerId);
            }
        }
        subscriptions.clear();

        userSession.expire();
        return ws;
    }

    @OnWebSocketConnect
    public void open(final Session session) {
        logger.debug("WebSocket opening - {}", session);
        wsSession.set(session);
    }

    @OnWebSocketClose
    public void onClose(final Session session, int statusCode, final String reason) {
        logger.debug("WebSocket closing - {} ({}: {})", session, statusCode, reason);
        // Drop the unsent messages even if the pool no longer knows this endpoint
        release();
        pool.deleteSocketEndpoint(this);

        userSession.expire();
    }

    @OnWebSocketError
    public void onError(final Session session, final Throwable t) {
        logger.warn("Error from WebSocket session {}: {}", session, t.getMessage());
    }

    @OnWebSocketMessage
    public void onMessage(final Session wsSession, final String strContent) {

        if (userSession.isExpired()) {
            wsSession.close(StatusCode.ABNORMAL, "User session expired due to inactivity");
        }

        final AbstractQueryDTO query;
        try {
            query = mapper.readValue(strContent, AbstractQueryDTO.class);
        } catch (Throwable t) {
            logger.error("Error parsing WebSocket query: {}", t.getMessage(), t);
            sendError(wsSession, null, null, 400, "Error parsing query: " + t.getMessage());
            return;
        }

        try {
            final AbstractResultDTO result;
            switch (query.operation) {
                case SUBSCRIBE:
                    handleSubscribe(query.requestId, (QuerySubscribeDTO) query);
                    return;

                case UNSUBSCRIBE:
                    result = handleUnsubscribe((QueryUnsubscribeDTO) query);
                    break;

                default:
                    result = queryHandler.handleQuery(userSession, query);
                    break;
            }

            result.requestId = query.requestId;

            sendResult(wsSession, result);
        } catch (StatusException e) {
            logger.error("Error handling query {}: {}", query, e.getMessage(), e);
            sendError(wsSession, query.requestId, query.uri, e.statusCode, "Error running query: " + e.getMessage());
        } catch (Throwable t) {
            logger.error("Error handling query {}: {}", query, t.getMessage(), t);
            sendError(wsSession, query.requestId, query.uri, 500, "Error running query: " + t.getMessage());
        }
    }

    /**
     * Sends a ping to the client
     */
    public Promise<Boolean> checkActivity(PromiseFactory pf) {
        Session ws = wsSession.get();
        if (ws != null && ws.isOpen()) {
            try {
                final Deferred<Boolean> deferred = activityCheckInProgress.updateAndGet(current -> {
                    if (current == null) {
                        // No ping in progress: create a new promise
                        return pf.<Boolean>deferred();
                    } else {
                        logger.warn("New ping requested while previous one is in progress. Using current promise.");
                        return current;
                    }
                });

                // Send a new ping
                ws.getRemote().sendPing(ByteBuffer.wrap(pingPayload));
                return deferred.getPromise();
            } catch (IOException e) {
                // Something went wrong, fail the activity check
                logger.error("Error sending ping to client: {}", e.getMessage(), e);
                return pf.failed(e);
            }
        } else {
            // WebSocket is closed, so inactive
            return pf.resolved(false);
        }
    }

    @OnWebSocketFrame
    public void onFrame(final Session wsSession, final Frame frame) {
        try {
            switch (frame.getType()) {
                case PING:
                    // Respond to ping with pong
                    wsSession.getRemote().sendPong(frame.getPayload());
                    break;
                case PONG:
                    // Check pong content
                    if (!frame.hasPayload() || frame.getPayloadLength() != pingPayload.length) {
                        logger.warn("Ignoring PONG frame with no or invalid payload from client: {}", wsSession);
                        break;
                    }

                    // Extract payload
                    final byte[] payload = new byte[frame.getPayloadLength()];
                    frame.getPayload().get(payload);

                    if (Arrays.equals(payload, pingPayload)) {
                        // Notify pong received
                        Optional.ofNullable(activityCheckInProgress.getAndSet(null)).ifPresent(deferred -> {
                            // Pong received, complete the activity check successfully
                            deferred.resolve(true);
                        });
                    } else {
                        logger.warn("Ignoring PONG frame payload with invalid content from client: {}", wsSession);
                    }
                    break;

                default:
                    // Ignore other frame types
                    logger.debug("Ignoring WebSocket frame of type {} from client: {}", frame.getType(), wsSession);
                    break;
            }
        } catch (Exception e) {
            logger.error("Error handling WebSocket frame {}: {}", frame.getType(), e.getMessage(), e);
        }
    }

    /**
     * Converts the given notification to a snapshot
     *
     * @param notif Received notification
     * @return
     */
    private NotificationSnapshot convertToSnapshot(final ResourceNotification notif) {
        if (notif.getClass() == LifecycleNotification.class) {
            return new NotificationSnapshot((LifecycleNotification) notif);
        } else if (notif.getClass() == ResourceDataNotification.class) {
            return new NotificationSnapshot((ResourceDataNotification) notif);
        } else {
            // Not a notification we support
            return null;
        }
    }

    /**
     * Prepares the predicate to filter notifications
     *
     * @param query Subscription query
     * @return The filter to apply on all notifications
     * @throws StatusException Error creating the filter
     */
    private Predicate<ResourceNotification> prepareFilter(QuerySubscribeDTO query) throws StatusException {
        // Parse filter
        final ICriterion parsedFilter = queryHandler.parseFilter(query.filter, query.filterLanguage);
        if (parsedFilter == null) {
            return null;
        }

        Predicate<ResourceNotification> predicate = null;

        // filters
        final Predicate<ProviderSnapshot> providerFilter = parsedFilter.getProviderFilter();
        final Predicate<ServiceSnapshot> serviceFilter = parsedFilter.getServiceFilter();
        final Predicate<ResourceSnapshot> resourceFilter = parsedFilter.getResourceFilter();
        final ResourceValueFilter resourceValueFilter = parsedFilter.getResourceValueFilter();
        final BiPredicate<ProviderSnapshot, GeoJsonObject> locationFilter = parsedFilter.getLocationFilter();

        if (providerFilter != null || serviceFilter != null || resourceFilter != null || resourceValueFilter != null) {
            // We have at least one basic filter
            predicate = notif -> {
                // Mimic a snapshot to apply the filter
                final NotificationSnapshot snapshot = convertToSnapshot(notif);
                if (snapshot == null) {
                    // Couldn't create the snapshot, consider the result invalid
                    return false;
                }

                if (providerFilter != null && !providerFilter.test(snapshot.provider)) {
                    return false;
                }

                if (serviceFilter != null && !serviceFilter.test(snapshot.service)) {
                    return false;
                }

                if (resourceFilter != null && !resourceFilter.test(snapshot.resource)) {
                    return false;
                }

                if (resourceValueFilter != null
                        && !resourceValueFilter.test(snapshot.provider, List.of(snapshot.resource))) {
                    return false;
                }
                if (locationFilter != null && "admin".equals(notif.service()) && "location".equals(notif.resource())) {
                    if (notif.getClass() == LifecycleNotification.class) {
                        final LifecycleNotification lifecycleNotif = (LifecycleNotification) notif;
                        if (!locationFilter.test(snapshot.provider, (GeoJsonObject) lifecycleNotif.initialValue())) {
                            return false;
                        }
                    } else if (notif.getClass() == ResourceDataNotification.class) {
                        final ResourceDataNotification dataNotif = (ResourceDataNotification) notif;
                        if (!locationFilter.test(snapshot.provider, (GeoJsonObject) dataNotif.newValue())) {
                            return false;
                        }
                    }
                }

                // Passed all tests
                return true;
            };
        }
        return predicate;
    }

    /**
     * Registers a subscription of the current session
     *
     * @param requestId
     *
     * @param userSession Caller session
     * @param query       Subscription query
     * @return Result DTO
     */
    private void handleSubscribe(String requestId, final QuerySubscribeDTO query) throws Exception {
        final SensinactPath path = query.uri;
        final PendingSubscription subscription = new PendingSubscription();

        final ResultSubscribeDTO result = new ResultSubscribeDTO();
        if(path != null) {
            result.uri = path.targetsSpecificResource() ? path.toUri() : "/";
        }

        String id = switch(query.subscriptionType == null ? SubscriptionType.EVENTS : query.subscriptionType) {
        case SNAPSHOTS:
            yield handleSnapshotSubscription(query, path, subscription);
        case EVENTS:
        default:
            yield handleEventSubscription(query, path, subscription);
        };
        if(id == null) {
            // The error will already have been sent
            return;
        }

        // Store listener details
        subscriptions.add(id);
        // First send the subscription response to the client
        result.statusCode = 200;
        result.subscriptionId = id;
        result.requestId = requestId;
        try {
            Session ws = wsSession.get();
            if (ws == null || !ws.isOpen()) {
                subscriptions.remove(id);
                userSession.removeListener(id);
                return;
            }
            sendResult(ws, result);
            // Now tell the listener the id and send the notifications received so far,
            // after the response and before any later notification
            synchronized (subscription) {
                subscription.id = id;
                for (final Entry<AbstractResultNotificationDTO, String> toSend : subscription.pending) {
                    sendNotification(ws, id, toSend.getKey(), toSend.getValue());
                }
                subscription.pending.clear();
            }
        } catch (Exception e) {
            subscriptions.remove(id);
            userSession.removeListener(id);
            throw e;
        }
    }

    private String handleSnapshotSubscription(QuerySubscribeDTO query, SensinactPath path,
            PendingSubscription subscription) throws StatusException {
        if(query.filter == null || query.filter.isBlank()) {
            sendError(wsSession.get(), query.requestId, path, 400, "A filter is required for snapshot subscriptions");
            return null;
        }

        if(path != null && !path.isEmpty()) {
            sendError(wsSession.get(), query.requestId, path, 400, "A path must not be used with snapshot subscriptions");
            return null;
        }

        ICriterion filter = queryHandler.parseFilter(query.filter,
                query.filterLanguage == null ? RESOURCE_SELECTOR_FILTER : query.filterLanguage);

        Function<ProviderSnapshot, SnapshotProviderDTO> mapper = ps -> queryHandler.toSnapshotProviderDTO(ps, List.of(FULL), true);
        Function<SnapshotUpdate, ResultSnapshotNotificationDTO> eventFactory = update -> {
            ResultSnapshotNotificationDTO dto = new ResultSnapshotNotificationDTO();
            dto.notification = new SnapshotUpdateNotificationDTO(
                    update.arriving().entrySet().stream().collect(toMap(Entry::getKey, e -> mapper.apply(e.getValue()))),
                    update.modified().entrySet().stream().collect(toMap(Entry::getKey, e -> mapper.apply(e.getValue()))),
                    update.departing());
            return dto;
        };

        Consumer<SnapshotUpdate> handler = handleNotification(null, eventFactory, x -> null, subscription,
                "Error notifying WebSocket of snapshot update");

        return userSession.subscribe(filter, handler);
    }

    private String handleEventSubscription(final QuerySubscribeDTO query, final SensinactPath path,
            final PendingSubscription subscription) throws StatusException {
        final List<String> topics;
        // Topics are only used to narrow delivery, the predicate does the precise check
        final boolean escapeTopics;
        final Predicate<ResourceNotification> eventPredicate;
        if (path != null && path.targetsSpecificResource()) {
            topics = List.of(String.join("/", "+",
                    TopicUtils.escapeTopicPart(query.uri.provider, false),
                    TopicUtils.escapeTopicPart(query.uri.service, false),
                    TopicUtils.escapeTopicPart(query.uri.resource, false)));
            escapeTopics = false;
            eventPredicate = n -> query.uri.provider.equals(n.provider()) && query.uri.service.equals(n.service())
                    && query.uri.resource.equals(n.resource());
        } else {
            eventPredicate = n -> true;
            final ICriterion parsedFilter = query.filter == null ? null
                    : queryHandler.parseFilter(query.filter, query.filterLanguage);
            final List<String> filterTopics = parsedFilter == null ? null : filterTopics(parsedFilter);
            if (filterTopics == null) {
                topics = List.of("*");
                escapeTopics = true;
            } else {
                topics = filterTopics;
                escapeTopics = false;
            }
        }

        final Predicate<ResourceNotification> p;
        if (query.filter != null) {
            Predicate<ResourceNotification> queryFilter = prepareFilter(query);
            if (queryFilter != null) {
                p = eventPredicate.and(queryFilter);
            } else {
                p = eventPredicate;
            }
        } else {
            p = eventPredicate;
        }

        Function<ResourceNotification, String> pathFactory = evt ->
            new SensinactPath(evt.provider(), evt.service(), evt.resource()).toUri();
        Function<ResourceDataNotification, ResultResourceNotificationDTO> dataEventFactory = evt -> {
            ResultResourceNotificationDTO dto = new ResultResourceNotificationDTO();
            dto.notification = new ResourceDataNotificationDTO(evt);
            return dto;
        };
        final Consumer<ResourceDataNotification> cld = handleNotification(p, dataEventFactory, pathFactory,
                subscription, "Error notifying WebSocket of a data update");

        Function<LifecycleNotification, ResultResourceNotificationDTO> lifecycleEventFactory = evt -> {
            ResultResourceNotificationDTO dto = new ResultResourceNotificationDTO();
            dto.notification = new ResourceLifecycleNotificationDTO(evt);
            return dto;
        };
        final Consumer<LifecycleNotification> cll = handleNotification(p, lifecycleEventFactory,
                pathFactory, subscription, "Error notifying WebSocket of life cycle update");

        return userSession.addListener(topics, escapeTopics, (topic, evt) -> cld.accept(evt), null,
                (topic, evt) -> cll.accept(evt), null);
    }

    /**
     * Derives the (already escaped) listener topics from the data topics of a filter.
     *
     * The same topics are used for data and life cycle events. Life cycle events for
     * providers and services have fewer segments than data events, so each narrowed
     * topic is accompanied by its shorter prefixes. These never match a data event.
     *
     * @return the topics, or null if the filter does not narrow the events
     */
    private static List<String> filterTopics(final ICriterion parsedFilter) {
        final List<String> dataTopics = parsedFilter.dataTopics();
        if (dataTopics == null || dataTopics.isEmpty()) {
            return null;
        }
        final Set<String> topics = new LinkedHashSet<>();
        for (final String dataTopic : dataTopics) {
            if (dataTopic == null || !dataTopic.startsWith(DATA_PREFIX)) {
                return null;
            }
            final String topic = dataTopic.substring(DATA_PREFIX.length());
            if (topic.equals("*")) {
                return null;
            }
            final String[] parts = topic.split("/");
            final int last = parts[parts.length - 1].equals("*") ? parts.length - 1 : parts.length;
            // Model/provider and model/provider/service life cycle topics
            // (a trailing wildcard may or may not match its parent level)
            for (int i = 2; i <= Math.min(last, 3); i++) {
                topics.add(String.join("/", Arrays.copyOf(parts, i)));
            }
            topics.add(topic);
        }
        return List.copyOf(topics);
    }

    /**
     * Subscription state shared between the subscribing thread and the event
     * delivery thread, guarded by its own monitor
     */
    private static final class PendingSubscription {

        /**
         * Subscription ID, null until the subscription response is queued
         */
        String id;

        /**
         * Notifications received before the subscription response was queued
         */
        final List<Entry<AbstractResultNotificationDTO, String>> pending = new ArrayList<>();
    }

    private <T> Consumer<T> handleNotification(
            Predicate<? super T> filter, Function<? super T, ? extends AbstractResultNotificationDTO> notificationFactory,
            Function<? super T, String> pathFactory, PendingSubscription subscription, String failureMessage) {
        // Runs on the event delivery thread: never wait for the network or another thread here
        return evt -> {
            try {
                Session ws = wsSession.get();
                if (ws == null || !ws.isOpen()) {
                    logger.warn("Detected closed WebSocket. Stop listening");
                    final String id;
                    synchronized (subscription) {
                        id = subscription.id;
                    }
                    if (id != null) {
                        userSession.removeListener(id);
                    }
                } else if (filter == null || filter.test(evt)) {
                    AbstractResultNotificationDTO dto = notificationFactory.apply(evt);
                    String uri = pathFactory.apply(evt);
                    synchronized (subscription) {
                        if (subscription.id == null) {
                            subscription.pending.add(new SimpleImmutableEntry<>(dto, uri));
                        } else {
                            sendNotification(ws, subscription.id, dto, uri);
                        }
                    }
                }
            } catch (Throwable e) {
                logger.warn(failureMessage, e);
            }
        };
    }

    /**
     * Queues a message for the client
     *
     * @param ws        WebSocket session
     * @param payload   Message
     * @param onFailure Called if the message cannot be written
     */
    private void send(final Session ws, final String payload, final Consumer<Throwable> onFailure) {
        final OfferResult offerResult = outbound.offer(ws, payload, onFailure);
        if (offerResult == OfferResult.OVERFLOW) {
            disconnectSlowClient(ws);
        } else if (offerResult == OfferResult.CLOSED) {
            logger.debug("Dropping message for closed WebSocket {}", ws);
        }
    }

    /**
     * Sends a notification to the client
     *
     * @param ws
     *
     * @param listenerId   ID of the subscription
     * @param notification Notification DTO
     */
    private void sendNotification(Session ws, final String listenerId,
            final AbstractResultNotificationDTO result, String uri) {
        result.statusCode = 200;
        result.uri = uri;
        result.subscriptionId = listenerId;
        send(ws, mapper.writeValueAsString(result), e -> {
            logger.error("Error sending notification to client: {}", e.getMessage(), e);
            final ErrorResultNotificationDTO errorNotification = new ErrorResultNotificationDTO(listenerId);
            send(ws, mapper.writeValueAsString(errorNotification), e2 -> {
                logger.error("Error sending notification to client: {}. Closing WebSocket.", e2.getMessage(), e2);
                userSession.removeListener(listenerId);
                WebSocketEndpoint.this.close();
            });
        });
    }

    /**
     * Removes a subscription from the current session
     *
     * @param query Subscription removal query
     * @return Result DTO
     */
    private AbstractResultDTO handleUnsubscribe(final QueryUnsubscribeDTO query) {
        if (subscriptions.remove(query.subscriptionId)) {
            userSession.removeListener(query.subscriptionId);
            final ResultUnsubscribeDTO result = new ResultUnsubscribeDTO();
            result.statusCode = 200;
            result.subscriptionId = query.subscriptionId;
            return result;
        }

        return new ErrorResultDTO(404, "Unknown subscription");
    }

    /**
     * Sends a result
     *
     * @param session WebSocket session
     * @param dto     Result DTO
     */
    private void sendResult(final Session session, final AbstractResultDTO dto) {
        send(session, mapper.writeValueAsString(dto),
                e -> sendError(session, dto.requestId, null, 500, "Error sending results: " + e.getMessage()));
    }

    /**
     * Sends an error to the client
     *
     * @param session      WebSocket session
     * @param requestId    ID of the failed request, if known
     * @param target       Target path, if known
     * @param statusCode   Error status code
     * @param errorMessage Error message
     */
    private void sendError(final Session session, final String requestId, final SensinactPath target,
            final int statusCode, final String errorMessage) {
        final AbstractResultDTO dto = new ErrorResultDTO();
        dto.requestId = requestId;
        dto.uri = target != null ? target.toUri() : null;
        dto.statusCode = statusCode;
        dto.error = errorMessage;

        String payload;
        try {
            payload = mapper.writeValueAsString(dto);
        } catch (JacksonException e) {
            logger.error("Error preparing error message payload to client: {}", e.getMessage(), e);
            payload = "{\"uri\": null, \"statusCode\": 500, \"error\": \"Error sending error\", \"result\": null}";
        }

        send(session, payload, e -> logger.error("Error sending error to client: {}", e.getMessage(), e));
    }
}
