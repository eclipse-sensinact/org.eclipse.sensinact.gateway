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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.WriteCallback;

/**
 * Bounded queue of text messages sent to a single WebSocket client.
 *
 * Messages are written with the asynchronous Jetty API, one at a time, so that
 * they reach the client in the order they were offered. Offering a message
 * never waits for the network: callers can be event delivery threads shared
 * with the rest of the gateway.
 */
final class OutboundMessageQueue {

    /**
     * Outcome of an offer
     */
    enum OfferResult {
        /** The message will be sent */
        QUEUED,
        /** The queue limits were exceeded: the queue is now closed and empty */
        OVERFLOW,
        /** The queue was already closed: the message was dropped */
        CLOSED
    }

    private record Message(Session session, String payload, Consumer<Throwable> onFailure) {
    }

    private final int maxMessages;

    private final long maxCharacters;

    private final Object lock = new Object();

    private final Deque<Message> queue = new ArrayDeque<>();

    private long queuedCharacters;

    private boolean sending;

    private boolean closed;

    /**
     * @param maxMessages   maximum number of messages waiting to be sent
     * @param maxCharacters maximum number of characters waiting to be sent
     */
    OutboundMessageQueue(final int maxMessages, final long maxCharacters) {
        this.maxMessages = maxMessages;
        this.maxCharacters = maxCharacters;
    }

    /**
     * Queues a message and starts sending it if no other write is in progress
     *
     * @param session   the WebSocket session to write to
     * @param payload   the text message
     * @param onFailure called if the message cannot be written
     * @return the outcome, {@link OfferResult#OVERFLOW} being returned only once
     */
    OfferResult offer(final Session session, final String payload, final Consumer<Throwable> onFailure) {
        synchronized (lock) {
            if (closed) {
                return OfferResult.CLOSED;
            }
            // A single message is always accepted when nothing waits, whatever its size
            if (!queue.isEmpty() && (queue.size() >= maxMessages
                    || queuedCharacters + payload.length() > maxCharacters)) {
                closeInternal();
                return OfferResult.OVERFLOW;
            }
            queue.add(new Message(session, payload, onFailure));
            queuedCharacters += payload.length();
            if (sending) {
                return OfferResult.QUEUED;
            }
            sending = true;
        }
        drain();
        return OfferResult.QUEUED;
    }

    /**
     * Drops the waiting messages and rejects any further one
     */
    void close() {
        synchronized (lock) {
            closeInternal();
        }
    }

    private boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    private void closeInternal() {
        closed = true;
        queue.clear();
        queuedCharacters = 0;
    }

    /**
     * Writes queued messages until one completes asynchronously or the queue is
     * empty. Writes completing on the calling thread loop here instead of
     * recursing through their callback.
     */
    private void drain() {
        while (true) {
            final Message message;
            synchronized (lock) {
                message = queue.poll();
                if (message == null) {
                    sending = false;
                    return;
                }
                queuedCharacters -= message.payload().length();
            }

            final SendCallback callback = new SendCallback(message);
            try {
                message.session().getRemote().sendString(message.payload(), callback);
            } catch (Throwable t) {
                callback.writeFailed(t);
            }

            if (callback.handOver()) {
                // The callback resumes draining when the write completes
                return;
            }
        }
    }

    private class SendCallback implements WriteCallback {

        private static final int PENDING = 0;
        private static final int COMPLETED = 1;
        private static final int HANDED_OVER = 2;

        private final Message message;

        private final AtomicInteger state = new AtomicInteger(PENDING);

        private final AtomicBoolean done = new AtomicBoolean();

        SendCallback(final Message message) {
            this.message = message;
        }

        @Override
        public void writeSuccess() {
            complete(null);
        }

        @Override
        public void writeFailed(final Throwable t) {
            complete(t);
        }

        private void complete(final Throwable failure) {
            if (!done.compareAndSet(false, true)) {
                // A write that called back then threw: a second drain would break the order
                return;
            }
            if (failure != null) {
                if (!message.session().isOpen()) {
                    // The connection is gone: every waiting message would fail the same way
                    close();
                } else if (!isClosed()) {
                    // Failures after close() come from the connection being shut down on purpose
                    message.onFailure().accept(failure);
                }
            }
            if (!state.compareAndSet(PENDING, COMPLETED)) {
                // The sending thread has left drain(): resume here
                drain();
            }
        }

        /**
         * {@return true if the write is still in progress and its completion now
         * owns the draining, false if it already completed}
         */
        boolean handOver() {
            return state.compareAndSet(PENDING, HANDED_OVER);
        }
    }
}
