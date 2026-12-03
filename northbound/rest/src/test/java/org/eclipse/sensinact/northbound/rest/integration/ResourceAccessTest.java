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
package org.eclipse.sensinact.northbound.rest.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.eclipse.sensinact.core.annotation.verb.ACT;
import org.eclipse.sensinact.core.annotation.verb.ActParam;
import org.eclipse.sensinact.core.authorization.Authorizer;
import org.eclipse.sensinact.core.authorization.PermissionLevel;
import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.core.push.dto.GenericDto;
import org.eclipse.sensinact.gateway.geojson.Coordinates;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.gateway.geojson.Point;
import org.eclipse.sensinact.northbound.query.api.EResultType;
import org.eclipse.sensinact.northbound.query.dto.query.AccessMethodCallParameterDTO;
import org.eclipse.sensinact.northbound.query.dto.query.WrappedAccessMethodCallParametersDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResponseGetDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ResultActDTO;
import org.eclipse.sensinact.northbound.query.dto.result.TypedResponse;
import org.eclipse.sensinact.northbound.security.api.AuthorizationEngine;
import org.eclipse.sensinact.northbound.security.api.PreAuthorizer;
import org.eclipse.sensinact.northbound.security.api.UserInfo;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SensiNactSessionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opentest4j.AssertionFailedError;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.common.annotation.Property;
import org.osgi.test.common.annotation.config.WithConfiguration;
import org.osgi.test.common.service.ServiceAware;

import tools.jackson.databind.JsonNode;

import jakarta.ws.rs.core.Application;

@WithConfiguration(pid = "sensinact.session.manager", properties = @Property(key = "auth.policy", value = "ALLOW_ALL"))
@WithConfiguration(pid = "sensinact.northbound.rest", location = "?", properties = {
        @Property(key = "allow.anonymous", value = "true"),
        @Property(key = "foobar", value = "fizz") })
public class ResourceAccessTest {

    @BeforeEach
    public void await(@InjectService(filter = "(foobar=fizz)", cardinality = 0) ServiceAware<Application> a,
            @InjectService JakartarsServiceRuntime runtime)
            throws InterruptedException {
        utils.awaitDeployed(runtime, a);
        for (int i = 0; i < 20; i++) {
            try {
                if (utils.queryStatus("/").statusCode() == 200)
                    return;
            } catch (Exception e) {
                // TODO Auto-generated catch block
                e.printStackTrace();
            }
            Thread.sleep(100);
        }
        throw new AssertionFailedError("REST API did not appear");
    }

    private static final UserInfo USER = UserInfo.ANONYMOUS;

    private static final String PROVIDER = "RestAccessProvider";
    private static final String PROVIDER_TOPIC = PROVIDER + "/*";
    private static final String SERVICE = "service";
    private static final String RESOURCE = "resource";
    private static final Integer VALUE = 42;
    private static final Integer VALUE_2 = 84;

    @InjectService
    SensiNactSessionManager sessionManager;

    @InjectService
    DataUpdate push;

    BlockingQueue<ResourceDataNotification> queue;

    final TestUtils utils = new TestUtils();

    @AfterEach
    void stop() {
        if (queue != null) {
            SensiNactSession session = sessionManager.getDefaultSession(USER);
            session.activeListeners().keySet().forEach(session::removeListener);
            queue = null;
        }
    }

    /**
     * Get the resource value
     */
    @Test
    void resourceGet() throws Exception {
        // Register the resource
        GenericDto dto = utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class);
        Instant updateTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        push.pushUpdate(dto).getValue();

