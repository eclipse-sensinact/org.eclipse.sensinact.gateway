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
package org.eclipse.sensinact.core.model.nexus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EOperation;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.sensinact.core.command.impl.ActionHandler;
import org.eclipse.sensinact.core.emf.util.EMFTestUtil;
import org.eclipse.sensinact.core.model.impl.SensinactModelManagerImpl;
import org.eclipse.sensinact.core.model.nexus.emf.EMFUtil;
import org.eclipse.sensinact.core.notification.impl.NotificationAccumulator;
import org.eclipse.sensinact.model.core.provider.ModelMetadata;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * The resources and the name of a class are read once and kept, but must follow every change of the model.
 */
class EClassCacheTest {

    private ModelNexus nexus;
    private SensinactModelManagerImpl manager;

    @BeforeEach
    void setup() throws Exception {
        nexus = new ModelNexus(EMFTestUtil.createResourceSet(), ProviderPackage.eINSTANCE,
                () -> Mockito.mock(NotificationAccumulator.class), Mockito.mock(ActionHandler.class));
        manager = new SensinactModelManagerImpl(nexus);
        manager.createModel("cached").withService("svc").withResource("temperature").withType(Integer.class).build()
                .withResource("label").withType(String.class).build().withResource("reset").withType(Double.class)
                .withAction(List.of(new SimpleEntry<>("foo", String.class))).build().build().build();
    }

    private EClass service() {
        return nexus.getModel(EMFUtil.constructPackageUri("cached"), "cached").get().getEAllReferences().stream()
                .filter(r -> "svc".equals(r.getName())).findFirst().get().getEReferenceType();
    }

    /** The resources as they were found before the cache: attributes, operations, then containment references */
    private List<String> expected(EClass type) {
        List<String> names = new ArrayList<>();
        type.getEAllAttributes().stream().filter(a -> a.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE)
                .forEach(a -> names.add(a.getName()));
        type.getEAllOperations().stream().filter(o -> o.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE)
                .filter(o -> o != ProviderPackage.Literals.SERVICE___EIS_SET__ESTRUCTURALFEATURE)
                .forEach(o -> names.add(o.getName()));
        type.getEAllReferences().stream().filter(EReference::isContainment)
                .filter(r -> r != ProviderPackage.Literals.SERVICE__METADATA)
                .filter(r -> r.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE)
                .forEach(r -> names.add(r.getName()));
        return names;
    }

    private List<String> actual(EClass type) {
        return nexus.getResourcesForService(type).map(ETypedElement::getName).collect(Collectors.toList());
    }

    @Test
    void testResourcesAreTheSameAndInTheSameOrder() {
        EClass type = service();
        assertEquals(List.of("temperature", "label", "reset"), actual(type));
        assertEquals(expected(type), actual(type));
        assertSame(nexus.getResourcesForService(type).findFirst().get(),
                nexus.getResourcesForService(type).findFirst().get());
    }

    @Test
    void testResourcesAreKept() {
        EClass type = service();
        assertSame(EMFUtil.getServiceResources(type), EMFUtil.getServiceResources(type));
        assertThrows(UnsupportedOperationException.class, () -> EMFUtil.getServiceResources(type).clear());
    }

    @Test
    void testAddedResourceIsSeen() {
        EClass type = service();
        assertEquals(3, actual(type).size());
        nexus.createMandatoryResource(type, "added", Long.class, Instant.now(), null);
        assertEquals(List.of("temperature", "label", "added", "reset"), actual(type));
        assertEquals(expected(type), actual(type));
    }

    @Test
    void testAddedActionIsSeen() {
        EClass type = service();
        assertEquals(3, actual(type).size());
        manager.getModel("cached").getServices().get("svc").createResource("act").withType(Double.class)
                .withAction(List.of()).build();
        assertEquals(expected(type), actual(type));
        assertEquals(4, actual(type).size());
    }

    @Test
    void testRemovedResourceIsSeen() {
        EClass type = service();
        assertEquals(3, actual(type).size());
        EcoreUtil.delete(type.getEStructuralFeature("label"));
        assertEquals(List.of("temperature", "reset"), actual(type));
        EOperation op = type.getEOperations().get(0);
        EcoreUtil.delete(op);
        assertEquals(List.of("temperature"), actual(type));
    }

    @Test
    void testResourceOfASuperTypeIsSeen() {
        EClass parent = service();
        EClass child = EMFUtil.createEClass("child", parent.getEPackage(), null, parent);
        assertEquals(List.of("temperature", "label", "reset"), actual(child));
        nexus.createMandatoryResource(parent, "inherited", Long.class, Instant.now(), null);
        assertEquals(expected(child), actual(child));
        assertEquals(4, actual(child).size());
    }

    @Test
    void testActionOfASuperTypeIsSeen() {
        EClass parent = service();
        EClass child = EMFUtil.createEClass("child", parent.getEPackage(), null, parent);
        assertEquals(List.of("temperature", "label", "reset"), actual(child));
        manager.getModel("cached").getServices().get("svc").createResource("act").withType(Double.class)
                .withAction(List.of()).build();
        assertEquals(expected(child), actual(child));
        assertEquals(4, actual(child).size());
    }

    @Test
    void testNameIsKeptAndFollowsTheModel() {
        EClass model = nexus.getModel(EMFUtil.constructPackageUri("cached"), "cached").get();
        assertEquals("cached", EMFUtil.getModelName(model));
        assertEquals("cached", EMFUtil.getModelName(model));
        // The merged view is a copy: change the metadata held by the class itself
        ModelMetadata metadata = model.getEAnnotations().stream().flatMap(a -> a.getContents().stream())
                .filter(ModelMetadata.class::isInstance).map(ModelMetadata.class::cast).findFirst().get();
        metadata.setOriginalName("renamed");
        assertEquals("renamed", EMFUtil.getModelName(model));
    }

    @Test
    void testNameFollowsTheDetailOfTheMetadataAnnotation() {
        EClass model = nexus.getModel(EMFUtil.constructPackageUri("cached"), "cached").get();
        assertEquals("cached", EMFUtil.getModelName(model));
        EAnnotation metadata = model.getEAnnotation(EMFUtil.METADATA_ANNOTATION_SOURCE);
        metadata.getDetails().put("originalName", "detailed");
        assertEquals("detailed", EMFUtil.getModelName(model));
        metadata.getDetails().put("originalName", "changed");
        assertEquals("changed", EMFUtil.getModelName(model));
    }

    @Test
    void testNameFollowsTheAnnotation() {
        EClass model = nexus.getModel(EMFUtil.constructPackageUri("cached"), "cached").get();
        assertEquals("cached", EMFUtil.getModelName(model));
        EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
        annotation.setSource("model");
        annotation.getDetails().put("name", "annotated");
        model.getEAnnotations().add(annotation);
        assertEquals("annotated", EMFUtil.getModelName(model));
        annotation.getDetails().put("name", "changed");
        assertEquals("changed", EMFUtil.getModelName(model));
    }

    @Test
    void testNameOfAClassWithoutMetadata() {
        EClass plain = EMFUtil.createEClass("plain", service().getEPackage(), null);
        assertEquals("plain", EMFUtil.getModelName(plain));
        plain.setName("other");
        assertEquals("other", EMFUtil.getModelName(plain));
    }
}
