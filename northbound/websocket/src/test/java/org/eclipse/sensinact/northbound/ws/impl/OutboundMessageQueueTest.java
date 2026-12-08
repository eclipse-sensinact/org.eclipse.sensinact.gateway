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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jetty.websocket.api.RemoteEndpoint;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WriteCallback;
import org.eclipse.jetty.websocket.server.JettyServerUpgradeRequest;
import org.eclipse.sensinact.northbound.query.api.IQueryHandler;
import org.eclipse.sensinact.northbound.security.api.UserInfo;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SensiNactSessionManager;
import org.eclipse.sensinact.northbound.ws.impl.OutboundMessageQueue.OfferResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class OutboundMessageQueueTest {

    /**
     * Messages handed to the remote endpoint, in order
     */
    final List<String> written = new ArrayList<>();

    /**
     * Callbacks of the writes still in progress, in order
     */
    final List<WriteCallback> inProgress = new ArrayList<>();

    Session session;

    @BeforeEach
    void setup() {
        // A remote endpoint that never completes a write on its own, like a stalled client
        final RemoteEndpoint remote = mock(RemoteEndpoint.class);
        doAnswer(i -> {
            written.add(i.getArgument(0));
            inProgress.add(i.getArgument(1));
            return null;
        }).when(remote).sendString(anyString(), any(WriteCallback.class));
        session = mock(Session.class);
        when(session.getRemote()).thenReturn(remote);
        when(session.isOpen()).thenReturn(true);
    }

    @Nested
    class Queue {
        @Test
        void messagesAreWrittenOneAtATimeInOrder() {
            final OutboundMessageQueue queue = new OutboundMessageQueue(10, 1000);
            for (int i = 0; i < 3; i++) {
                assertEquals(OfferResult.QUEUED, queue.offer(session, "m" + i, t -> {
                }));
            }
            assertEquals(List.of("m0"), written);

            inProgress.get(0).writeSuccess();
            assertEquals(List.of("m0", "m1"), written);
            inProgress.get(1).writeSuccess();
            assertEquals(List.of("m0", "m1", "m2"), written);
        }

        @Test
        void writesCompletingImmediatelyDoNotRecurse() {
            final RemoteEndpoint remote = mock(RemoteEndpoint.class);
            doAnswer(i -> {
                written.add(i.getArgument(0));
                i.<WriteCallback>getArgument(1).writeSuccess();
                return null;
            }).when(remote).sendString(anyString(), any(WriteCallback.class));
            when(session.getRemote()).thenReturn(remote);

            final OutboundMessageQueue queue = new OutboundMessageQueue(100_000, Long.MAX_VALUE);
            for (int i = 0; i < 50_000; i++) {
                queue.offer(session, "m" + i, t -> {
                });
            }
            assertEquals(50_000, written.size());
        }

        @Test
        void messageLimit() {
            final OutboundMessageQueue queue = new OutboundMessageQueue(2, 1000);
            // One in progress and two waiting
            for (int i = 0; i < 3; i++) {
                assertEquals(OfferResult.QUEUED, queue.offer(session, "m" + i, t -> {
                }));
            }
            assertEquals(OfferResult.OVERFLOW, queue.offer(session, "m3", t -> {
            }));
            assertEquals(OfferResult.CLOSED, queue.offer(session, "m4", t -> {
            }));

            // The waiting messages were dropped
            inProgress.get(0).writeSuccess();
            assertEquals(List.of("m0"), written);
        }

        @Test
        void characterLimit() {
            final OutboundMessageQueue queue = new OutboundMessageQueue(100, 10);
            assertEquals(OfferResult.QUEUED, queue.offer(session, "in progress", t -> {
            }));
            assertEquals(OfferResult.QUEUED, queue.offer(session, "12345", t -> {
            }));
            assertEquals(OfferResult.QUEUED, queue.offer(session, "67890", t -> {
            }));
            assertEquals(OfferResult.OVERFLOW, queue.offer(session, "x", t -> {
            }));
        }

        @Test
        void failuresAreReportedUntilClosed() {
            final OutboundMessageQueue queue = new OutboundMessageQueue(10, 1000);
            final List<Throwable> failures = new ArrayList<>();
            queue.offer(session, "m0", failures::add);
            queue.offer(session, "m1", failures::add);

            inProgress.get(0).writeFailed(new Exception("first"));
            assertEquals(1, failures.size());

            queue.close();
            inProgress.get(1).writeFailed(new Exception("second"));
            assertEquals(1, failures.size());
        }

        @Test
        void failureOnLostConnectionDropsWaitingMessages() {
            final OutboundMessageQueue queue = new OutboundMessageQueue(10, 1000);
            final List<Throwable> failures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                queue.offer(session, "m" + i, failures::add);
            }

            when(session.isOpen()).thenReturn(false);
            inProgress.get(0).writeFailed(new Exception("connection lost"));

            assertEquals(List.of("m0"), written);
            assertEquals(List.of(), failures);
            assertEquals(OfferResult.CLOSED, queue.offer(session, "m3", failures::add));
        }

        @Test
        void writeCallingBackThenThrowingCompletesOnce() {
            final RemoteEndpoint remote = mock(RemoteEndpoint.class);
            doAnswer(i -> {
                final String payload = i.getArgument(0);
                written.add(payload);
                i.<WriteCallback>getArgument(1).writeSuccess();
                if (payload.equals("m0")) {
                    throw new IllegalStateException("after the callback");
                }
                return null;
            }).when(remote).sendString(anyString(), any(WriteCallback.class));
            when(session.getRemote()).thenReturn(remote);

            final OutboundMessageQueue queue = new OutboundMessageQueue(10, 1000);
            final List<Throwable> failures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                queue.offer(session, "m" + i, failures::add);
            }

            assertEquals(List.of("m0", "m1", "m2"), written);
            assertEquals(List.of(), failures);
        }
    }

    @Nested
    class Configuration {

        SensiNactSessionManager sessionManager;

        JettyServerUpgradeRequest request;

        @BeforeEach
        void setup() {
            final SensiNactSession userSession = mock(SensiNactSession.class);
            when(userSession.getSessionId()).thenReturn("test");
            sessionManager = mock(SensiNactSessionManager.class);
            when(sessionManager.createNewSession(any(), any())).thenReturn(userSession);
            request = mock(JettyServerUpgradeRequest.class);
            when(request.getServletAttribute(WebSocketJettyRegistrar.SENSINACT_USER_INFO))
                    .thenReturn(UserInfo.ANONYMOUS);
        }

        /**
         * Sends invalid queries: each one queues an error response
         */
        void sendQueries(final WebSocketEndpoint endpoint, final int count) {
            endpoint.open(session);
            for (int i = 0; i < count; i++) {
                endpoint.onMessage(session, "not a query");
            }
        }

        @Test
        void configuredLimitsReachTheEndpoint() {
            final WebSocketCreator creator = new WebSocketCreator(sessionManager, mock(IQueryHandler.class), 2,
                    Long.MAX_VALUE);
            final Object endpoint = creator.createWebSocket(request, null);
            assertTrue(endpoint instanceof WebSocketEndpoint);

            // One in progress, two waiting, then the client is disconnected
            sendQueries((WebSocketEndpoint) endpoint, 3);
            verify(session, never()).disconnect();
            sendQueries((WebSocketEndpoint) endpoint, 1);
            verify(session).disconnect();
        }

        @Test
        void defaultLimits() {
            final WebSocketCreator creator = new WebSocketCreator(sessionManager, mock(IQueryHandler.class));
            sendQueries((WebSocketEndpoint) creator.createWebSocket(request, null), 20);
            verify(session, never()).disconnect();
            assertEquals(1, written.size());
        }
    }
}