        // Check for success
        TypedResponse<?> result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "GET"),
                TypedResponse.class);
        utils.assertResultSuccess(result, EResultType.GET_RESPONSE, PROVIDER, SERVICE, RESOURCE);
        ResponseGetDTO response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(RESOURCE, response.name);
        assertEquals(VALUE, response.value);
        assertEquals(dto.type.getName(), response.type);
        assertFalse(Instant.ofEpochMilli(response.timestamp).isBefore(updateTime), "Timestamp wasn't updated");
    }

    /**
     * Check resource update
     */
    @Test
    void resourceUpdate() throws Exception {
        // Register the resource
        GenericDto dto = utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class);
        Instant firstTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        push.pushUpdate(dto).getValue();

        // Check response
        TypedResponse<?> result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "GET"),
                TypedResponse.class);
        ResponseGetDTO response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(VALUE, response.value);
        assertFalse(Instant.ofEpochMilli(response.timestamp).isBefore(firstTime), "Timestamp wasn't updated");

        // Update value
        dto.value = VALUE_2;
        Instant secondTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        push.pushUpdate(dto).getValue();

        // Check for success
        result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "GET"),
                TypedResponse.class);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(VALUE_2, response.value);
        assertFalse(Instant.ofEpochMilli(response.timestamp).isBefore(secondTime), "Timestamp wasn't updated");
    }

    /**
     * Update the resource value from the REST endpoint
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void resourceSet(boolean wrapParams) throws Exception {
        // Register the resource
        GenericDto dto = utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class);
        Instant firstUpdateTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        push.pushUpdate(dto).getValue();

        // Check response
        TypedResponse<?> result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "GET"),
                TypedResponse.class);
        ResponseGetDTO response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(VALUE, response.value);

        Instant firstTimestamp = Instant.ofEpochMilli(response.timestamp);
        assertFalse(firstTimestamp.isBefore(firstUpdateTime), "Timestamp wasn't updated");

        queue = new ArrayBlockingQueue<>(32);
        SensiNactSession session = sessionManager.getDefaultSession(USER);
        session.addListener(List.of(PROVIDER_TOPIC), (t, e) -> queue.offer(e), null, null, null);
        assertNull(queue.poll(500, TimeUnit.MILLISECONDS));

        AccessMethodCallParameterDTO param = new AccessMethodCallParameterDTO();
        param.name = "value";
        param.type = Integer.class.getName();
        param.value = VALUE_2;
        result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "SET"),
                wrapParams(wrapParams, List.of(param)), TypedResponse.class);
        utils.assertResultSuccess(result, EResultType.SET_RESPONSE, PROVIDER, SERVICE, RESOURCE);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(RESOURCE, response.name);
        assertEquals(param.type, response.type);
        assertEquals(VALUE_2, response.value);

        // Wait for internal notification
        dto.value = VALUE_2;
        utils.assertNotification(dto, queue.poll(1, TimeUnit.SECONDS));

        // Check access
        result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", RESOURCE, "GET"),
                TypedResponse.class);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(VALUE_2, response.value);
        assertTrue(firstTimestamp.isBefore(Instant.ofEpochMilli(response.timestamp)), "Timestamp wasn't updated");
    }

    private Object wrapParams(boolean wrap, List<AccessMethodCallParameterDTO> params) {
        if (wrap) {
            WrappedAccessMethodCallParametersDTO dto = new WrappedAccessMethodCallParametersDTO();
            dto.parameters = params;
            return dto;
        }
        return params;
    }

    private static final String ADMIN = "admin";
    private static final String LOCATION = "location";

    /**
     * Update the resource value from the REST endpoint
     */
    @SuppressWarnings("null")
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void locationSet(boolean wrapParams) throws Exception {
        String provider = PROVIDER + "_" + Boolean.toString(wrapParams);
        // Register the resource
        GenericDto dto = utils.makeDto(provider, SERVICE, RESOURCE, VALUE, Integer.class);
        push.pushUpdate(dto).getValue();

        // Check response
        TypedResponse<?> result = utils.queryJson(
                String.join("/", "providers", provider, "services", ADMIN, "resources", LOCATION, "GET"),
                TypedResponse.class);
        assertEquals(204, result.statusCode);
        ResponseGetDTO response = utils.convert(result, ResponseGetDTO.class);

        // Wait for any lifecycle events from this provider to complete to
        // to avoid them showing up later
        Thread.sleep(500);

        queue = new ArrayBlockingQueue<>(32);
        SensiNactSession session = sessionManager.getDefaultSession(USER);
        session.addListener(List.of(provider + "/*"), (t, e) -> queue.offer(e), null, null, null);
        ResourceDataNotification notification = queue.poll(500, TimeUnit.MILLISECONDS);
        assertNull(notification, () -> String.format("notification was for %s/%s/%s with old: %s and new: %s",
                notification.provider(), notification.service(), notification.resource(),
                notification.oldValue(), notification.newValue()));

        Point p = new Point(new Coordinates(4.5d, 48.5d), null, null);

        AccessMethodCallParameterDTO param = new AccessMethodCallParameterDTO();
        param.name = "value";
        param.type = response.type;
        param.value = p;
        result = utils.queryJson(
                String.join("/", "providers", provider, "services", ADMIN, "resources", LOCATION, "SET"),
                wrapParams(wrapParams, List.of(param)), TypedResponse.class);
        utils.assertResultSuccess(result, EResultType.SET_RESPONSE, provider, ADMIN, LOCATION);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(LOCATION, response.name);
        assertEquals(param.type, response.type);

        // Wait for internal notification
        dto.service = ADMIN;
        dto.resource = LOCATION;
        dto.type = Point.class;
        dto.value = p;
        utils.assertNotification(dto, queue.poll(1, TimeUnit.SECONDS));

        // Check access
        result = utils.queryJson(
                String.join("/", "providers", provider, "services", ADMIN, "resources", LOCATION, "GET"),
                TypedResponse.class);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(utils.convert(p, JsonNode.class).toString(),
                utils.convert(response.value, JsonNode.class).toString());
        assertNotEquals(0, response.timestamp, "Timestamp wasn't updated");
    }

    /**
     * Get a resource value from the admin service
     */
    @Test
    void adminDefaultValues() throws Exception {
        // Register the resource
        GenericDto dto = utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class);
        push.pushUpdate(dto).getValue();

        // friendlyName should be the provider name
        TypedResponse<?> result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", ADMIN, "resources", "friendlyName", "GET"),
                TypedResponse.class);
        utils.assertResultSuccess(result, EResultType.GET_RESPONSE, PROVIDER, ADMIN, "friendlyName");
        ResponseGetDTO response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(String.class.getName(), response.type);
        assertEquals(PROVIDER, response.value);

        // Location should be null, but set
        result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", ADMIN, "resources", LOCATION, "GET"),
                TypedResponse.class);
        utils.assertResultNoContent(result, EResultType.GET_RESPONSE, PROVIDER, ADMIN, LOCATION);
        response = utils.convert(result, ResponseGetDTO.class);
        assertEquals(GeoJsonObject.class.getName(), response.type);
        assertNull(response.value);
    }

    public static class TestAction {
        @ACT(model = PROVIDER, service = SERVICE, resource = "action")
        public Double toDoubleDouble(@ActParam("input") Long longValue) {
            return longValue.doubleValue() * 2.0d;
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void resourceAct(boolean wrapParams, @InjectBundleContext BundleContext context) throws Exception {

        context.registerService(TestAction.class, new TestAction(),
                new Hashtable<>(Map.of("sensiNact.whiteboard.resource", true)));

        GenericDto dto = utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class);
        push.pushUpdate(dto).getValue();

        AccessMethodCallParameterDTO param = new AccessMethodCallParameterDTO();
        param.name = "input";
        param.type = Long.class.getName();
        param.value = 123L;

        ResultActDTO response = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", "action", "ACT"),
                wrapParams(wrapParams, List.of(param)), ResultActDTO.class);

        assertNotNull(response);
        assertEquals(200, response.statusCode);
        assertNotNull(response.response);
        assertEquals(246d, response.response);
    }

    public static class GuardedAction {
        final List<Long> calls = new CopyOnWriteArrayList<>();

        @ACT(model = PROVIDER, service = SERVICE, resource = "guarded")
        public Long guarded(@ActParam("input") Long longValue) {
            calls.add(longValue);
            return longValue;
        }
    }

    /** How the engine refuses the guarded action, and the status code expected for it */
    enum Refusal {
        /** ACT denied: refused by the query handler */
        VISIBLE(EnumSet.of(PermissionLevel.ACT), false, 403),
        /** Every level denied: refused when the action is described, before the query handler */
        HIDDEN(EnumSet.allOf(PermissionLevel.class), false, 403),
        /** The engine fails when the action is described */
        FAILING(EnumSet.noneOf(PermissionLevel.class), true, 500);

        final Set<PermissionLevel> denied;
        final boolean failing;
        final int statusCode;

        Refusal(final Set<PermissionLevel> denied, final boolean failing, final int statusCode) {
            this.denied = denied;
            this.failing = failing;
            this.statusCode = statusCode;
        }
    }

    /**
     * An engine that allows every level on every resource, except the denied ones, or that fails on every resource
     * (resource level only)
     */
    private static final class DenyingEngine implements AuthorizationEngine {
        private final Refusal refusal;

        DenyingEngine(final Refusal refusal) {
            this.refusal = refusal;
        }

        @Override
        public PreAuthorizer createPreAuthorizer(UserInfo user) {
            return new PreAuthorizer() {
                @Override
                public PreAuth preAuthProvider(PermissionLevel level, String provider) {
                    return PreAuth.UNKNOWN;
                }

                @Override
                public PreAuth preAuthService(PermissionLevel level, String provider, String service) {
                    return PreAuth.UNKNOWN;
                }

                @Override
                public PreAuth preAuthResource(PermissionLevel level, String provider, String service,
                        String resource) {
                    return PreAuth.UNKNOWN;
                }
            };
        }

        @Override
        public Authorizer createAuthorizer(UserInfo user) {
            return new Authorizer() {
                @Override
                public boolean hasProviderPermission(PermissionLevel level, String uri, String model,
                        String provider) {
                    return true;
                }

                @Override
                public boolean hasServicePermission(PermissionLevel level, String uri, String model, String provider,
                        String service) {
                    return true;
                }

                @Override
                public boolean hasResourcePermission(PermissionLevel level, String uri, String model, String provider,
                        String service, String resource) {
                    if (refusal.failing) {
                        throw new IllegalStateException("Test engine failure");
                    }
                    return !refusal.denied.contains(level);
                }
            };
        }
    }

    /**
     * A refused action answers the JSON error of the query handler, wherever it is refused, and is not run
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(Refusal.class)
    void resourceActDenied(Refusal refusal, @InjectBundleContext BundleContext context) throws Exception {
        final GuardedAction action = new GuardedAction();
        final ServiceRegistration<GuardedAction> actionReg = context.registerService(GuardedAction.class, action,
                new Hashtable<>(Map.of("sensiNact.whiteboard.resource", true)));
        ServiceRegistration<AuthorizationEngine> engineReg = null;
        try {
            push.pushUpdate(utils.makeDto(PROVIDER, SERVICE, RESOURCE, VALUE, Integer.class)).getValue();

            AccessMethodCallParameterDTO param = new AccessMethodCallParameterDTO();
            param.name = "input";
            param.type = Long.class.getName();
            param.value = 123L;
            final String path = String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", "guarded",
                    "ACT");

            // The whiteboard registers the action asynchronously: wait until it runs, so that a refusal proves
            // that a live action was not called
            JsonNode result = null;
            for (int i = 0; i < 50; i++) {
                result = utils.queryJson(path, List.of(param), JsonNode.class);
                if (result.path("statusCode").asInt() == 200) {
                    break;
                }
                Thread.sleep(100);
            }
            assertEquals(200, result.path("statusCode").asInt(), result.toString());
            action.calls.clear();

            engineReg = context.registerService(AuthorizationEngine.class, new DenyingEngine(refusal),
                    new Hashtable<>());
            // The session manager binds the engine dynamically and expires its sessions: wait for the refusal
            for (int i = 0; i < 50; i++) {
                result = utils.queryJson(path, List.of(param), JsonNode.class);
                // A 500 of a session expired while the engine was bound is not the expected failure
                if (result.path("statusCode").asInt() == refusal.statusCode
                        && (!refusal.failing || "Test engine failure".equals(result.path("error").asText()))) {
                    break;
                }
                // Calls made before the engine is bound are allowed: only those after the refusal count
                action.calls.clear();
                Thread.sleep(100);
            }
            assertEquals(refusal.statusCode, result.path("statusCode").asInt(), result.toString());
            assertEquals("/" + String.join("/", PROVIDER, SERVICE, "guarded"), result.path("uri").asText(),
                    result.toString());
            assertFalse(result.path("error").asText().isEmpty(), result.toString());
            if (refusal.failing) {
                assertEquals("Test engine failure", result.path("error").asText(), result.toString());
            }
            assertTrue(action.calls.isEmpty(), action.calls.toString());
        } finally {
            if (engineReg != null) {
                engineReg.unregister();
            }
            actionReg.unregister();
        }
    }
}
