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
package org.eclipse.sensinact.gateway.northbound.sensorthings.mqtt.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.eclipse.paho.client.mqttv3.IMqttAsyncClient;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttMessageListener;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttCallback;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.sensinact.core.command.AbstractSensinactCommand;
import org.eclipse.sensinact.core.command.GatewayThread;
import org.eclipse.sensinact.core.model.SensinactModelManager;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.core.push.dto.GenericDto;
import org.eclipse.sensinact.core.twin.SensinactDigitalTwin;
import org.eclipse.sensinact.core.twin.SensinactProvider;
import org.eclipse.sensinact.gateway.geojson.Feature;
import org.eclipse.sensinact.gateway.geojson.GeoJsonType;
import org.eclipse.sensinact.gateway.geojson.Point;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.eclipse.sensinact.sensorthings.sensing.dto.Datastream;
import org.eclipse.sensinact.sensorthings.sensing.dto.FeatureOfInterest;
import org.eclipse.sensinact.sensorthings.sensing.dto.HistoricalLocation;
import org.eclipse.sensinact.sensorthings.sensing.dto.Location;
import org.eclipse.sensinact.sensorthings.sensing.dto.Observation;
import org.eclipse.sensinact.sensorthings.sensing.dto.ObservedProperty;
import org.eclipse.sensinact.sensorthings.sensing.dto.Sensor;
import org.eclipse.sensinact.sensorthings.sensing.dto.Thing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.common.annotation.Property;
import org.osgi.test.common.annotation.config.WithFactoryConfiguration;
import org.osgi.util.promise.Promise;
import org.osgi.util.promise.PromiseFactory;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

@WithFactoryConfiguration(factoryPid = "sensiNact.northbound.sensorthings.mqtt", properties = {
        @Property(key = "port", value = "13579"), @Property(key = "websocket.enable", value = "false") })
public class InsecureMqttNotificationsSensinactTest {

    @InjectService
    DataUpdate push;

    @InjectService
    GatewayThread thread;

    private IMqttAsyncClient client;

    private BlockingQueue<String> messages = new ArrayBlockingQueue<>(64);

    private IMqttMessageListener listener;

    private ObjectMapper mapper;

    private int lastValue;

