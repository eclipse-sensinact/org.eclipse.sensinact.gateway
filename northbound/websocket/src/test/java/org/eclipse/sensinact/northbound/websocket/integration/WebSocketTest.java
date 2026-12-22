/*********************************************************************
* Copyright (c) 2023 Contributors to the Eclipse Foundation.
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
package org.eclipse.sensinact.northbound.websocket.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jetty.util.BlockingArrayQueue;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.core.push.dto.BulkGenericDto;
import org.eclipse.sensinact.core.push.dto.GenericDto;
import org.eclipse.sensinact.northbound.query.api.AbstractQueryDTO;
import org.eclipse.sensinact.northbound.query.api.AbstractResultDTO;
import org.eclipse.sensinact.northbound.query.api.EResultType;
import org.eclipse.sensinact.northbound.query.dto.SensinactPath;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceDataNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResultResourceNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResultSnapshotNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryListDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySubscribeDTO.SubscriptionType;
import org.eclipse.sensinact.northbound.query.dto.query.QueryUnsubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultListServicesDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultSubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultUnsubscribeDTO;
import org.eclipse.sensinact.northbound.session.SensiNactSessionManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.common.annotation.Property;
import org.osgi.test.common.annotation.config.WithConfiguration;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

// A small character limit, so that the stalled client test does not depend on the socket buffer sizes
@WithConfiguration(pid = "sensinact.northbound.websocket", properties = {
        @Property(key = "allow.anonymous", value = "true"),
        @Property(key = "outbound.max.characters", value = "1048576"),
})
@WithConfiguration(pid = "sensinact.session.manager", properties = {
        @Property(key = "auth.policy", value = "ALLOW_ALL"),
        @Property(key = "name", value = "test-session"),
})
public class WebSocketTest {

    @InjectService
    DataUpdate push;

    final ObjectMapper mapper = new ObjectMapper();

    @InjectService(filter = "(name=test-session)", timeout = 1000)
    SensiNactSessionManager sessionManager;

    static URI wsUri;

    @BeforeAll
    static void setup() throws URISyntaxException {
        wsUri = new URI("ws://localhost:14001/ws/sensinact");
    }

    /**
     * Utility class to auto-close a web socket client
     */
    class WSClient implements AutoCloseable {
        WebSocketClient ws;

        public WSClient() throws Exception {
            ws = new WebSocketClient();
            ws.start();
        }

        @Override
        public void close() throws Exception {
            ws.stop();
            ws.destroy();
        }
    }

    /**
     * Constructs a DTO to use with DataUpdate
     */
    public GenericDto makeDto(String provider, String service, String resource, Object value, Class<?> type) {
        GenericDto dto = new GenericDto();
        dto.model = provider;
        dto.provider = provider;
        dto.service = service;
        dto.resource = resource;
        dto.value = value;
        dto.type = type;
        return dto;
    }

    /**
     * Sends a DTO over the websocket
     */
    void sendDTO(final Session session, final AbstractQueryDTO dto) {
        try {
            session.getRemote().sendString(mapper.writeValueAsString(dto));
        } catch (Exception e) {
            fail("Error sending DTO", e);
        }
    }

    /**
     * Simple query test
     */
    @Test
    void testQuery() throws Exception {
        GenericDto dto = makeDto("wsTestProvider", "svc", "data", 42, Integer.class);
        push.pushUpdate(dto).getValue();

        final WSHandler handler = new WSHandler();
        final CountDownLatch barrier = new CountDownLatch(1);

        final QueryListDTO query = new QueryListDTO();
        query.uri = new SensinactPath(dto.provider);
        query.requestId = String.valueOf(new Random().nextInt());
        handler.onConnect = s -> sendDTO(s, query);

        final AtomicReference<Throwable> error = new AtomicReference<>();
        handler.onError = (s, t) -> {
            error.set(t);
            barrier.countDown();
        };
        handler.onClose = (s, c) -> barrier.countDown();

        final AtomicReference<AbstractResultDTO> resultHolder = new AtomicReference<>();
        handler.onMessage = (s, m) -> {
            try {
                resultHolder.set(mapper.readValue(m, AbstractResultDTO.class));
                barrier.countDown();
            } catch (JacksonException e) {
                fail("Error parsing WS response", e);
            }
        };

        try (final WSClient client = new WSClient()) {
            client.ws.connect(handler, wsUri).get();
            barrier.await();
        }

        if (error.get() != null) {
            fail(error.get());
        }

        final AbstractResultDTO result = resultHolder.get();
        assertNotNull(result, "No WS query result");
        assertEquals(200, result.statusCode);
        assertEquals(query.requestId, result.requestId);
        assertEquals(EResultType.SERVICES_LIST, result.type);

        final ResultListServicesDTO svcList = (ResultListServicesDTO) result;
        assertTrue(svcList.services.contains("admin"), "Admin service is missing");
        assertTrue(svcList.services.contains(dto.service), "Provider service is missing");
    }

    /**
     * A refused subscription is answered with the ID of its request
     */
    @Test
    void testRefusedSubscriptions() throws Exception {
        final WSHandler handler = new WSHandler();
        final BlockingQueue<AbstractResultDTO> results = new BlockingArrayQueue<>();
        handler.onMessage = (s, m) -> results.add(mapper.readValue(m, AbstractResultDTO.class));

        final SensinactPath path = new SensinactPath("provider");
        try (final WSClient client = new WSClient()) {
            final Session session = client.ws.connect(handler, wsUri).get(5, TimeUnit.SECONDS);
            checkRefused(session, results, SubscriptionType.EVENTS, null, "filter", 500);
            checkRefused(session, results, SubscriptionType.SNAPSHOTS, null, "filter", 500);
            checkRefused(session, results, SubscriptionType.SNAPSHOTS, null, null, 400);
            checkRefused(session, results, SubscriptionType.SNAPSHOTS, path, "filter", 400);
        }
    }

    private void checkRefused(final Session session, final BlockingQueue<AbstractResultDTO> results,
            final SubscriptionType type, final SensinactPath path, final String filter, final int statusCode)
            throws Exception {
        final QuerySubscribeDTO query = new QuerySubscribeDTO();
        query.requestId = String.valueOf(new Random().nextInt());
        query.subscriptionType = type;
        query.uri = path;
        query.filter = filter;
        query.filterLanguage = "unknown";
        sendDTO(session, query);

        final AbstractResultDTO result = results.poll(5, TimeUnit.SECONDS);
        assertNotNull(result, "No answer to the subscription");
        assertEquals(EResultType.ERROR, result.type);
        assertEquals(statusCode, result.statusCode);
        assertEquals(query.requestId, result.requestId);
    }

    @Nested
    class EventSubscriptions {
        @Test
        void testSubscription() throws Exception {
            GenericDto dto = makeDto("wsTestProviderSub", "svc", "data", 42, Integer.class);
            push.pushUpdate(dto).getValue();

            final WSHandler handler = new WSHandler();
            final CountDownLatch barrier = new CountDownLatch(1);

            final AtomicReference<Session> sessionRef = new AtomicReference<>();
            handler.onConnect = s -> {
                sessionRef.set(s);
                barrier.countDown();
            };

            final AtomicReference<Throwable> error = new AtomicReference<>();
            handler.onError = (s, t) -> {
                error.set(t);
                barrier.countDown();
            };
            handler.onClose = (s, c) -> barrier.countDown();

            final BlockingQueue<AbstractResultDTO> resultsHolder = new BlockingArrayQueue<>();
            handler.onMessage = (s, m) -> {
                try {
                    resultsHolder.add(mapper.readValue(m, AbstractResultDTO.class));
                } catch (JacksonException e) {
                    error.set(new Exception("Error parsing WS response", e));
                }
            };

            try (final WSClient client = new WSClient()) {
                client.ws.connect(handler, wsUri).get();

                // Wait for the websocket to connect connection
                barrier.await(2, TimeUnit.SECONDS);
                final Session session = sessionRef.get();

                // Send the notification
                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.uri = new SensinactPath(dto.provider, dto.service, dto.resource);
                querySub.requestId = String.valueOf(new Random().nextInt());
                sendDTO(session, querySub);

                // Result must be the subscription result
                AbstractResultDTO rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No result to subscribe");
                ResultSubscribeDTO subscribeResult = (ResultSubscribeDTO) rawResult;
                assertEquals(querySub.requestId, rawResult.requestId);
                assertNotNull(subscribeResult.subscriptionId, "No subscription ID");

                // Update the value
                Instant updateTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                Object oldValue = dto.value;
                dto.value = -12;
                push.pushUpdate(dto).getValue();

                // Second result must be the notification
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                if (rawResult == null && error.get() != null) {
                    fail(error.get());
                }
                assertNotNull(rawResult, "No notification");
                ResultResourceNotificationDTO notif = (ResultResourceNotificationDTO) rawResult;
                assertEquals(querySub.requestId, subscribeResult.requestId);
                assertEquals(subscribeResult.subscriptionId, notif.subscriptionId);
                assertNotNull(notif.notification);
                assertEquals(oldValue, ((ResourceDataNotificationDTO) notif.notification).oldValue);
                assertEquals(dto.value, ((ResourceDataNotificationDTO) notif.notification).newValue);
                assertEquals(dto.provider, notif.notification.provider);
                assertEquals(dto.service, notif.notification.service);
                assertEquals(dto.resource, notif.notification.resource);
                final Instant firstNotifTime = Instant.ofEpochMilli(notif.notification.timestamp);
                assertFalse(updateTime.isAfter(firstNotifTime));

                // New update
                Instant updateTime2 = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                oldValue = dto.value;
                dto.value = 128;
                push.pushUpdate(dto).getValue();

                // Second result must be the notification
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No notification");
                notif = (ResultResourceNotificationDTO) rawResult;
                assertEquals(querySub.requestId, subscribeResult.requestId);
                assertEquals(subscribeResult.subscriptionId, notif.subscriptionId);
                assertNotNull(notif.notification);
                assertEquals(oldValue, ((ResourceDataNotificationDTO) notif.notification).oldValue);
                assertEquals(dto.value, ((ResourceDataNotificationDTO) notif.notification).newValue);
                final Instant secondNotifTime = Instant.ofEpochMilli(notif.notification.timestamp);
                assertFalse(firstNotifTime.isAfter(secondNotifTime));
                assertFalse(updateTime2.isAfter(secondNotifTime));

                // Unsubscribe
                final QueryUnsubscribeDTO unsubQuery = new QueryUnsubscribeDTO();
                unsubQuery.subscriptionId = subscribeResult.subscriptionId;
                sendDTO(session, unsubQuery);

                // Wait for the result
                final Instant timeout = Instant.now().plus(5, ChronoUnit.SECONDS);
                boolean found = false;
                while (Instant.now().isBefore(timeout)) {
                    rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                    if (rawResult != null && rawResult.type == EResultType.UNSUBSCRIPTION_RESPONSE) {
                        // Got it
                        found = true;
                        break;
                    }
                }

                assertTrue(found, "Didn't get the unsubscription response");

                ResultUnsubscribeDTO unsubResult = (ResultUnsubscribeDTO) rawResult;
                assertEquals(subscribeResult.subscriptionId, unsubResult.subscriptionId);

                // New update
                dto.value = 512;
                push.pushUpdate(dto).getValue();

                // Wait of a notification
                assertNull(resultsHolder.poll(1, TimeUnit.SECONDS), "Got a notification");
            }
        }

        @Test
        void testSubscriptionWithoutUri() throws Exception {
            final GenericDto dto = makeDto("wsTestProviderSubNoUri", "svc", "data", 42, Integer.class);
            push.pushUpdate(dto).getValue();

            final WSHandler handler = new WSHandler();
            final CountDownLatch barrier = new CountDownLatch(1);
            final AtomicReference<Session> sessionRef = new AtomicReference<>();
            handler.onConnect = s -> {
                sessionRef.set(s);
                barrier.countDown();
            };
            final BlockingQueue<AbstractResultDTO> resultsHolder = new BlockingArrayQueue<>();
            handler.onMessage = (s, m) -> {
                try {
                    resultsHolder.add(mapper.readValue(m, AbstractResultDTO.class));
                } catch (JacksonException e) {
                    fail("Error parsing WS response", e);
                }
            };

            try (final WSClient client = new WSClient()) {
                client.ws.connect(handler, wsUri).get();
                barrier.await(2, TimeUnit.SECONDS);

                // The uri is optional: it must subscribe to every resource
                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.requestId = String.valueOf(new Random().nextInt());
                sendDTO(sessionRef.get(), querySub);

                AbstractResultDTO rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No result to subscribe");
                assertEquals(200, rawResult.statusCode, "Subscription failed: " + rawResult);
                final ResultSubscribeDTO subscribeResult = (ResultSubscribeDTO) rawResult;
                assertNotNull(subscribeResult.subscriptionId, "No subscription ID");

                dto.value = -12;
                push.pushUpdate(dto).getValue();

                // The subscription is global: skip notifications of other providers
                final Instant timeout = Instant.now().plus(3, ChronoUnit.SECONDS);
                boolean found = false;
                while (!found && Instant.now().isBefore(timeout)) {
                    rawResult = resultsHolder.poll(500, TimeUnit.MILLISECONDS);
                    if (rawResult instanceof ResultResourceNotificationDTO notif
                            && dto.provider.equals(notif.notification.provider)) {
                        assertEquals(subscribeResult.subscriptionId, notif.subscriptionId);
                        found = true;
                    }
                }
                assertTrue(found, "No notification");
            }
        }

        @Test
        void testSubscriptionIgnoresSiblingResource() throws Exception {
            final GenericDto dto = makeDto("wsTestProviderSubSibling", "svc", "data", 42, Integer.class);
            final GenericDto sibling = makeDto("wsTestProviderSubSibling", "svc", "other", 21, Integer.class);
            final BulkGenericDto bulk = new BulkGenericDto();
            bulk.dtos = List.of(dto, sibling);
            push.pushUpdate(bulk).getValue();

            final WSHandler handler = new WSHandler();
            final CountDownLatch barrier = new CountDownLatch(1);
            final AtomicReference<Session> sessionRef = new AtomicReference<>();
            handler.onConnect = s -> {
                sessionRef.set(s);
                barrier.countDown();
            };
            final BlockingQueue<AbstractResultDTO> resultsHolder = new BlockingArrayQueue<>();
            handler.onMessage = (s, m) -> {
                try {
                    resultsHolder.add(mapper.readValue(m, AbstractResultDTO.class));
                } catch (JacksonException e) {
                    fail("Error parsing WS response", e);
                }
            };

            try (final WSClient client = new WSClient()) {
                client.ws.connect(handler, wsUri).get();
                barrier.await(2, TimeUnit.SECONDS);

                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.uri = new SensinactPath(dto.provider, dto.service, dto.resource);
                querySub.requestId = String.valueOf(new Random().nextInt());
                sendDTO(sessionRef.get(), querySub);

                AbstractResultDTO rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No result to subscribe");
                assertEquals(200, rawResult.statusCode, "Subscription failed: " + rawResult);

                // Update the sibling first, then the target resource
                sibling.value = 22;
                push.pushUpdate(sibling).getValue();
                dto.value = -12;
                push.pushUpdate(dto).getValue();

                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No notification");
                final ResultResourceNotificationDTO notif = (ResultResourceNotificationDTO) rawResult;
                assertEquals(dto.resource, notif.notification.resource);
                assertEquals(dto.value, ((ResourceDataNotificationDTO) notif.notification).newValue);

                assertNull(resultsHolder.poll(1, TimeUnit.SECONDS), "Got a notification for the sibling");
            }
        }

        private static final String SUBSCRIBE_PROVIDER_1 = "wsTestProviderSubFilter1";
        private static final String SUBSCRIBE_PROVIDER_2 = "wsTestProviderSubFilter2";

        @Test
        void subscriptionWithLDAPFilter() throws Exception {
            doSubscriptionTestWithFilter("(PROVIDER=" + SUBSCRIBE_PROVIDER_1 + ")", "ldap");
        }

        @Test
        void subscriptionWithResourceSelector() throws Exception {
            doSubscriptionTestWithFilter("""
                {
                    "provider": {
                        "value": \"%s\"
                    }
                }
                """.formatted(SUBSCRIBE_PROVIDER_1), "resource.selector");
        }

        void doSubscriptionTestWithFilter(String filter, String filterLanguage) throws Exception {
            // Push 2 providers
            final GenericDto dto1 = makeDto(SUBSCRIBE_PROVIDER_1, "svc", "data", 42, Integer.class);
            final GenericDto dto2 = makeDto(SUBSCRIBE_PROVIDER_2, "svc", "data", 21, Integer.class);
            final BulkGenericDto bulk = new BulkGenericDto();
            bulk.dtos = List.of(dto1, dto2);
            push.pushUpdate(bulk).getValue();

            final WSHandler handler = new WSHandler();
            final CountDownLatch barrier = new CountDownLatch(1);

            final AtomicReference<Session> sessionRef = new AtomicReference<>();
            handler.onConnect = s -> {
                sessionRef.set(s);
                barrier.countDown();
            };

            final AtomicReference<Throwable> error = new AtomicReference<>();
            handler.onError = (s, t) -> {
                error.set(t);
                barrier.countDown();
            };
            handler.onClose = (s, c) -> barrier.countDown();

            final BlockingQueue<AbstractResultDTO> resultsHolder = new BlockingArrayQueue<>();
            handler.onMessage = (s, m) -> {
                try {
                    resultsHolder.add(mapper.readValue(m, AbstractResultDTO.class));
                } catch (JacksonException e) {
                    error.set(new Exception("Error parsing WS response", e));
                }
            };

            try (final WSClient client = new WSClient()) {
                client.ws.connect(handler, wsUri).get();

                // Wait for the websocket to connect connection
                barrier.await(2, TimeUnit.SECONDS);
                final Session session = sessionRef.get();

                // Send the notification
                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.uri = new SensinactPath();
                querySub.requestId = String.valueOf(new Random().nextInt());
                querySub.filter = filter;
                querySub.filterLanguage = filterLanguage;
                sendDTO(session, querySub);

                // Result must be the subscription result
                AbstractResultDTO rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No result to subscribe");
                ResultSubscribeDTO subscribeResult = (ResultSubscribeDTO) rawResult;
                assertEquals(querySub.requestId, rawResult.requestId);
                assertNotNull(subscribeResult.subscriptionId, "No subscription ID");

                // Update the value
                Instant updateTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                Object oldValue = dto1.value;
                dto1.value = -12;
                push.pushUpdate(dto1).getValue();

                // Second result must be the notification
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                if (rawResult == null && error.get() != null) {
                    fail(error.get());
                }
                assertNotNull(rawResult, "No notification");
                ResultResourceNotificationDTO notif = (ResultResourceNotificationDTO) rawResult;
                assertEquals(querySub.requestId, subscribeResult.requestId);
                assertEquals(subscribeResult.subscriptionId, notif.subscriptionId);
                assertNotNull(notif.notification);
                assertEquals(dto1.provider, notif.notification.provider);
                assertEquals(oldValue, ((ResourceDataNotificationDTO) notif.notification).oldValue);
                assertEquals(dto1.value, ((ResourceDataNotificationDTO) notif.notification).newValue);
                assertEquals(dto1.provider, notif.notification.provider);
                assertEquals(dto1.service, notif.notification.service);
                assertEquals(dto1.resource, notif.notification.resource);
                final Instant firstNotifTime = Instant.ofEpochMilli(notif.notification.timestamp);
                assertFalse(updateTime.isAfter(firstNotifTime));

                // New update on second provider
                dto2.value = 128;
                push.pushUpdate(dto2).getValue();

                // Notification shouldn't be sent
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNull(rawResult, "Got notified on filtered out provider");

                // Second result must be the notification
                Instant updateTime2 = Instant.now().truncatedTo(ChronoUnit.MILLIS);
                oldValue = dto1.value;
                dto1.value = -128;
                push.pushUpdate(dto1).getValue();

                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No notification");
                notif = (ResultResourceNotificationDTO) rawResult;
                assertEquals(querySub.requestId, subscribeResult.requestId);
                assertEquals(subscribeResult.subscriptionId, notif.subscriptionId);
                assertNotNull(notif.notification);
                assertEquals(dto1.provider, notif.notification.provider);
                assertEquals(oldValue, ((ResourceDataNotificationDTO) notif.notification).oldValue);
                assertEquals(dto1.value, ((ResourceDataNotificationDTO) notif.notification).newValue);
                final Instant secondNotifTime = Instant.ofEpochMilli(notif.notification.timestamp);
                assertFalse(firstNotifTime.isAfter(secondNotifTime));
                assertFalse(updateTime2.isAfter(secondNotifTime));

                // Unsubscribe
                final QueryUnsubscribeDTO unsubQuery = new QueryUnsubscribeDTO();
                unsubQuery.subscriptionId = subscribeResult.subscriptionId;
                sendDTO(session, unsubQuery);

                // Wait for the result
                final Instant timeout = Instant.now().plus(5, ChronoUnit.SECONDS);
                boolean found = false;
                while (Instant.now().isBefore(timeout)) {
                    rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                    if (rawResult != null && rawResult.type == EResultType.UNSUBSCRIPTION_RESPONSE) {
                        // Got it
                        found = true;
                        break;
                    }
                }

                assertTrue(found, "Didn't get the unsubscription response");

                ResultUnsubscribeDTO unsubResult = (ResultUnsubscribeDTO) rawResult;
                assertEquals(subscribeResult.subscriptionId, unsubResult.subscriptionId);

                // New update for both
                dto1.value = 512;
                dto2.value = 256;
                push.pushUpdate(bulk).getValue();

                // Wait of a notification
                assertNull(resultsHolder.poll(1, TimeUnit.SECONDS), "Got a notification");
            }
        }

        /**
         * A client that stops reading must not delay the notifications of another
         * client, and is disconnected once too many messages wait for it
         */
        @Test
        void testStalledClientDoesNotDelayOtherSubscribers() throws Exception {
            // About 20 MB, far more than the socket buffers and the 1 MB outbound queue of the stalled client
            final int nbUpdates = 800;
            final String largeValue = "x".repeat(25_000);

            final GenericDto dto = makeDto("wsTestProviderStalled", "svc", "data", "initial", String.class);
            push.pushUpdate(dto).getValue();
            final SensinactPath path = new SensinactPath(dto.provider, dto.service, dto.resource);

            // The stalled client blocks its reading thread on its first notification
            final CountDownLatch stalled = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final CountDownLatch stalledClosed = new CountDownLatch(1);
            final AtomicBoolean blockedOnce = new AtomicBoolean();
            final BlockingQueue<AbstractResultDTO> stalledResults = new BlockingArrayQueue<>();
            final WSHandler stalledHandler = new WSHandler();
            stalledHandler.onMessage = (s, m) -> {
                final AbstractResultDTO result = mapper.readValue(m, AbstractResultDTO.class);
                stalledResults.add(result);
                if (result instanceof ResultResourceNotificationDTO && blockedOnce.compareAndSet(false, true)) {
                    stalled.countDown();
                    try {
                        release.await(2, TimeUnit.MINUTES);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            stalledHandler.onClose = (s, c) -> stalledClosed.countDown();
            stalledHandler.onError = (s, t) -> stalledClosed.countDown();

            final BlockingQueue<AbstractResultDTO> healthyResults = new BlockingArrayQueue<>();
            final WSHandler healthyHandler = new WSHandler();
            healthyHandler.onMessage = (s, m) -> healthyResults.add(mapper.readValue(m, AbstractResultDTO.class));

            try (WSClient stalledClient = new WSClient(); WSClient healthyClient = new WSClient()) {
                stalledClient.ws.setMaxTextMessageSize(1024 * 1024);
                healthyClient.ws.setMaxTextMessageSize(1024 * 1024);

                final Session stalledSession = stalledClient.ws.connect(stalledHandler, wsUri).get(5,
                        TimeUnit.SECONDS);
                final Session healthySession = healthyClient.ws.connect(healthyHandler, wsUri).get(5,
                        TimeUnit.SECONDS);

                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.uri = path;
                sendDTO(stalledSession, querySub);
                assertInstanceOf(ResultSubscribeDTO.class, stalledResults.poll(2, TimeUnit.SECONDS));
                sendDTO(healthySession, querySub);
                assertInstanceOf(ResultSubscribeDTO.class, healthyResults.poll(2, TimeUnit.SECONDS));

                // Stall the first client
                dto.value = largeValue + 0;
                push.pushUpdate(dto).getValue();
                assertTrue(stalled.await(5, TimeUnit.SECONDS), "The stalled client did not get a notification");

                // The healthy client keeps getting its notifications, in order. Updates are
                // paced on it, so that only the stalled client falls behind.
                for (int i = 0; i < nbUpdates; i++) {
                    if (i > 0) {
                        dto.value = largeValue + i;
                        push.pushUpdate(dto).getValue();
                    }
                    final AbstractResultDTO rawResult = healthyResults.poll(5, TimeUnit.SECONDS);
                    assertNotNull(rawResult, "Missing notification " + i);
                    final ResultResourceNotificationDTO notif = assertInstanceOf(
                            ResultResourceNotificationDTO.class, rawResult);
                    assertEquals(largeValue + i, ((ResourceDataNotificationDTO) notif.notification).newValue);
                }

                // The stalled client was disconnected
                release.countDown();
                assertTrue(stalledClosed.await(10, TimeUnit.SECONDS), "The stalled client was not disconnected");
                assertTrue(stalledResults.size() < nbUpdates, "The stalled client got every notification");
            } finally {
                release.countDown();
            }
        }
    }

    @Nested
    class SnapshotSubscriptions {
        @Test
        void testSubscription() throws Exception {
            String provider = "wsTestProviderSnapshotSub";
            String service = "svc";
            String resource = "data";
            GenericDto dto = makeDto(provider, service, resource, 42, Integer.class);
            push.pushUpdate(dto).getValue();

            final WSHandler handler = new WSHandler();
            final CountDownLatch barrier = new CountDownLatch(1);

            final AtomicReference<Session> sessionRef = new AtomicReference<>();
            handler.onConnect = s -> {
                sessionRef.set(s);
                barrier.countDown();
            };

            final AtomicReference<Throwable> error = new AtomicReference<>();
            handler.onError = (s, t) -> {
                error.set(t);
                barrier.countDown();
            };
            handler.onClose = (s, c) -> barrier.countDown();

            final BlockingQueue<AbstractResultDTO> resultsHolder = new BlockingArrayQueue<>();
            handler.onMessage = (s, m) -> {
                try {
                    resultsHolder.add(mapper.readValue(m, AbstractResultDTO.class));
                } catch (JacksonException e) {
                    error.set(new Exception("Error parsing WS response", e));
                }
            };

            try (final WSClient client = new WSClient()) {
                client.ws.connect(handler, wsUri).get();

                // Wait for the websocket to connect connection
                barrier.await(2, TimeUnit.SECONDS);
                final Session session = sessionRef.get();

                // Send the notification
                final QuerySubscribeDTO querySub = new QuerySubscribeDTO();
                querySub.subscriptionType = SubscriptionType.SNAPSHOTS;
                querySub.filter = """
                        {
                            "providers": { "provider": "%s"},
                            "resources": { "service": "%s", "resource": "%s" }
                        }
                        """.formatted(provider, service, resource);
                querySub.requestId = String.valueOf(new Random().nextInt());
                sendDTO(session, querySub);

                // Result must be the subscription result
                AbstractResultDTO rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                assertNotNull(rawResult, "No result to subscribe");
                ResultSubscribeDTO subscribeResult = (ResultSubscribeDTO) rawResult;
                assertEquals(querySub.requestId, rawResult.requestId);
                assertNotNull(subscribeResult.subscriptionId, "No subscription ID");
                // Next result must be initial state
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                ResultSnapshotNotificationDTO notification = assertInstanceOf(ResultSnapshotNotificationDTO.class,
                        rawResult, "Not a subscription notification");
                assertEquals(subscribeResult.subscriptionId, notification.subscriptionId);
                assertEquals(1, notification.notification.arriving().size());
                assertTrue(notification.notification.modified().isEmpty());
                assertTrue(notification.notification.departing().isEmpty());
                assertEquals(42, notification.notification.arriving().get(provider).services.get(service).resources.get(resource).value);

                assertNull(resultsHolder.poll(1, TimeUnit.SECONDS));

                // Update the value
                dto.value = -12;
                push.pushUpdate(dto).getValue();

                // Another notification
                rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                notification = assertInstanceOf(ResultSnapshotNotificationDTO.class,
                        rawResult, "Not a subscription notification");
                assertEquals(subscribeResult.subscriptionId, notification.subscriptionId);
                assertEquals(0, notification.notification.arriving().size());
                assertEquals(1, notification.notification.modified().size());
                assertTrue(notification.notification.departing().isEmpty());
                assertEquals(-12, notification.notification.modified().get(provider).services.get(service).resources.get(resource).value);

                // Unsubscribe
                final QueryUnsubscribeDTO unsubQuery = new QueryUnsubscribeDTO();
                unsubQuery.subscriptionId = subscribeResult.subscriptionId;
                sendDTO(session, unsubQuery);

                // Wait for the result
                final Instant timeout = Instant.now().plus(5, ChronoUnit.SECONDS);
                boolean found = false;
                while (Instant.now().isBefore(timeout)) {
                    rawResult = resultsHolder.poll(1, TimeUnit.SECONDS);
                    if (rawResult != null && rawResult.type == EResultType.UNSUBSCRIPTION_RESPONSE) {
                        // Got it
                        found = true;
                        break;
                    }
                }

                assertTrue(found, "Didn't get the unsubscription response");

                ResultUnsubscribeDTO unsubResult = (ResultUnsubscribeDTO) rawResult;
                assertEquals(subscribeResult.subscriptionId, unsubResult.subscriptionId);

                // New update
                dto.value = 512;
                push.pushUpdate(dto).getValue();

                // Wait of a notification
                assertNull(resultsHolder.poll(1, TimeUnit.SECONDS), "Got a notification");
            }
        }
    }
}
