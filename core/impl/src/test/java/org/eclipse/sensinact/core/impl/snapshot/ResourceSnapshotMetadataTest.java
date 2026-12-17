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
package org.eclipse.sensinact.core.impl.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.emf.common.util.BasicEMap;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.sensinact.core.command.impl.ActionHandler;
import org.eclipse.sensinact.core.emf.util.EMFTestUtil;
import org.eclipse.sensinact.core.model.nexus.ModelNexus;
import org.eclipse.sensinact.core.model.nexus.emf.EMFUtil;
import org.eclipse.sensinact.core.notification.impl.NotificationAccumulator;
import org.eclipse.sensinact.model.core.provider.NexusMetadata;
import org.eclipse.sensinact.model.core.provider.ProviderFactory;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.eclipse.sensinact.model.core.provider.ResourceValueMetadata;
import org.eclipse.sensinact.model.core.provider.Service;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The metadata of a resource snapshot keeps the values that the stored metadata had when the snapshot was made.
 */
class ResourceSnapshotMetadataTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    // Not the time of the model, to see which one is in the map
    private static final Instant STORED = NOW.plusSeconds(5);

    private EAttribute feature;
    private ResourceValueMetadata stored;
    private ServiceSnapshotImpl parent;

    @BeforeEach
    void setup() throws Exception {
        ModelNexus nexus = new ModelNexus(EMFTestUtil.createResourceSet(), ProviderPackage.eINSTANCE,
                () -> org.mockito.Mockito.mock(NotificationAccumulator.class), mock(ActionHandler.class));
        EClass model = nexus.createModel("meta", NOW);
        EClass svc = nexus.createService(model, "svc", "Svc", NOW).getEReferenceType();
        feature = nexus.createResource(svc, "rc", String.class, NOW, null, null, false, 0, false, 1, 1);

        // The metadata of the instance, with an extra value and a timestamp
        stored = spy(ProviderFactory.eINSTANCE.createResourceValueMetadata());
        stored.setTimestamp(STORED);
        stored.getExtra().put("unit", EMFUtil.createMetadataValue(NOW, "celsius"));

        // Only count the reads of the code under test
        clearInvocations(stored);

        EMap<ETypedElement, ResourceValueMetadata> metadata = new BasicEMap<>();
        metadata.put(feature, stored);
        Service service = mock(Service.class);
        when(service.getMetadata()).thenReturn(metadata);
        parent = mock(ServiceSnapshotImpl.class);
        when(parent.getModelService()).thenReturn(service);
    }

    @Test
    void testMetadataKeepsTheValuesOfTheSnapshot() {
        ResourceSnapshotImpl snapshot = new ResourceSnapshotImpl(parent, feature, NOW);
        // The stored metadata is live: later changes must not reach the snapshot
        stored.getExtra().put("unit", EMFUtil.createMetadataValue(NOW, "kelvin"));
        stored.getExtra().put("added", EMFUtil.createMetadataValue(NOW, "x"));
        stored.setTimestamp(NOW.plusSeconds(60));
        Map<String, Object> metadata = snapshot.getMetadata();
        assertEquals("celsius", metadata.get("unit"));
        assertEquals(STORED, metadata.get("timestamp"));
        assertFalse(metadata.containsKey("added"));
    }

    @Test
    void testMetadataIsReadOnlyOnceWhenTheSnapshotIsBuilt() {
        ResourceSnapshotImpl snapshot = new ResourceSnapshotImpl(parent, feature, NOW);
        verify(stored, atLeastOnce()).getExtra();
        clearInvocations(stored);
        snapshot.getMetadata();
        snapshot.getMetadata();
        verifyNoInteractions(stored);
    }

    @Test
    void testMetadataIsTheMapOfTheMetadata() {
        ResourceSnapshotImpl snapshot = new ResourceSnapshotImpl(parent, feature, NOW);
        assertEquals(EMFUtil.toMetadataAttributesToMap(stored, feature), snapshot.getMetadata());
    }

    @Test
    void testMapHasTheModelAndTheStoredMetadata() {
        // Built from the parts, not with the method under test
        Map<String, Object> expected = new HashMap<>();
        NexusMetadata model = EMFUtil.getMergedModelMetadataView(feature);
        expected.put("timestamp", model.getTimestamp());
        model.getExtra().forEach(e -> expected.put(e.getKey(), e.getValue().getValue()));
        expected.putAll(EMFUtil.toEObjectAttributesToMap(stored));
        stored.getExtra().forEach(e -> expected.put(e.getKey(), e.getValue().getValue()));

        assertEquals(expected, EMFUtil.toMetadataAttributesToMap(stored, feature));
        assertEquals("celsius", expected.get("unit"));
        assertEquals(STORED, expected.get("timestamp"));
    }

    @Test
    void testEachSnapshotHasItsOwnMap() {
        ResourceSnapshotImpl first = new ResourceSnapshotImpl(parent, feature, NOW);
        ResourceSnapshotImpl second = new ResourceSnapshotImpl(parent, feature, NOW);
        assertSame(first.getMetadata(), first.getMetadata());
        assertNotSame(first.getMetadata(), second.getMetadata());
    }

    @Test
    void testServiceNotSet() {
        when(parent.getModelService()).thenReturn(null);
        ResourceSnapshotImpl snapshot = new ResourceSnapshotImpl(parent, feature, NOW);
        Map<String, Object> metadata = snapshot.getMetadata();
        assertNotNull(metadata);
        assertTrue(metadata.containsKey("timestamp"), "The metadata of the model is still there");
        assertEquals(EMFUtil.toMetadataAttributesToMap(null, feature), metadata);
    }
}