    @BeforeEach
    void start() throws Exception {
        client = new MqttAsyncClient(getMqttURL(), "test-client");
        MqttConnectOptions options = new MqttConnectOptions();
        options.setAutomaticReconnect(true);
        options.setConnectionTimeout(500);
        boolean connected = false;
        for (int i = 0; i < 5; i++) {
            try {
                client.connect(options).waitForCompletion(1000);
                connected = true;
            } catch (MqttException e) {
                e.printStackTrace();
                if (e.getCause() instanceof ConnectException) {
                    Thread.sleep(500);
                    continue;
                }
                throw e;
            }
            break;
        }

        if (!connected) {
            fail("Not connected to the MQTT broker");
        }

        listener = (t, m) -> messages.put(new String(m.getPayload(), StandardCharsets.UTF_8));

        mapper = JsonMapper.builder()
                .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, true).build();
    }

    protected String getMqttURL() {
        return "tcp://127.0.0.1:13579";
    }

    @AfterEach
    void stop() throws Exception {
        try {
            client.disconnect(500).waitForCompletion(1000);
        } catch (MqttException e) {
            // Swallow it
        }
        messages.clear();

        thread.execute(new AbstractSensinactCommand<Void>() {
            @Override
            protected Promise<Void> call(final SensinactDigitalTwin twin, final SensinactModelManager modelMgr,
                    final PromiseFactory promiseFactory) {
                twin.getProviders().forEach(SensinactProvider::delete);
                return promiseFactory.resolved(null);
            }
        }).getValue();
    }

    protected void createResource(String provider, String service, String resource, Object value) {
        createResource(provider, service, resource, value, null);
    }

    protected void createResource(String provider, String service, String resource, Object value, Instant instant) {
        GenericDto dto = new GenericDto();
        dto.provider = provider;
        dto.service = service;
        dto.resource = resource;
        dto.type = value.getClass();
        dto.value = value;
        dto.timestamp = instant;
        try {
            push.pushUpdate(dto).getValue();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    protected void updateMetadata(String provider, String service, String resource, String key, Object value) {
        GenericDto dto = new GenericDto();
        dto.provider = provider;
        dto.service = service;
        dto.resource = resource;
        dto.metadata = Map.of(key, value);
        try {
            push.pushUpdate(dto).getValue();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private <T> List<T> readMessages(int expected, Class<T> type)
            throws InterruptedException, JacksonException, DatabindException {
        List<T> streams = new ArrayList<>();

        String message = messages.poll(1500, TimeUnit.MILLISECONDS);
        for (int i = 0; i < expected; i++) {
            assertNotNull(message, () -> "Received " + streams.size() + " messages");
            streams.add(mapper.readValue(message, type));
            message = messages.poll(500, TimeUnit.MILLISECONDS);
        }
        assertNull(message);

        return streams;
    }

    /**
     * Moquette calls the subscription listener in a single thread: hold that thread
     * to control when the listener is called.
     */
    private class ListenerHold implements AutoCloseable {

        private final Semaphore held = new Semaphore(0);
        private final Semaphore release = new Semaphore(0);
        private final Logger logger = (Logger) LoggerFactory
                .getLogger("org.eclipse.sensinact.gateway.northbount.sensorthings.mqtt.SensorthingsMqttNorthbound");
        // The listener logs a warning when it receives a filter with a wildcard
        private final UnsynchronizedAppenderBase<ILoggingEvent> blocker = new UnsynchronizedAppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getMessage().contains("contains wildcards")) {
                    held.release();
                    try {
                        release.tryAcquire(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        };

        ListenerHold() {
            blocker.setContext(logger.getLoggerContext());
            blocker.start();
            logger.addAppender(blocker);
        }

        /**
         * Holds the thread once it has handled the previous events
         */
        void request() throws MqttException {
            client.subscribe("blocker/#", 0).waitForCompletion(5000);
        }

        void await() throws InterruptedException {
            assertTrue(held.tryAcquire(10, TimeUnit.SECONDS), "Subscription listener not held");
        }

        void release() {
            release.release();
        }

        @Override
        public void close() {
            release.release(100);
            logger.detachAppender(blocker);
        }
    }

    /**
     * Waits for the listener to handle all the previous events
     */
    private void flushListener() throws Exception {
        try (ListenerHold hold = new ListenerHold()) {
            hold.request();
            hold.await();
        }
    }

    @Test
    public void testNotificationRightAfterSuback() throws Exception {
        try (ListenerHold hold = new ListenerHold()) {
            hold.request();
            hold.await();

            client.subscribe("v1.1/Things(suback)/name", 0, listener).waitForCompletion(5000);
            createResource("suback", "bar", "foobar", 42);

            assertEquals(Map.of("name", "suback"), readMessages(1, Map.class).get(0));
        }
    }

    /**
     * Ends the subscription of a client
     */
    private interface SubscriptionEnd {
        void end(MqttAsyncClient client, String topic) throws Exception;
    }

    private final List<MqttAsyncClient> otherClients = new ArrayList<>();

    @AfterEach
    void closeOtherClients() {
        for (MqttAsyncClient c : otherClients) {
            try {
                if (c.isConnected()) {
                    c.disconnect(0).waitForCompletion(5000);
                }
                c.close(true);
            } catch (MqttException e) {
                // Already being closed by the broker
            }
        }
    }

    private MqttAsyncClient newClient(String clientId, BlockingQueue<String> received) throws MqttException {
        MqttAsyncClient c = new MqttAsyncClient(getMqttURL(), clientId, null);
        otherClients.add(c);
        c.setCallback(new MqttCallback() {
            @Override
            public void messageArrived(String topic, MqttMessage message) {
                received.add(new String(message.getPayload(), StandardCharsets.UTF_8));
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
            }

            @Override
            public void connectionLost(Throwable cause) {
            }
        });
        return c;
    }

    private void connect(MqttAsyncClient c, boolean cleanSession) throws MqttException {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(cleanSession);
        c.connect(options).waitForCompletion(5000);
    }

    /**
     * Moquette closes the connection if the SUBSCRIBE arrives before it has finished
     * to handle the CONNECT: try again in that case
     */
    private MqttAsyncClient subscribe(String clientId, boolean cleanSession, String topic,
            BlockingQueue<String> received) throws MqttException {
        for (int i = 0;; i++) {
            MqttAsyncClient c = newClient(clientId, received);
            connect(c, cleanSession);
            try {
                c.subscribe(topic, 0).waitForCompletion(5000);
                return c;
            } catch (MqttException e) {
                if (i == 5) {
                    throw e;
                }
            }
        }
    }

    /**
     * A topic with its own mapper, notified of each value
     */
    private String topic(String id) {
        return "v1.1/Observations?$select=result," + id;
    }

    /**
     * Updates the resource and waits for the notifications
     */
    private void publish(Map<String, BlockingQueue<String>> receivers) throws Exception {
        createResource("leak", "bar", "foobar", ++lastValue);
        String expected = "{\"result\":" + lastValue + "}";
        for (Map.Entry<String, BlockingQueue<String>> receiver : receivers.entrySet()) {
            String message;
            do {
                message = receiver.getValue().poll(5, TimeUnit.SECONDS);
                assertNotNull(message, receiver.getKey() + " not notified of " + lastValue);
            } while (!expected.equals(message));
        }
    }

    /**
     * Records the topics published by the broker, with or without a subscriber
     */
    private class PublicationRecorder extends UnsynchronizedAppenderBase<ILoggingEvent> implements AutoCloseable {

        private final Set<String> published = ConcurrentHashMap.newKeySet();
        private final Logger logger = (Logger) LoggerFactory.getLogger("io.moquette.broker.PostOffice");

        PublicationRecorder() throws MqttException {
            client.subscribe(topic("witness"), 0, listener).waitForCompletion(5000);
            setContext(logger.getLoggerContext());
            start();
            logger.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            if (event.getMessage().startsWith("Sending internal PUBLISH message")) {
                published.add(String.valueOf(event.getArgumentArray()[0]));
            }
        }

        /**
         * The notifications are handled in order by a single thread: those of the first
         * update are all published once the second one is received.
         */
        Set<String> getPublished() throws Exception {
            published.clear();
            publish(Map.of("witness", messages));
            publish(Map.of("witness", messages));
            return Set.copyOf(published);
        }

        @Override
        public void close() {
            logger.detachAppender(this);
        }
    }

    /**
     * Nothing must be published for a subscription which has ended, even without an
     * UNSUBSCRIBE. The other ones must still be notified once the ended ones have
     * been removed.
     */
    @Test
    public void testSubscriptionsCleanup() throws Exception {
        // Subscriptions to keep, older than the ended ones
        Map<String, BlockingQueue<String>> kept = new HashMap<>();

        // UNSUBSCRIBE from a client which is not the subscriber
        kept.put("stranger", new LinkedBlockingQueue<>());
        subscribe("stranger", true, topic("stranger"), kept.get("stranger"));
        client.unsubscribe(topic("stranger")).waitForCompletion(5000);

        // UNSUBSCRIBE handled after the SUBACK of a new subscription
        for (String id : List.of("same", "other")) {
            kept.put(id, new LinkedBlockingQueue<>());
            MqttAsyncClient previous = subscribe(id, true, topic(id), kept.get(id));
            MqttAsyncClient next = "same".equals(id) ? previous
                    : subscribe("other-next", true, topic("unused"), kept.get(id));
            flushListener();
            try (ListenerHold hold = new ListenerHold()) {
                hold.request();
                hold.await();
                previous.unsubscribe(topic(id)).waitForCompletion(5000);
                hold.request();
                next.subscribe(topic(id), 0).waitForCompletion(5000);
                hold.release();
                hold.await();
                publish(Map.of(id, kept.get(id)));
            }
        }

        // New subscription of a client which takes over its previous connection
        kept.put("again", new LinkedBlockingQueue<>());
        subscribe("again", true, topic("again"), new LinkedBlockingQueue<>());
        subscribe("again", true, topic("again"), kept.get("again"));

        // Persistent session resumed before the end of its connection is handled
        kept.put("late", new LinkedBlockingQueue<>());
        MqttAsyncClient late = subscribe("late", false, topic("late"), kept.get("late"));
        try (ListenerHold hold = new ListenerHold()) {
            hold.request();
            hold.await();
            late.disconnect().waitForCompletion(5000);
            connect(late, false);
        }
        flushListener();
        publish(kept);

        Map<String, SubscriptionEnd> ends = Map.of( //
                "disconnect", (c, t) -> c.disconnect().waitForCompletion(5000), //
                "lost", (c, t) -> c.disconnectForcibly(0, 0, false), //
                "takeover", (c, t) -> connect(newClient(c.getClientId(), new LinkedBlockingQueue<>()), true), //
                "unsubscribe", (c, t) -> {
                    c.subscribe(t, 0).waitForCompletion(5000);
                    c.unsubscribe(t).waitForCompletion(5000);
                });
        BlockingQueue<String> resumed = new LinkedBlockingQueue<>();
        MqttAsyncClient toResume = null;
        Set<String> ended = new HashSet<>();
        try (PublicationRecorder recorder = new PublicationRecorder()) {
            for (boolean cleanSession : List.of(true, false)) {
                for (Map.Entry<String, SubscriptionEnd> e : ends.entrySet()) {
                    String id = e.getKey() + "-" + cleanSession;
                    MqttAsyncClient c = subscribe(id, cleanSession, topic(id), resumed);
                    ended.add(topic(id));
                    assertTrue(recorder.getPublished().contains(topic(id)), id + ": not published");
                    e.getValue().end(c, topic(id));
                    if ("disconnect-false".equals(id)) {
                        toResume = c;
                    }
                }
            }

            Instant deadline = Instant.now().plusSeconds(30);
            Set<String> leaks;
            do {
                Thread.sleep(500);
                leaks = new HashSet<>(recorder.getPublished());
                leaks.retainAll(ended);
            } while (!leaks.isEmpty() && Instant.now().isBefore(deadline));
            assertEquals(Set.of(), leaks, "Still published");
        }

        publish(kept);

        // The client does not send again the subscriptions of a persistent session
        connect(toResume, false);
        publish(Map.of("resumed", resumed));
    }

    @Nested
    public class DatastreamsTests {

        @Test
        public void testDatastreamsCollection() throws Exception {
            client.subscribe("v1.1/Datastreams", 0, listener).waitForCompletion(5000);
            // We must use a different model as otherwise the other tests interfere
            // by including other resources
            createResource("data", "bar", "foobar", 17);
            List<Datastream> streams = readMessages(10, Datastream.class);
            // Creation in sorted event order (p/s/r uri)
            int i = 0;
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), streams.get(i++).name());
            assertEquals("foobar", streams.get(i++).name());
            // metadata update in sorted event order (p/s/r uri)
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), streams.get(i++).name());
            assertEquals("foobar", streams.get(i).name());
            Point p = new Point(34d, 12d);
            createResource("data", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);
            streams = readMessages(8, Datastream.class);
            streams.forEach(d -> System.err.println(d.name()));
            // location creation
            i = 0;
            assertEquals(ProviderPackage.Literals.ADMIN__LOCATION.getName(), streams.get(i++).name());
            // location metadata update
            assertEquals(ProviderPackage.Literals.ADMIN__LOCATION.getName(), streams.get(i++).name());
            // location value update
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__LOCATION.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), streams.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), streams.get(i++).name());
            assertEquals("foobar", streams.get(i).name());
        }

        @Test
        public void testDatastreamsWithId() throws Exception {
            client.subscribe("v1.1/Datastreams(foo~bar~fizzbuzz)", 0, listener).waitForCompletion(5000);
            createResource("foo", "bar", "foobar", 17);
            createResource("foo", "bar", "fizzbuzz", 42);
            Point p = new Point(34d, 12d);
            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);
            List<Datastream> streams = readMessages(3, Datastream.class);
            // Creation, metadata update, location update
            assertEquals("fizzbuzz", streams.get(0).name());
            assertEquals("fizzbuzz", streams.get(1).name());
            assertEquals("fizzbuzz", streams.get(2).name());
        }

        @Test
        public void testDatastreamsWithIdAndSelection() throws Exception {
            client.subscribe("v1.1/Datastreams(foo~bar~fizzbuzz)?$select=@iot.id,name", 0, listener)
                    .waitForCompletion(5000);
            createResource("foo", "bar", "foobar", 17);
            createResource("foo", "bar", "fizzbuzz", 42);
            Point p = new Point(34d, 12d);
            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);
            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(3, Map.class);
            // Creation, metadata update, location update
            for (@SuppressWarnings("rawtypes")
            Map m : streams) {
                assertEquals(Set.of("@iot.id", "name"), m.keySet());
                assertEquals("fizzbuzz", m.get("name"));
                assertEquals("foo~bar~fizzbuzz", m.get("@iot.id"));
            }
        }

        @Test
        public void testDatastreamsWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/Datastreams(foo~bar~fizzbuzz)/name", 0, listener).waitForCompletion(5000);

            createResource("fizz", "buzz", "fizzbuzz", 42);
            createResource("foo", "bar", "fizzbuzz", 42);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(3, Map.class);

            updateMetadata("foo", "bar", "fizzbuzz", ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), "foobar");

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "fizzbuzz"), streams.get(0));
            assertEquals(Map.of("name", "fizzbuzz"), streams.get(1));
            assertEquals(Map.of("name", "fizzbuzz"), streams.get(2));
            assertEquals(Map.of("name", "foobar"), streams.get(3));

        }
    }

    @Nested
    public class FeaturesOfInterestTests {

        @Test
        public void testFeaturesOfInterestCollection() throws Exception {

            client.subscribe("v1.1/FeaturesOfInterest", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);

            List<FeatureOfInterest> fois = readMessages(1, FeatureOfInterest.class);

            assertEquals("foo", fois.get(0).name());
            assertEquals("foo", fois.get(0).id());
        }

        @Test
        public void testFeaturesOfInterestWithId() throws Exception {

            client.subscribe("v1.1/FeaturesOfInterest(bar)", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);

            List<FeatureOfInterest> fois = readMessages(1, FeatureOfInterest.class);

            assertEquals("bar", fois.get(0).name());
            assertEquals("bar", fois.get(0).id());

        }

        @Test
        public void testFeaturesOfInterestWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/FeaturesOfInterest(bar)?$select=@iot.id,name", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p);

            @SuppressWarnings("rawtypes")
            List<Map> fois = readMessages(1, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : fois) {
                assertEquals(Set.of("@iot.id", "name"), m.keySet());
                assertEquals("bar", m.get("name"));
                assertEquals("bar", m.get("@iot.id"));
            }
        }

        @Test
        public void testFeaturesOfInterestWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/FeaturesOfInterest(bar)/name", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);
            Feature f = new Feature("test", p, Map.of("name", "fizzbuzz"), null, null);

            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), f);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(1, Map.class);

            f = new Feature(f.id(), f.geometry(), Map.of("name", "foobar"), f.bbox(), f.foreignMembers());
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), f);

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "fizzbuzz"), streams.get(0));
            assertEquals(Map.of("name", "foobar"), streams.get(1));

        }
    }

    @Nested
    public class HistoricalLocationsTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testHistoricalLocationsCollection() throws Exception {

            client.subscribe("v1.1/HistoricalLocations", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            List<HistoricalLocation> hls = readMessages(1, HistoricalLocation.class);

            assertEquals(testTime, hls.get(0).time());
            assertEquals("foo~", String.valueOf(hls.get(0).id()).substring(0, 4));
        }

        @Test
        public void testHistoricalLocationsWithId() throws Exception {

            client.subscribe("v1.1/HistoricalLocations(bar)", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            List<HistoricalLocation> hls = readMessages(1, HistoricalLocation.class);

            assertEquals(testTime, hls.get(0).time());
            assertEquals("bar~", String.valueOf(hls.get(0).id()).substring(0, 4));

        }

        @Test
        public void testHistoricalLocationsWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/HistoricalLocations(bar)?$select=@iot.id,time", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> hls = readMessages(1, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : hls) {
                assertEquals(Set.of("@iot.id", "time"), m.keySet());
                assertEquals(testTime.toString(), m.get("time"));
                assertEquals("bar~", String.valueOf(m.get("@iot.id")).substring(0, 4));
            }
        }

    }

    @Nested
    public class LocationsTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testLocationsCollection() throws Exception {

            client.subscribe("v1.1/Locations", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            List<Location> hls = readMessages(1, Location.class);

            assertEquals(GeoJsonType.Point, hls.get(0).location().type());
            assertEquals("foo~", String.valueOf(hls.get(0).id()).substring(0, 4));
        }

        @Test
        public void testLocationsWithId() throws Exception {

            client.subscribe("v1.1/Locations(bar)", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            List<Location> hls = readMessages(1, Location.class);

            assertEquals(GeoJsonType.Point, hls.get(0).location().type());
            assertEquals("bar~", String.valueOf(hls.get(0).id()).substring(0, 4));

        }

        @SuppressWarnings("unchecked")
        @Test
        public void testLocationsWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/Locations(bar)?$select=@iot.id,location", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), p, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> hls = readMessages(1, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : hls) {
                assertEquals(Set.of("@iot.id", ProviderPackage.Literals.ADMIN__LOCATION.getName()), m.keySet());
                assertEquals(GeoJsonType.Point.name(),
                        ((Map<String, Object>) m.get(ProviderPackage.Literals.ADMIN__LOCATION.getName())).get("type"));
                assertEquals("bar~", String.valueOf(m.get("@iot.id")).substring(0, 4));
            }
        }

        @Test
        public void testLocationsWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/Locations(bar)/name", 0, listener).waitForCompletion(5000);

            Point p = new Point(34d, 12d);
            Feature f = new Feature("test", p, Map.of("name", "fizzbuzz"), null, null);

            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), f);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(1, Map.class);

            f = new Feature(f.id(), f.geometry(), Map.of("name", "foobar"), f.bbox(), f.foreignMembers());
            createResource("bar", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__LOCATION.getName(), f);

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "fizzbuzz"), streams.get(0));
            assertEquals(Map.of("name", "foobar"), streams.get(1));

        }
    }

    @Nested
    public class ObservationsTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testObservationsCollection() throws Exception {

            client.subscribe("v1.1/Observations", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);

            List<Observation> obs = readMessages(5, Observation.class);

            assertNull(obs.get(0).result());
            assertEquals(testTime, obs.get(0).resultTime());

            assertEquals("foo", obs.get(1).result());
            assertEquals(testTime, obs.get(1).resultTime());
            assertEquals(
                    "foo~" + ProviderPackage.Literals.PROVIDER__ADMIN.getName() + "~"
                            + ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(),
                    String.valueOf(obs.get(1).id()).substring(0, 22));

            assertEquals(testTime, obs.get(2).resultTime());
            assertEquals(
                    "foo~" + ProviderPackage.Literals.PROVIDER__ADMIN.getName() + "~"
                            + ProviderPackage.Literals.ADMIN__MODEL.getName(),
                    String.valueOf(obs.get(2).id()).substring(0, 15));

            assertEquals(testTime, obs.get(3).resultTime());
            assertEquals(
                    "foo~" + ProviderPackage.Literals.PROVIDER__ADMIN
                            .getName() + "~" + ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(),
                    String.valueOf(obs.get(3).id()).substring(0,
                            ("foo~" + ProviderPackage.Literals.PROVIDER__ADMIN.getName() + "~"
                                    + ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName()).length()));

            assertEquals(42, obs.get(4).result());
            assertEquals(testTime, obs.get(4).resultTime());
            assertEquals("foo~bar~foobar", String.valueOf(obs.get(4).id()).substring(0, 14));
        }

        @Test
        public void testObservationsWithId() throws Exception {

            client.subscribe("v1.1/Observations(foo~bar~fizzbuzz)", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            List<Observation> obs = readMessages(1, Observation.class);

            assertEquals(17, obs.get(0).result());
            assertEquals(testTime, obs.get(0).resultTime());
            assertEquals("foo~bar~fizzbuzz", String.valueOf(obs.get(0).id()).substring(0, 16));

        }

        @Test
        public void testObservationsWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/Observations(foo~bar~fizzbuzz)?$select=@iot.id,result", 0, listener)
                    .waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> obs = readMessages(1, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : obs) {
                assertEquals(Set.of("@iot.id", "result"), m.keySet());
                assertEquals(17, m.get("result"));
                assertEquals("foo~bar~fizzbuzz", String.valueOf(m.get("@iot.id")).substring(0, 16));
            }
        }

        @Test
        public void testObservationsWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/Observations(foo~bar~fizzbuzz)/phenomenonTime", 0, listener).waitForCompletion(5000);

            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

            Instant first = now.minus(Duration.ofSeconds(30));

            createResource("foo", "bar", "fizzbuzz", 42, first);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(1, Map.class);

            createResource("foo", "bar", "fizzbuzz", 42, now);

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("phenomenonTime", first.toString()), streams.get(0));
            assertEquals(Map.of("phenomenonTime", now.toString()), streams.get(1));

        }

    }

    @Nested
    public class ObservedPropertiesTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testObservedPropertiesCollection() throws Exception {

            client.subscribe("v1.1/ObservedProperties", 0, listener).waitForCompletion(5000);

            // We must use a different model as otherwise the other tests interfere
            createResource("obs", "bar", "foobar", 42, testTime);

            List<ObservedProperty> obs = readMessages(10, ObservedProperty.class);

            // Creation
            int i = 0;
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), obs.get(i++).name());
            assertEquals("foobar", obs.get(i++).name());

            // metadata update
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), obs.get(i++).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), obs.get(i++).name());
            assertEquals("foobar", obs.get(i++).name());

        }

        @Test
        public void testObservedPropertiesWithId() throws Exception {

            client.subscribe("v1.1/ObservedProperties(foo~bar~fizzbuzz)", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            List<ObservedProperty> obs = readMessages(2, ObservedProperty.class);

            // Creation, metadata update
            assertEquals("fizzbuzz", obs.get(0).name());
            assertEquals("fizzbuzz", obs.get(1).name());

        }

        @Test
        public void testObservedPropertiesWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/ObservedProperties(foo~bar~fizzbuzz)?$select=@iot.id,name", 0, listener)
                    .waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(2, Map.class);

            // Creation, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : streams) {
                assertEquals(Set.of("@iot.id", "name"), m.keySet());
                assertEquals("fizzbuzz", m.get("name"));
                assertEquals("foo~bar~fizzbuzz", m.get("@iot.id"));
            }
        }

        @Test
        public void testObservedPropertiesWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/ObservedProperties(foo~bar~fizzbuzz)/name", 0, listener).waitForCompletion(5000);

            createResource("fizz", "buzz", "fizzbuzz", 42);
            createResource("foo", "bar", "fizzbuzz", 42);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(2, Map.class);

            updateMetadata("foo", "bar", "fizzbuzz", ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), "foobar");

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "fizzbuzz"), streams.get(0));
            assertEquals(Map.of("name", "fizzbuzz"), streams.get(1));
            assertEquals(Map.of("name", "foobar"), streams.get(2));

        }
    }

    @Nested
    public class SensorsTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testSensorsCollection() throws Exception {

            client.subscribe("v1.1/Sensors", 0, listener).waitForCompletion(5000);

            // We must use a different model as otherwise the other tests interfere
            // by including other resources
            createResource("sens", "bar", "foobar", 42, testTime);

            List<Sensor> sens = readMessages(10, Sensor.class);

            // Creation
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), sens.get(0).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), sens.get(1).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), sens.get(2).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), sens.get(3).name());
            assertEquals("foobar", sens.get(4).name());

            // metadata update
            assertEquals(ProviderPackage.Literals.ADMIN__DESCRIPTION.getName(), sens.get(5).name());
            assertEquals(ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), sens.get(6).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL.getName(), sens.get(7).name());
            assertEquals(ProviderPackage.Literals.ADMIN__MODEL_PACKAGE_URI.getName(), sens.get(8).name());
            assertEquals("foobar", sens.get(9).name());

        }

        @Test
        public void testSensorsWithId() throws Exception {

            client.subscribe("v1.1/Sensors(foo~bar~fizzbuzz)", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            List<Sensor> obs = readMessages(2, Sensor.class);

            // Creation, metadata update
            assertEquals("fizzbuzz", obs.get(0).name());
            assertEquals("fizzbuzz", obs.get(1).name());

        }

        @Test
        public void testSensorsWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/Sensors(foo~bar~fizzbuzz)?$select=@iot.id,name", 0, listener)
                    .waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(2, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : streams) {
                assertEquals(Set.of("@iot.id", "name"), m.keySet());
                assertEquals("fizzbuzz", m.get("name"));
                assertEquals("foo~bar~fizzbuzz", m.get("@iot.id"));
            }
        }

        @Test
        public void testSensorsWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/Sensors(foo~bar~fizzbuzz)/name", 0, listener).waitForCompletion(5000);

            createResource("fizz", "buzz", "fizzbuzz", 42);
            createResource("foo", "bar", "fizzbuzz", 42);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(2, Map.class);

            updateMetadata("foo", "bar", "fizzbuzz", ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), "foobar");

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "fizzbuzz"), streams.get(0));
            assertEquals(Map.of("name", "fizzbuzz"), streams.get(1));
            assertEquals(Map.of("name", "foobar"), streams.get(2));

        }
    }

    @Nested
    public class ThingsTests {

        Instant testTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        @Test
        public void testThingsCollection() throws Exception {

            client.subscribe("v1.1/Things", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);

            List<Thing> obs = readMessages(3, Thing.class);

            // Creation, value setting, metadata updates x 2
            assertEquals("foo", obs.get(0).name());
            assertEquals("foo", obs.get(1).name());
        }

        @Test
        public void testThingsWithId() throws Exception {

            client.subscribe("v1.1/Things(foo)", 0, listener).waitForCompletion(5000);

            createResource("fizz", "buzz", "fizzbuzz", 17, testTime);
            createResource("foo", "bar", "foobar", 42, testTime);

            List<Thing> obs = readMessages(3, Thing.class);

            // Creation, value setting, metadata update
            assertEquals("foo", obs.get(0).name());
            assertEquals("foo", obs.get(1).name());

        }

        @Test
        public void testThingsWithIdAndSelection() throws Exception {

            client.subscribe("v1.1/Things(foo)?$select=@iot.id,name", 0, listener).waitForCompletion(5000);

            createResource("foo", "bar", "foobar", 42, testTime);
            createResource("foo", "bar", "fizzbuzz", 17, testTime);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(3, Map.class);

            // Creation, value setting, metadata update
            for (@SuppressWarnings("rawtypes")
            Map m : streams) {
                assertEquals(Set.of("@iot.id", "name"), m.keySet());
                assertEquals("foo", m.get("name"));
                assertEquals("foo", m.get("@iot.id"));
            }
        }

        @Test
        public void testThingsWithIdAndProperty() throws Exception {

            client.subscribe("v1.1/Things(foo)/name", 0, listener).waitForCompletion(5000);

            createResource("fizz", "buzz", "fizzbuzz", 42);
            createResource("foo", "bar", "fizzbuzz", 42);

            @SuppressWarnings("rawtypes")
            List<Map> streams = readMessages(1, Map.class);

            createResource("foo", ProviderPackage.Literals.PROVIDER__ADMIN.getName(),
                    ProviderPackage.Literals.ADMIN__FRIENDLY_NAME.getName(), "foobar");

            streams.addAll(readMessages(1, Map.class));

            assertEquals(Map.of("name", "foo"), streams.get(0));
            assertEquals(Map.of("name", "foobar"), streams.get(1));

        }

    }

}
