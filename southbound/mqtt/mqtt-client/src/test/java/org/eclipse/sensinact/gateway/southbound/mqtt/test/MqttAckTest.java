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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.sensinact.gateway.southbound.mqtt.api.IMqttMessageListener;
import org.eclipse.sensinact.gateway.southbound.mqtt.impl.MqttClientConfiguration;
import org.eclipse.sensinact.gateway.southbound.mqtt.impl.MqttClientHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import io.moquette.broker.Server;
import io.moquette.broker.config.IConfig;
import io.moquette.broker.config.MemoryConfig;

/**
 * Checks when the handler acknowledges a QoS 1 message to the broker
 */
public class MqttAckTest {

    private static final int BROKER_PORT = 2184;
    private static final int PROXY_PORT = 2185;
    private static final String TOPIC = "sensinact/mqtt/ack/foo";

    private static Server server;
    private static AckSniffingProxy proxy;

    private MqttClient publisher;
    private MqttClientHandler handler;

    @BeforeAll
    static void startServer() throws Exception {
        server = new Server();
        IConfig config = new MemoryConfig(new Properties());
        config.setProperty(IConfig.HOST_PROPERTY_NAME, "127.0.0.1");
        config.setProperty(IConfig.PORT_PROPERTY_NAME, String.valueOf(BROKER_PORT));
        server.startServer(config);
        proxy = new AckSniffingProxy(PROXY_PORT, BROKER_PORT);
    }

    @AfterAll
    static void stopServer() throws Exception {
        proxy.close();
        server.stopServer();
    }

    @BeforeEach
    void start() throws Exception {
        proxy.reset();

        publisher = new MqttClient("tcp://127.0.0.1:" + BROKER_PORT, MqttClient.generateClientId());
        final MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        publisher.connect(options);

        // The handler connects through the proxy, to see its acknowledgements
        handler = new MqttClientHandler();
        final MqttClientConfiguration config = Mockito.mock(MqttClientConfiguration.class);
        Mockito.when(config.id()).thenReturn("ack");
        Mockito.when(config.host()).thenReturn("127.0.0.1");
        Mockito.when(config.port()).thenReturn(PROXY_PORT);
        Mockito.when(config.topics()).thenReturn(new String[] { TOPIC });
        handler.activate(config);
    }

    @AfterEach
    void stop() throws Exception {
        handler.deactivate();
        publisher.disconnect();
        publisher.close();
    }

    @Test
    void acknowledgeOnlyAfterListenersReturned() throws Exception {
        final CountDownLatch inListener = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        handler.addListener((handlerId, topic, msg) -> {
            inListener.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, Map.of(IMqttMessageListener.MQTT_TOPICS_FILTERS, new String[] { TOPIC }));

        publisher.publish(TOPIC, "x".getBytes(StandardCharsets.UTF_8), 1, false);

        assertTrue(inListener.await(5, TimeUnit.SECONDS), "Listener was not called");
        assertFalse(proxy.acked().await(1, TimeUnit.SECONDS), "Acknowledged while the listener was still running");

        release.countDown();
        assertTrue(proxy.acked().await(5, TimeUnit.SECONDS), "Not acknowledged after the listener returned");
    }

    @Test
    void acknowledgeWhenListenerFails() throws Exception {
        handler.addListener((handlerId, topic, msg) -> {
            throw new IllegalStateException("expected by the test");
        }, Map.of(IMqttMessageListener.MQTT_TOPICS_FILTERS, new String[] { TOPIC }));

        publisher.publish(TOPIC, "x".getBytes(StandardCharsets.UTF_8), 1, false);

        assertTrue(proxy.acked().await(5, TimeUnit.SECONDS), "Not acknowledged after the listener failed");
    }
}
