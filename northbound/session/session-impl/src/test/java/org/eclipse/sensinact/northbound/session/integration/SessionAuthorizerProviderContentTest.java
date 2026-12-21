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
package org.eclipse.sensinact.northbound.session.integration;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import org.eclipse.sensinact.core.authorization.Authorizer;
import org.eclipse.sensinact.core.authorization.NotPermittedException;
import org.eclipse.sensinact.core.authorization.PermissionLevel;
import org.eclipse.sensinact.core.command.AbstractTwinCommand;
import org.eclipse.sensinact.core.command.GatewayThread;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.core.push.dto.GenericDto;
import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.core.snapshot.LinkedProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceValueFilter;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.core.twin.SensinactDigitalTwin;
import org.eclipse.sensinact.core.twin.SensinactProvider;
import org.eclipse.sensinact.core.twin.SensinactService;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.northbound.security.api.AuthorizationEngine;
import org.eclipse.sensinact.northbound.security.api.PreAuthorizer;
import org.eclipse.sensinact.northbound.security.api.UserInfo;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SensiNactSessionManager;
import org.eclipse.sensinact.northbound.session.impl.TestUserInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.common.annotation.InjectService;
import org.osgi.test.common.annotation.Property;
import org.osgi.test.common.annotation.config.WithConfiguration;
import org.osgi.util.promise.Promise;
import org.osgi.util.promise.PromiseFactory;

/**
 * An authorizer that wants to know what a provider or a service contains to decide DESCRIBE (to allow it when something
 * inside is allowed) must be given the twin objects, which have the services and resources: the names do not, and a
 * snapshot has no service yet when it is tested. The session gives the twin objects it holds.
 */
@WithConfiguration(pid = "sensinact.session.manager", properties = {
        @Property(key = "auth.policy", value = "ALLOW_ALL"),
        @Property(key = "name", value = "SessionAuthorizerProviderContentTest"),
        @Property(key = "authorization.target", value = "(scope=SessionAuthorizerProviderContentTest)")
})
public class SessionAuthorizerProviderContentTest {

    private static final String PROVIDER = "TwinObjectsProvider";

    /** A provider with one service and one resource, which the tests link to the first one */
    private static final String CHILD = "LinkedChildProvider";

    /** A provider that holds r3, like the second service of the first one, which some tests link to the first one */
    private static final String SIBLING = "LinkedSiblingProvider";

    private static final UserInfo BOB = new TestUserInfo("bob", true);

    /** What the authorizer was given: the calls with an object, with what it could read in it, and the calls by name */
    private static final class Recorder {
        final List<String> objects = new CopyOnWriteArrayList<>();
        final List<String> names = new CopyOnWriteArrayList<>();

        void clear() {
            objects.clear();
            names.clear();
        }
    }

    private final Recorder recorder = new Recorder();

    private ServiceRegistration<AuthorizationEngine> registration;

    @InjectService
    GatewayThread thread;

    @InjectBundleContext
    BundleContext context;

    @InjectService(filter = "(name=SessionAuthorizerProviderContentTest)", timeout = 5000)
    SensiNactSessionManager sessionManager;

    @BeforeEach
    void setup(@InjectService DataUpdate push, @InjectService GatewayThread thread) throws Exception {
        // A provider with two services, the first with two resources and the second with one
        for (String[] path : new String[][] { { "svc1", "r1" }, { "svc1", "r2" }, { "svc2", "r3" } }) {
            GenericDto dto = new GenericDto();
            dto.provider = PROVIDER;
            dto.service = path[0];
            dto.resource = path[1];
            dto.value = 1;
            dto.type = Integer.class;
            dto.timestamp = Instant.now();
            push.pushUpdate(dto).getValue();
        }
        GenericDto child = new GenericDto();
        child.provider = CHILD;
        child.service = "svc";
        child.resource = "res";
        child.value = 1;
        child.type = Integer.class;
        child.timestamp = Instant.now();
        push.pushUpdate(child).getValue();
        GenericDto sibling = new GenericDto();
        sibling.provider = SIBLING;
        sibling.service = "svc2";
        sibling.resource = "r3";
        sibling.value = 1;
        sibling.type = Integer.class;
        sibling.timestamp = Instant.now();
        push.pushUpdate(sibling).getValue();
        Hashtable<String, Object> properties = new Hashtable<>();
        properties.put("scope", "SessionAuthorizerProviderContentTest");
        registration = context.registerService(AuthorizationEngine.class, new RecordingEngine(recorder, null), properties);
        awaitEngineBound();
    }

