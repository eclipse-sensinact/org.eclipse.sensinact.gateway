/*********************************************************************
* Copyright (c) 2026 Contributors to the Eclipse Foundation.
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jetty.websocket.api.RemoteEndpoint;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WriteCallback;
import org.eclipse.sensinact.core.notification.ClientDataListener;
import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.eclipse.sensinact.northbound.query.api.AbstractResultDTO;
import org.eclipse.sensinact.northbound.query.api.IQueryHandler;
import org.eclipse.sensinact.northbound.query.api.StatusException;
import org.eclipse.sensinact.northbound.query.dto.SensinactPath;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceDataNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResultResourceNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryUnsubscribeDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultSubscribeDTO;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

class WebSocketEndpointTest {

    private static final String SUBSCRIPTION_ID = "sub-1";

    private final ObjectMapper mapper = JsonMapper.builder()
            .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, false).build();

    private static ResourceDataNotification update(final int value) {
        return new ResourceDataNotification("https://eclipse.org/sensinact/", "model", "provider", "svc", "res",
                value - 1, value, Instant.now(), Integer.class, Map.of());
    }

    /**
     * An update delivered while the notifications received before the
     * subscription id are being queued must be sent after all of them.
     */
    @Test
    void updateDuringPendingDrainIsSentAfterThePendingUpdates() throws Exception {
        final AtomicReference<ClientDataListener> listener = new AtomicReference<>();
        final SensiNactSession userSession = mock(SensiNactSession.class);
        when(userSession.getSessionId()).thenReturn("test");
        // Updates 1 and 2 arrive before the subscription id is known
        doAnswer(i -> {
            final ClientDataListener cdl = i.getArgument(2);
            listener.set(cdl);
            cdl.notify("DATA/model/provider/svc/res", update(1));
            cdl.notify("DATA/model/provider/svc/res", update(2));
            return SUBSCRIPTION_ID;
        }).when(userSession).addListener(anyList(), anyBoolean(), any(), any(), any(), any());

        final List<String> written = new CopyOnWriteArrayList<>();
        final AtomicReference<Thread> racer = new AtomicReference<>();
        final RemoteEndpoint remote = mock(RemoteEndpoint.class);
        doAnswer(i -> {
            final String payload = i.getArgument(0);
            written.add(payload);
            if (racer.get() == null && payload.contains("\"notification\"")) {
                // The first pending update is being queued: deliver update 3 from another
                // thread, as the event delivery thread would, and let it run as far as it can
                final Thread t = new Thread(
                        () -> listener.get().notify("DATA/model/provider/svc/res", update(3)), "delivery");
                racer.set(t);
                t.start();
                awaitBlockedOrTerminated(t);
            }
            i.<WriteCallback>getArgument(1).writeSuccess();
            return null;
        }).when(remote).sendString(anyString(), any(WriteCallback.class));
        final Session session = mock(Session.class);
        when(session.getRemote()).thenReturn(remote);
        when(session.isOpen()).thenReturn(true);

        final WebSocketEndpoint endpoint = new WebSocketEndpoint(mock(WebSocketCreator.class), userSession,
                mock(IQueryHandler.class));
        endpoint.open(session);

        final QuerySubscribeDTO query = new QuerySubscribeDTO();
        query.uri = new SensinactPath("provider", "svc", "res");
        query.requestId = "req";
        endpoint.onMessage(session, mapper.writeValueAsString(query));

        assertTrue(racer.get() != null, "The update was not delivered during the drain");
        racer.get().join(TimeUnit.SECONDS.toMillis(5));

        assertEquals(4, written.size(), () -> "Unexpected messages: " + written);
        final ResultSubscribeDTO result = (ResultSubscribeDTO) mapper.readValue(written.get(0),
                AbstractResultDTO.class);
        assertEquals(SUBSCRIPTION_ID, result.subscriptionId);
        for (int n = 1; n <= 3; n++) {
            final ResultResourceNotificationDTO notification = (ResultResourceNotificationDTO) mapper
                    .readValue(written.get(n), AbstractResultDTO.class);
            assertEquals(SUBSCRIPTION_ID, notification.subscriptionId);
            assertEquals(n, ((ResourceDataNotificationDTO) notification.notification).newValue);
        }
    }

    /**
     * A client can only match an error with its query through the request ID
     */
    @Test
    void errorsCarryTheRequestId() throws Exception {
        final IQueryHandler queryHandler = mock(IQueryHandler.class);
        when(queryHandler.parseFilter(any(), any()))
                .thenThrow(new StatusException(501, "No filter implementation available"))
                .thenThrow(new IllegalStateException("Unexpected"));
        final List<String> written = new CopyOnWriteArrayList<>();
        final RemoteEndpoint remote = mock(RemoteEndpoint.class);
        doAnswer(i -> {
            written.add(i.getArgument(0));
            final WriteCallback callback = i.getArgument(1);
            if (written.size() == 3) {
                // The result of the unsubscription cannot be written
                callback.writeFailed(new Exception("Write failure"));
            } else {
                callback.writeSuccess();
            }
            return null;
        }).when(remote).sendString(anyString(), any(WriteCallback.class));
        final Session session = mock(Session.class);
        when(session.getRemote()).thenReturn(remote);
        when(session.isOpen()).thenReturn(true);
        final WebSocketEndpoint endpoint = new WebSocketEndpoint(mock(WebSocketCreator.class),
                mock(SensiNactSession.class), queryHandler);
        endpoint.open(session);

        final QuerySubscribeDTO subscribe = new QuerySubscribeDTO();
        subscribe.filter = "[]";
        for (final String requestId : List.of("status", "unexpected")) {
            subscribe.requestId = requestId;
            endpoint.onMessage(session, mapper.writeValueAsString(subscribe));
        }
        final QueryUnsubscribeDTO unsubscribe = new QueryUnsubscribeDTO();
        unsubscribe.requestId = "write";
        unsubscribe.subscriptionId = "unknown";
        endpoint.onMessage(session, mapper.writeValueAsString(unsubscribe));

        final List<String> errors = written.stream().map(m -> mapper.readValue(m, AbstractResultDTO.class))
                .map(r -> r.statusCode + " " + r.requestId).toList();
        assertEquals(List.of("501 status", "500 unexpected", "404 write", "500 write"), errors);
    }

    /**
     * A closed connection drops its unsent messages, even when the pool does not
     * close the endpoint
     */
    @Test
    void closeDropsUnsentMessages() {
        final SensiNactSession userSession = mock(SensiNactSession.class);
        when(userSession.getSessionId()).thenReturn("test");
        final List<String> written = new CopyOnWriteArrayList<>();
        final List<WriteCallback> inProgress = new CopyOnWriteArrayList<>();
        // Writes complete only when the test says so
        final RemoteEndpoint remote = mock(RemoteEndpoint.class);
        doAnswer(i -> {
            written.add(i.getArgument(0));
            inProgress.add(i.getArgument(1));
            return null;
        }).when(remote).sendString(anyString(), any(WriteCallback.class));
        final Session session = mock(Session.class);
        when(session.getRemote()).thenReturn(remote);
        when(session.isOpen()).thenReturn(true);

        // The mocked pool does not call close()
        final WebSocketEndpoint endpoint = new WebSocketEndpoint(mock(WebSocketCreator.class), userSession,
                mock(IQueryHandler.class));
        endpoint.open(session);
        // Each invalid query queues an error response: one in progress, one waiting
        endpoint.onMessage(session, "not a query");
        endpoint.onMessage(session, "not a query");
        assertEquals(1, written.size());

        endpoint.onClose(session, 1006, "gone");
        inProgress.get(0).writeFailed(new Exception("connection lost"));
        assertEquals(1, written.size());
    }

    /**
     * Waits until the thread blocks on a monitor, or ends because nothing
     * stopped it
     */
    private static void awaitBlockedOrTerminated(final Thread t) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (t.getState() != Thread.State.BLOCKED && t.getState() != Thread.State.TERMINATED) {
            if (System.nanoTime() > deadline) {
                fail("The delivery thread neither blocked nor completed: " + t.getState());
            }
            Thread.sleep(1);
        }
    }
}
