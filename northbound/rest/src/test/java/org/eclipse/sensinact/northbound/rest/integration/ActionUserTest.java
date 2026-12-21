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
package org.eclipse.sensinact.northbound.rest.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.security.Principal;
import java.util.Arrays;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;

import org.eclipse.sensinact.core.annotation.verb.ACT;
import org.eclipse.sensinact.core.annotation.verb.UserParam;
import org.eclipse.sensinact.core.authorization.SensinactUser;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.northbound.query.dto.result.ResultActDTO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.jakartars.runtime.JakartarsServiceRuntime;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.common.annotation.Property;
import org.osgi.test.common.annotation.config.WithConfiguration;
import org.osgi.test.common.service.ServiceAware;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Checks the user received by an action called with REST, when it is
 * authenticated by a filter that sensiNact does not know. Its principal can only
 * be read during the request, whereas the action runs in the gateway thread.
 * <p>
 * The filter restarts the REST application: this test has its own one, to not
 * disturb the other tests.
 */
@WithConfiguration(pid = "sensinact.session.manager", properties = @Property(key = "auth.policy", value = "ALLOW_ALL"))
@WithConfiguration(pid = "sensinact.northbound.rest", location = "?", properties = {
        @Property(key = "allow.anonymous", value = "true"), @Property(key = "foobar", value = "action-user") })
class ActionUserTest {

    private static final String PROVIDER = "RestActionUserProvider";
    private static final String SERVICE = "service";

    private record TokenPrincipal(String name, String token) implements Principal {
        @Override
        public String getName() {
            return name;
        }
    }

    /** Authenticates the requests as an external security layer */
    private static class ExternalFilter implements ContainerRequestFilter {
        volatile Principal principal;
        volatile boolean called;

        @Override
        public void filter(ContainerRequestContext request) throws IOException {
            called = true;
            final Principal user = principal;
            if (user == null) {
                return;
            }
            request.setSecurityContext(new SecurityContext() {
                @Override
                public Principal getUserPrincipal() {
                    return user;
                }

                @Override
                public boolean isUserInRole(String role) {
                    return false;
                }

                @Override
                public boolean isSecure() {
                    return false;
                }

                @Override
                public String getAuthenticationScheme() {
                    return "external";
                }
            });
        }
    }

    public static class UserAction {
        volatile SensinactUser user;
        volatile Principal principal;

        @ACT(model = PROVIDER, service = SERVICE, resource = "user")
        public String user(@UserParam SensinactUser user) {
            // Read here and not in the test, as an action would do
            this.user = user;
            this.principal = user == null ? null : user.getPrincipal();
            return user == null ? "nobody" : user.getUserId();
        }
    }

    @InjectBundleContext
    BundleContext context;

    final TestUtils utils = new TestUtils();

    final ExternalFilter filter = new ExternalFilter();

    @BeforeEach
    void await(@InjectService(filter = "(foobar=action-user)", cardinality = 0) ServiceAware<Application> application,
            @InjectService JakartarsServiceRuntime runtime) throws Exception {
        utils.awaitDeployed(runtime, application);
        final ServiceRegistration<?> reg = context.registerService(ContainerRequestFilter.class, filter,
                new Hashtable<>(Map.of("osgi.jakartars.extension", true, "osgi.jakartars.application.select",
                        "(foobar=action-user)")));
        final Object filterId = reg.getReference().getProperty(Constants.SERVICE_ID);
        for (int i = 0; i < 100; i++) {
            // Requests can fail while the application restarts
            if (Arrays.stream(runtime.getRuntimeDTO().applicationDTOs).flatMap(a -> Arrays.stream(a.extensionDTOs))
                    .anyMatch(e -> filterId.equals(e.serviceId)) && isFiltered()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionFailedError("The REST API did not use the filter");
    }

    private boolean isFiltered() throws InterruptedException {
        try {
            return utils.queryStatus("/").statusCode() == 200 && filter.called;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void userOfTheRequest(@InjectService DataUpdate push) throws Exception {
        final UserAction action = new UserAction();
        context.registerService(UserAction.class, action,
                new Hashtable<>(Map.of("sensiNact.whiteboard.resource", true)));
        push.pushUpdate(utils.makeDto(PROVIDER, SERVICE, "value", 42, Integer.class)).getValue();

        // Both requests share the default session of the user, but not its principal (a refreshed token)
        for (String token : List.of("token1", "token2")) {
            final Principal principal = new TokenPrincipal("alice", token);
            filter.principal = principal;
            assertEquals("alice", act());
            assertEquals(principal, action.principal);
            assertEquals(List.of(), List.copyOf(action.user.getGroups()));
        }

        filter.principal = new TokenPrincipal("bob", "token3");
        assertEquals("bob", act());
        assertEquals(filter.principal, action.principal);

        filter.principal = null;
        assertEquals("nobody", act());
        assertNull(action.user);
    }

    private Object act() throws Exception {
        final ResultActDTO result = utils.queryJson(
                String.join("/", "providers", PROVIDER, "services", SERVICE, "resources", "user", "ACT"), List.of(),
                ResultActDTO.class);
        assertNotNull(result);
        assertEquals(200, result.statusCode, result.error);
        return result.response;
    }
}
