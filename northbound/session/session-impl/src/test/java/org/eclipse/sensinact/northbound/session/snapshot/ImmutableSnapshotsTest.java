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
package org.eclipse.sensinact.northbound.session.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.sensinact.core.model.ResourceType;
import org.eclipse.sensinact.core.model.ValueType;
import org.eclipse.sensinact.core.snapshot.LinkedProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.core.twin.DefaultTimedValue;
import org.junit.jupiter.api.Test;

class ImmutableSnapshotsTest {

    private static final Instant TIME = Instant.parse("2026-01-01T00:00:00Z");

    private static ImmutableResourceSnapshot resource(ServiceSnapshot service, String name,
            Map<String, Object> metadata) {
        return new ImmutableResourceSnapshot(service, name, ValueType.FIXED, ResourceType.PROPERTY, String.class,
                new DefaultTimedValue<>(), metadata, null, false);
    }

    /** A snapshot that is not one of the immutable ones, which only answers what the constructors ask */
    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Map<String, Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> answers.get(method.getName()));
    }

    private static ServiceSnapshot fakeService(String name, ProviderSnapshot provider,
            List<ResourceSnapshot> resources) {
        Map<String, Object> answers = new HashMap<>();
        answers.put("getName", name);
        answers.put("getProvider", provider);
        answers.put("getResources", resources);
        return fake(ServiceSnapshot.class, answers);
    }

    // The resource

    @Test
    void testNoMetadataIsAnEmptyMap() {
        assertEquals(Map.of(), resource(null, "r", null).getMetadata());
        assertEquals(Map.of(), resource(null, "r", Map.of()).getMetadata());
    }

    @Test
    void testMetadataIsACopyThatCannotBeChanged() {
        Map<String, Object> source = new HashMap<>(Map.of("a", 1, "b", "two"));
        ImmutableResourceSnapshot resource = resource(null, "r", source);
        source.put("c", 3);
        source.remove("a");
        assertEquals(Map.of("a", 1, "b", "two"), resource.getMetadata());
        assertThrows(UnsupportedOperationException.class, () -> resource.getMetadata().put("d", 4));
        assertThrows(UnsupportedOperationException.class, () -> resource.getMetadata().remove("a"));
    }

    @Test
    void testMetadataKeepsANullValue() {
        Map<String, Object> source = new HashMap<>();
        source.put("a", 1);
        source.put("nothing", null);
        ImmutableResourceSnapshot resource = resource(null, "r", source);
        source.put("late", 5);
        assertEquals(2, resource.getMetadata().size());
        assertTrue(resource.getMetadata().containsKey("nothing"));
        assertNull(resource.getMetadata().get("nothing"));
        assertEquals(1, resource.getMetadata().get("a"));
        assertThrows(UnsupportedOperationException.class, () -> resource.getMetadata().put("d", 4));
    }

    @Test
    void testMetadataKeepsANullKey() {
        Map<String, Object> source = new HashMap<>();
        source.put(null, "value");
        source.put("a", 1);
        ImmutableResourceSnapshot resource = resource(null, "r", source);
        source.clear();
        assertEquals("value", resource.getMetadata().get(null));
        assertEquals(1, resource.getMetadata().get("a"));
        assertThrows(UnsupportedOperationException.class, () -> resource.getMetadata().remove("a"));
    }

    @Test
    void testTheNullIsFoundWhereverItIs() {
        for (int nullAt = 0; nullAt < 5; nullAt++) {
            Map<String, Object> source = new java.util.LinkedHashMap<>();
            for (int i = 0; i < 5; i++) {
                source.put("k" + i, i == nullAt ? null : i);
            }
            ImmutableResourceSnapshot resource = resource(null, "r", source);
            assertEquals(source, resource.getMetadata(), "null at " + nullAt);
        }
    }

    // The service

    @Test
    void testNoResourcesIsAnEmptyList() {
        assertEquals(List.of(), new ImmutableServiceSnapshot(null, "s", null).getResources());
    }

    @Test
    void testResourcesOfAnotherServiceAreCopiedForThisOne() {
        ServiceSnapshot other = fakeService("other", null, List.of());
        ImmutableResourceSnapshot a = resource(other, "a", Map.of("m", 1));
        ImmutableResourceSnapshot b = resource(other, "b", null);
        ImmutableServiceSnapshot service = new ImmutableServiceSnapshot(null, "s", List.of(a, b));
        assertEquals(List.of("a", "b"), service.getResources().stream().map(ResourceSnapshot::getName).toList());
        for (ResourceSnapshot copy : service.getResources()) {
            assertSame(service, copy.getService());
        }
        assertNotSame(a, service.getResources().get(0));
        assertEquals(Map.of("m", 1), service.getResources().get(0).getMetadata());
        assertSame(service.getResources().get(1), service.getResource("b"));
        assertNull(service.getResource("c"));
    }

    @Test
    void testTheListOfResourcesIsACopyThatCannotBeChanged() {
        List<ResourceSnapshot> source = new ArrayList<>(List.of(resource(null, "a", null)));
        ImmutableServiceSnapshot service = new ImmutableServiceSnapshot(null, "s", source);
        source.add(resource(null, "b", null));
        assertEquals(1, service.getResources().size());
        assertThrows(UnsupportedOperationException.class, () -> service.getResources().add(resource(null, "c", null)));
    }

    @Test
    void testAServiceWithoutResourcesNorMetadata() {
        ImmutableServiceSnapshot service = new ImmutableServiceSnapshot(null, "s", List.of());
        assertTrue(service.getResources().isEmpty());
        assertNull(service.getResource("a"));
    }

    // The provider

    @Test
    void testNoServicesNorLinksIsEmptyLists() {
        ImmutableProviderSnapshot provider = new ImmutableProviderSnapshot("pkg", "model", "p", TIME, null, null);
        assertEquals(List.of(), provider.getServices());
        assertEquals(List.of(), provider.getLinkedProviders());
    }

    @Test
    void testServicesAreMadeForTheProviderAndTheirResourcesForThem() {
        ProviderSnapshot elsewhere = fake(ProviderSnapshot.class, Map.of("getName", "x"));
        ServiceSnapshot first = fakeService("one", elsewhere, List.of(resource(null, "a", Map.of("m", 1))));
        ServiceSnapshot second = fakeService("two", elsewhere, List.of(resource(null, "b", null),
                resource(null, "c", null)));
        ImmutableProviderSnapshot provider = new ImmutableProviderSnapshot("pkg", "model", "p", TIME,
                List.of(first, second), null);
        assertEquals(List.of("one", "two"), provider.getServices().stream().map(ServiceSnapshot::getName).toList());
        for (ServiceSnapshot service : provider.getServices()) {
            assertSame(provider, service.getProvider());
            for (ResourceSnapshot resource : service.getResources()) {
                assertSame(service, resource.getService());
            }
        }
        assertEquals(Map.of("m", 1), provider.getResource("one", "a").getMetadata());
        assertEquals("c", provider.getResource("two", "c").getName());
        assertNull(provider.getResource("two", "a"));
        assertNull(provider.getService("three"));
        assertThrows(UnsupportedOperationException.class, () -> provider.getServices().clear());
    }

    @Test
    void testAnImmutableServiceOfAProviderIsKept() {
        ProviderSnapshot elsewhere = fake(ProviderSnapshot.class, Map.of("getName", "x"));
        ImmutableServiceSnapshot owned = new ImmutableServiceSnapshot(elsewhere, "one", List.of());
        ImmutableServiceSnapshot orphan = new ImmutableServiceSnapshot(null, "two", List.of());
        ImmutableProviderSnapshot provider = new ImmutableProviderSnapshot("pkg", "model", "p", TIME,
                List.of(owned, orphan), null);
        assertSame(owned, provider.getServices().get(0));
        assertNotSame(orphan, provider.getServices().get(1));
        assertSame(provider, provider.getServices().get(1).getProvider());
    }

    @Test
    void testLinkedProvidersAreKeptOrCopied() {
        ImmutableLinkedProviderSnapshot immutable = new ImmutableLinkedProviderSnapshot("pkg", "model", "l1", "f", "d",
                "i", null, TIME);
        Map<String, Object> answers = new HashMap<>();
        answers.put("getModelPackageUri", "pkg");
        answers.put("getModelName", "model");
        answers.put("getName", "l2");
        answers.put("getFriendlyName", "friend");
        answers.put("getSnapshotTime", TIME);
        LinkedProviderSnapshot other = fake(LinkedProviderSnapshot.class, answers);
        List<LinkedProviderSnapshot> source = new ArrayList<>(List.of(immutable, other));
        ImmutableProviderSnapshot provider = new ImmutableProviderSnapshot("pkg", "model", "p", TIME, null, source);
        source.clear();
        assertEquals(2, provider.getLinkedProviders().size());
        assertSame(immutable, provider.getLinkedProviders().get(0));
        assertNotSame(other, provider.getLinkedProviders().get(1));
        assertEquals("l2", provider.getLinkedProviders().get(1).getName());
        assertEquals("friend", provider.getLinkedProviders().get(1).getFriendlyName());
        assertThrows(UnsupportedOperationException.class, () -> provider.getLinkedProviders().clear());
    }
}