    @AfterEach
    void cleanup(@InjectService GatewayThread thread) throws Exception {
        registration.unregister();
        thread.execute(new AbstractTwinCommand<Void>() {
            @Override
            protected Promise<Void> call(SensinactDigitalTwin twin, PromiseFactory pf) {
                for (String name : List.of(PROVIDER, CHILD, SIBLING)) {
                    SensinactProvider sp = twin.getProvider(name);
                    if (sp != null) {
                        sp.delete();
                    }
                }
                return pf.resolved(null);
            }
        }).getValue();
    }

    /** The session manager binds the engine dynamically and expires its sessions: wait until a new one uses it */
    private void awaitEngineBound() throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try {
                sessionManager.getDefaultSession(BOB).listProviders();
            } catch (RuntimeException e) {
                // A session expired by the binding: try again with a new one
            }
            if (!recorder.objects.isEmpty() || !recorder.names.isEmpty()) {
                recorder.clear();
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The engine was never used");
    }

    private SensiNactSession session() {
        return sessionManager.getDefaultSession(BOB);
    }

    private static boolean has(List<String> calls, String prefix) {
        return calls.stream().anyMatch(c -> c.startsWith(prefix));
    }

    @Test
    void testListProviders() {
        session().listProviders();
        // The provider twin: its services and, in them, its resources
        assertTrue(has(recorder.objects, "provider DESCRIBE " + PROVIDER + " [admin, svc1, svc2]"),
                recorder.objects.toString());
        assertTrue(recorder.objects.stream().anyMatch(c -> c.contains(PROVIDER) && c.contains("svc1=[r1, r2]")
                && c.contains("svc2=[r3]")), recorder.objects.toString());
    }

    @Test
    void testDescribeAndSnapshotOfAProvider() {
        session().providerSnapshot(PROVIDER, EnumSet.noneOf(SensinactDigitalTwin.SnapshotOption.class));
        assertTrue(has(recorder.objects, "provider DESCRIBE " + PROVIDER + " [admin, svc1, svc2]"),
                recorder.objects.toString());
        // The services of its snapshot are tested with their twin, which has the resources
        assertTrue(recorder.objects.contains("service DESCRIBE " + PROVIDER + "/svc1 [r1, r2]"),
                recorder.objects.toString());
        assertTrue(recorder.objects.contains("service DESCRIBE " + PROVIDER + "/svc2 [r3]"),
                recorder.objects.toString());
    }

    @Test
    void testFilteredSnapshot() {
        session().filteredSnapshot(null);
        // The snapshots are tested before they have any service: the twin gives them
        assertTrue(has(recorder.objects, "provider DESCRIBE " + PROVIDER + " [admin, svc1, svc2]"),
                recorder.objects.toString());
        assertTrue(recorder.objects.contains("service DESCRIBE " + PROVIDER + "/svc1 [r1, r2]"),
                recorder.objects.toString());
    }

    @Test
    void testDescribeAndSnapshotOfAService() {
        session().describeService(PROVIDER, "svc1");
        assertEquals(List.of("service DESCRIBE " + PROVIDER + "/svc1 [r1, r2]"),
                recorder.objects.stream().filter(c -> c.contains(PROVIDER + "/svc1")).toList());
        recorder.clear();
        session().serviceSnapshot(PROVIDER, "svc2");
        assertTrue(recorder.objects.contains("service DESCRIBE " + PROVIDER + "/svc2 [r3]"),
                recorder.objects.toString());
    }

    @Test
    void testLinkedProvidersOfListProviders() {
        session().linkProviders(PROVIDER, CHILD);
        recorder.clear();
        session().listProviders();
        // The child is a provider of the list, and a linked provider of the first one: the filter of each runs in the
        // command, with the twin object, which has its services and resources
        List<String> childCalls = recorder.objects.stream().filter(c -> c.startsWith("provider DESCRIBE " + CHILD))
                .toList();
        assertEquals(2, childCalls.size(), recorder.objects.toString());
        assertTrue(childCalls.stream().allMatch(c -> c.contains("[admin, svc]") && c.contains("svc=[res]")),
                childCalls.toString());
        assertTrue(recorder.names.stream().noneMatch(c -> c.contains(CHILD)), recorder.names.toString());
    }

