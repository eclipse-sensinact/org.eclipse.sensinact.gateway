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
package org.eclipse.sensinact.core.twin.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.sensinact.core.command.impl.ActionHandler;
import org.eclipse.sensinact.core.emf.util.EMFTestUtil;
import org.eclipse.sensinact.core.model.impl.SensinactModelManagerImpl;
import org.eclipse.sensinact.core.model.nexus.ModelNexus;
import org.eclipse.sensinact.core.model.nexus.emf.EMFUtil;
import org.eclipse.sensinact.core.notification.impl.NotificationAccumulator;
import org.eclipse.sensinact.core.twin.SensinactProvider;
import org.eclipse.sensinact.core.twin.SensinactResource;
import org.eclipse.sensinact.core.twin.SensinactService;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.osgi.util.promise.PromiseFactory;

/**
 * The maps of services and of resources of the twins are made when they are read: they must still answer as the
 * eager maps did.
 */
class LazyTwinMapsTest {

    private ModelNexus nexus;
    private SensinactModelManagerImpl manager;
    private SensinactDigitalTwinImpl twin;

    @BeforeEach
    void setup() throws Exception {
        nexus = new ModelNexus(EMFTestUtil.createResourceSet(), ProviderPackage.eINSTANCE,
                () -> Mockito.mock(NotificationAccumulator.class), Mockito.mock(ActionHandler.class));
        manager = new SensinactModelManagerImpl(nexus);
        twin = new SensinactDigitalTwinImpl(nexus, new PromiseFactory(PromiseFactory.inlineExecutor()));
        manager.createModel("lazy").withService("one").withResource("temperature").withType(Integer.class).build()
                .withResource("label").withType(String.class).build().withResource("reset").withType(Double.class)
                .withAction(List.of(new SimpleEntry<>("foo", String.class))).build().build()
                .withService("two").withResource("level").withType(Long.class).build().build().build();
    }

    @Test
    void testServicesOfAProvider() {
        SensinactProvider provider = twin.createProvider("lazy", "p");
        Map<String, ? extends SensinactService> services = provider.getServices();
        assertEquals(Set.of("admin", "one", "two"), services.keySet());
        assertEquals(3, services.size());
        assertTrue(services.containsKey("one"));
        assertFalse(services.containsKey("three"));
        assertNull(services.get("three"));
        assertEquals("one", services.get("one").getName());
        assertSame(provider, services.get("one").getProvider());
        assertSame(services.get("two"), services.get("two"));
    }

    @Test
    void testResourcesOfAService() {
        SensinactService service = twin.createProvider("lazy", "p").getServices().get("one");
        Map<String, ? extends SensinactResource> resources = service.getResources();
        assertEquals(Set.of("temperature", "label", "reset"), resources.keySet());
        assertEquals(3, resources.size());
        assertTrue(resources.containsKey("label"));
        assertNull(resources.get("level"));
        assertEquals(Integer.class, resources.get("temperature").getType());
        assertEquals(String.class, resources.get("label").getType());
        assertSame(resources.get("label"), resources.get("label"));
        assertSame(service, resources.get("label").getService());
    }

    @Test
    void testResourcesAreInTheOrderOfTheModel() {
        SensinactService service = twin.createProvider("lazy", "p").getServices().get("one");
        EClass type = nexus.getDefinedServiceForProvider(nexus.getProvider("p")).get("one");
        List<String> expected = nexus.getResourcesForService(type).map(ETypedElement::getName)
                .collect(Collectors.toList());
        assertEquals(3, expected.size());
        assertEquals(expected, new ArrayList<>(service.getResources().keySet()));
        assertEquals(expected,
                service.getResources().entrySet().stream().map(Map.Entry::getKey).collect(Collectors.toList()));
        assertEquals(expected, service.getResources().values().stream().map(SensinactResource::getName)
                .collect(Collectors.toList()));
    }

    @Test
    void testTheIteratorOfNexusGivesTheResourcesOfTheStream() {
        for (String serviceName : List.of("one", "two", "admin")) {
            twin.createProvider("lazy", "p" + serviceName);
            EClass type = nexus.getDefinedServiceForProvider(nexus.getProvider("p" + serviceName)).get(serviceName);
            List<ETypedElement> expected = nexus.getResourcesForService(type).collect(Collectors.toList());
            List<ETypedElement> actual = new ArrayList<>();
            nexus.iterateResourcesForService(type).forEachRemaining(actual::add);
            assertFalse(expected.isEmpty());
            assertEquals(expected, actual);
        }
    }

    @Test
    void testNewCallSeesANewResource() throws Exception {
        SensinactProvider provider = twin.createProvider("lazy", "p");
        assertEquals(Set.of("level"), provider.getServices().get("two").getResources().keySet());
        manager.getModel("lazy").getServices().get("two").createResource("extra").withType(Integer.class).build();
        assertEquals(Set.of("level", "extra"), provider.getServices().get("two").getResources().keySet());
        assertEquals(Integer.class, provider.getServices().get("two").getResources().get("extra").getType());
    }

    @Test
    void testKeptServicesMapSeesANewService() {
        SensinactProvider provider = twin.createProvider("lazy", "p");
        Map<String, ? extends SensinactService> kept = provider.getServices();
        assertEquals(Set.of("admin", "one", "two"), kept.keySet());
        assertNull(kept.get("three"));
        EClass model = nexus.getModel(EMFUtil.constructPackageUri("lazy"), "lazy").get();
        nexus.createService(model, "three", "Three", Instant.now());
        assertEquals(Set.of("admin", "one", "two", "three"), kept.keySet());
        assertEquals(4, kept.size());
        assertTrue(kept.containsKey("three"));
        assertEquals("three", kept.get("three").getName());
        assertSame(kept.get("three"), kept.get("three"));
    }

    @Test
    void testKeptResourcesMapSeesANewResource() throws Exception {
        SensinactService service = twin.createProvider("lazy", "p").getServices().get("two");
        Map<String, ? extends SensinactResource> kept = service.getResources();
        assertEquals(Set.of("level"), kept.keySet());
        manager.getModel("lazy").getServices().get("two").createResource("extra").withType(Integer.class).build();
        assertEquals(Set.of("level", "extra"), kept.keySet());
        assertEquals(Integer.class, kept.get("extra").getType());
        assertSame(kept.get("extra"), kept.get("extra"));
    }

    @Test
    void testResourcesCanStillBeUsed() throws Exception {
        SensinactProvider provider = twin.createProvider("lazy", "p");
        SensinactResource resource = provider.getServices().get("one").getResources().get("temperature");
        resource.setValue(21, Instant.now()).getValue();
        assertEquals(21, resource.getValue().getValue().getValue());
        assertEquals(21, twin.getResource("p", "one", "temperature").getValue().getValue().getValue());
    }

    @Test
    void testMapsAreNotModifiable() {
        SensinactProvider provider = twin.createProvider("lazy", "p");
        assertThrows(UnsupportedOperationException.class, () -> provider.getServices().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> provider.getServices().get("one").getResources().remove("label"));
    }
}
