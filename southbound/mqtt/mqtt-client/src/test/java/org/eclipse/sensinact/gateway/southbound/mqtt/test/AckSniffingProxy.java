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
package org.eclipse.sensinact.gateway.southbound.mqtt.test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;

/**
 * TCP proxy between an MQTT client and a broker, which counts the PUBACK
 * packets sent by the client. The acknowledgement of a message is only visible
 * on the wire, and this avoids mocking the Paho client.
 */
public class AckSniffingProxy implements AutoCloseable {

    private static final int MQTT_PUBACK = 4;

    private final ServerSocket serverSocket;
    private final int brokerPort;

    private volatile CountDownLatch acked = new CountDownLatch(1);

    /**
     * @param proxyPort  Port the client connects to
     * @param brokerPort Port of the broker on the loopback interface
     */
    public AckSniffingProxy(final int proxyPort, final int brokerPort) throws IOException {
        this.brokerPort = brokerPort;
        this.serverSocket = new ServerSocket(proxyPort, 5, InetAddress.getByName("127.0.0.1"));
        startDaemon(this::acceptLoop, "mqtt-ack-test-proxy");
    }

    /**
     * Latch released when a PUBACK goes from the client to the broker. It is
     * replaced by {@link #reset()}.
     */
    public CountDownLatch acked() {
        return acked;
    }

    public void reset() {
        acked = new CountDownLatch(1);
    }

    @Override
    public void close() throws IOException {
        serverSocket.close();
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                final Socket client = serverSocket.accept();
                final Socket upstream = new Socket("127.0.0.1", brokerPort);
                startDaemon(() -> pump(client, upstream, true), "mqtt-ack-test-pump");
                startDaemon(() -> pump(upstream, client, false), "mqtt-ack-test-pump");
            } catch (IOException e) {
                // The proxy was closed
                return;
            }
        }
    }

    private void pump(final Socket from, final Socket to, final boolean inspect) {
        try (from; to) {
            final OutputStream out = to.getOutputStream();
            if (inspect) {
                forwardPackets(new DataInputStream(from.getInputStream()), out);
            } else {
                from.getInputStream().transferTo(out);
            }
        } catch (IOException e) {
            // Connection closed
        }
    }

    /**
     * Forwards MQTT packets one by one, reporting the PUBACK ones
     */
    private void forwardPackets(final DataInputStream in, final OutputStream out) throws IOException {
        while (true) {
            final int first = in.read();
            if (first < 0) {
                return;
            }
            // Remaining length is a variable length integer
            final ByteArrayOutputStream lengthBytes = new ByteArrayOutputStream();
            int remaining = 0;
            int multiplier = 1;
            int lengthByte;
            do {
                lengthByte = in.readUnsignedByte();
                lengthBytes.write(lengthByte);
                remaining += (lengthByte & 0x7F) * multiplier;
                multiplier *= 128;
            } while ((lengthByte & 0x80) != 0);

            final byte[] body = new byte[remaining];
            in.readFully(body);
            out.write(first);
            out.write(lengthBytes.toByteArray());
            out.write(body);
            out.flush();

            if ((first >> 4) == MQTT_PUBACK) {
                acked.countDown();
            }
        }
    }

    private static void startDaemon(final Runnable task, final String name) {
        final Thread t = new Thread(task, name);
        t.setDaemon(true);
        t.start();
    }
}