    @Test
    void testLinkedProvidersOfAProviderSnapshotAreTestedWithTheirTwin() {
        session().linkProviders(PROVIDER, CHILD);
        recorder.clear();
        assertTrue(session().describeProvider(PROVIDER).linkedProviders.contains(CHILD));
        // The links of a snapshot are filtered in its command, with the twin object of each linked provider
        assertTrue(has(recorder.objects, "provider DESCRIBE " + CHILD + " [admin, svc]"), recorder.objects.toString());
        assertTrue(recorder.names.stream().noneMatch(c -> c.contains(CHILD)), recorder.names.toString());
    }

    @Test
    void testLinkedProvidersAllowedFromTheirContent() throws Exception {
        // Linked in a command: linking checks UPDATE by name, which the restricted engine denies
        thread.execute(new AbstractTwinCommand<Void>() {
            @Override
            protected Promise<Void> call(SensinactDigitalTwin twin, PromiseFactory pf) {
                twin.getProvider(PROVIDER).addLinkedProvider(twin.getProvider(CHILD));
                twin.getProvider(PROVIDER).addLinkedProvider(twin.getProvider(SIBLING));
                return pf.resolved(null);
            }
        }).getValue();
        // The engine allows a provider from its content only, as a rule on the resources does: by name, it denies
        allowOnlyWhatContains("r3");
        final EnumSet<SensinactDigitalTwin.SnapshotOption> links = EnumSet
                .of(SensinactDigitalTwin.SnapshotOption.INCLUDE_LINKED_PROVIDER_IDS);
        assertEquals(List.of(SIBLING), session().describeProvider(PROVIDER).linkedProviders);
        assertEquals(List.of(SIBLING), linkNames(session().providerSnapshot(PROVIDER, links)));
        for (ICriterion filter : Arrays.asList(null, providerCriterion(PROVIDER))) {
            ProviderSnapshot snapshot = session().filteredSnapshot(filter, links).stream()
                    .filter(p -> PROVIDER.equals(p.getName())).findFirst().orElseThrow();
            assertEquals(List.of(SIBLING), linkNames(snapshot), filter == null ? "no filter" : "provider filter");
        }
    }

    @Test
    void testSnapshotsAreImmutable() {
        // Without links nor hidden values, which once returned the snapshots of the twin
        final EnumSet<SensinactDigitalTwin.SnapshotOption> none = EnumSet.noneOf(SensinactDigitalTwin.SnapshotOption.class);
        final Map<String, ResourceSnapshot> snapshots = Map.of(
                "provider snapshot", session().providerSnapshot(PROVIDER, none).getResource("svc1", "r1"),
                "filtered snapshot",
                session().filteredSnapshot(providerCriterion(PROVIDER), none).get(0).getResource("svc1", "r1"),
                "service snapshot", session().serviceSnapshot(PROVIDER, "svc1").getResource("r1"),
                "resource snapshot", session().resourceSnapshot(PROVIDER, "svc1", "r1"));
        assertAll(snapshots.entrySet().stream().map(e -> () -> assertThrows(UnsupportedOperationException.class,
                () -> e.getValue().getMetadata().put("x", 1), e.getKey())));
    }

    private static List<String> linkNames(ProviderSnapshot snapshot) {
        return snapshot.getLinkedProviders().stream().map(LinkedProviderSnapshot::getName).toList();
    }

    /** Selects one provider by name */
    private static ICriterion providerCriterion(String name) {
        return new ICriterion() {
            @Override
            public BiPredicate<ProviderSnapshot, GeoJsonObject> getLocationFilter() {
                return null;
            }

            @Override
            public Predicate<ProviderSnapshot> getProviderFilter() {
                return p -> name.equals(p.getName());
            }

            @Override
            public Predicate<ServiceSnapshot> getServiceFilter() {
                return null;
            }

            @Override
            public Predicate<ResourceSnapshot> getResourceFilter() {
                return null;
            }

            @Override
            public ResourceValueFilter getResourceValueFilter() {
                return null;
            }
        };
    }

    @Test
    void testAServiceThatDoesNotExistIsTestedByName() {
        session().describeService(PROVIDER, "nothing");
        // No twin object to give: the names, as before
        assertTrue(recorder.names.contains("service DESCRIBE " + PROVIDER + "/nothing"), recorder.names.toString());
    }

    /** Replace the engine by one that allows a provider or a service only when it contains the resource */
    private void allowOnlyWhatContains(String resource) throws InterruptedException {
        registration.unregister();
        Hashtable<String, Object> properties = new Hashtable<>();
        properties.put("scope", "SessionAuthorizerProviderContentTest");
        registration = context.registerService(AuthorizationEngine.class, new RecordingEngine(recorder, resource),
                properties);
        awaitEngineBound();
    }

    @Test
    void testWhatIsDeniedFromItsContentIsHidden() throws Exception {
        // The scenario of this change: only the content of a provider or a service tells whether it is allowed.
        // r3 is in svc2 of the first provider only
        allowOnlyWhatContains("r3");
        // The first provider is allowed from the content of its second service, the linked one has no r3
        List<String> names = session().listProviders().stream().map(p -> p.provider).toList();
        assertTrue(names.contains(PROVIDER), names.toString());
        assertTrue(!names.contains(CHILD), names.toString());
        assertEquals(PROVIDER, session().describeProvider(PROVIDER).provider);
        // The service that holds r3 is allowed, the other one is hidden
        assertEquals("svc2", session().describeService(PROVIDER, "svc2").service);
        assertThrows(NotPermittedException.class, () -> session().describeService(PROVIDER, "svc1"));
        assertThrows(NotPermittedException.class, () -> session().serviceSnapshot(PROVIDER, "svc1"));
        assertThrows(NotPermittedException.class, () -> session().providerSnapshot(CHILD, EnumSet.noneOf(
                SensinactDigitalTwin.SnapshotOption.class)));
        // The services of the snapshot of the first provider are filtered with their own content
        ProviderSnapshot snapshot = session().providerSnapshot(PROVIDER,
                EnumSet.noneOf(SensinactDigitalTwin.SnapshotOption.class));
        assertEquals(List.of("svc2"), snapshot.getServices().stream().map(ServiceSnapshot::getName).toList());
    }

    @Test
    void testTheDescriptionOfAServiceListsOnlyTheResourcesItMayDescribe() throws Exception {
        // svc1 holds r1 and r2: it is allowed from r1, and r2 is denied by name
        allowOnlyWhatContains("r1");
        assertEquals(List.of("r1"), session().describeService(PROVIDER, "svc1").resources);
        // Same answer as the snapshot of the service
        assertEquals(List.of("r1"), session().serviceSnapshot(PROVIDER, "svc1").getResources().stream()
                .map(ResourceSnapshot::getName).toList());
    }

    // The engine under test

    private static final class RecordingEngine implements AuthorizationEngine {

        private final Recorder recorder;

        /**
         * The resource that a provider or a service must contain to be allowed, and the only resource allowed by
         * name, null to allow everything
         */
        private final String required;

        RecordingEngine(Recorder recorder, String required) {
            this.recorder = recorder;
            this.required = required;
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
                public boolean hasProviderPermission(PermissionLevel level, String uri, String model, String provider) {
                    recorder.names.add("provider " + level + " " + provider);
                    // By name, nothing tells the content: a restricted engine denies, as one with rules on the
                    // resources only does
                    return required == null;
                }

                @Override
                public boolean hasProviderPermission(PermissionLevel level, SensinactProvider provider) {
                    // Read now: a twin object is valid during its command only
                    Map<String, List<String>> below = new TreeMap<>();
                    provider.getServices().forEach((name, service) -> below.put(name,
                            new TreeSet<>(service.getResources().keySet()).stream().toList()));
                    recorder.objects.add("provider " + level + " " + provider.getName() + " "
                            + new TreeSet<>(provider.getServices().keySet()) + " " + below);
                    return required == null || below.values().stream().anyMatch(r -> r.contains(required));
                }

                @Override
                public boolean hasServicePermission(PermissionLevel level, String uri, String model, String provider,
                        String service) {
                    recorder.names.add("service " + level + " " + provider + "/" + service);
                    return true;
                }

                @Override
                public boolean hasServicePermission(PermissionLevel level, SensinactService service) {
                    recorder.objects.add("service " + level + " " + service.getProvider().getName() + "/"
                            + service.getName() + " " + new TreeSet<>(service.getResources().keySet()));
                    return required == null || service.getResources().containsKey(required);
                }

                @Override
                public boolean hasResourcePermission(PermissionLevel level, String uri, String model, String provider,
                        String service, String resource) {
                    return required == null || required.equals(resource);
                }
            };
        }
    }
}
