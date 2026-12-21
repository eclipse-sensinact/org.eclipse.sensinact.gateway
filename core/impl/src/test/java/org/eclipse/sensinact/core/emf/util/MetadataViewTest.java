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
*   Kentyou - initial API and implementation
**********************************************************************/
package org.eclipse.sensinact.core.emf.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.Instant;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EOperation;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.sensinact.core.model.ResourceType;
import org.eclipse.sensinact.core.model.impl.ResourceImpl;
import org.eclipse.sensinact.core.model.nexus.emf.EMFUtil;
import org.eclipse.sensinact.model.core.provider.Metadata;
import org.eclipse.sensinact.model.core.provider.ProviderFactory;
import org.eclipse.sensinact.model.core.provider.ResourceMetadata;
import org.junit.jupiter.api.Test;

/**
 * Checks the metadata read by the resource snapshots: the values must not depend on whether the model metadata
 * is copied or read in place.
 */
class MetadataViewTest {

    private static final Instant TIMESTAMP = Instant.parse("2026-01-02T03:04:05Z");

    private static ResourceMetadata metadata(org.eclipse.sensinact.model.core.provider.ResourceType type) {
        ResourceMetadata metadata = ProviderFactory.eINSTANCE.createResourceMetadata();
        metadata.setTimestamp(TIMESTAMP);
        metadata.setResourceType(type);
        metadata.getExtra().put("unit", EMFUtil.createMetadataValue(null, "C"));
        return metadata;
    }

    private static EAttribute attribute(ResourceMetadata metadata) {
        EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
        attribute.setName("temperature");
        attribute.setEType(EcorePackage.Literals.ESTRING);
        if (metadata != null) {
            EMFUtil.addMetaDataAnnotation(attribute, metadata);
        }
        return attribute;
    }

    @Test
    void testAttributesFromTheMetadataContent() {
        EAttribute attribute = attribute(metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR));

        Map<String, Object> attributes = EMFUtil.toMetadataAttributesToMap(attribute);

        assertEquals(Map.of("timestamp", TIMESTAMP, "unit", "C"), attributes);
    }

    @Test
    void testAttributesWithoutAnnotation() {
        assertEquals(Map.of(), EMFUtil.toMetadataAttributesToMap(attribute(null)));
    }

    @Test
    void testAttributesOverlaidByDetails() {
        ResourceMetadata metadata = metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR);
        EAttribute attribute = attribute(metadata);
        attribute.getEAnnotation(EMFUtil.METADATA_ANNOTATION_SOURCE).getDetails().put("unit", "K");
        attribute.getEAnnotation(EMFUtil.METADATA_ANNOTATION_SOURCE).getDetails().put("accuracy", "high");

        Map<String, Object> attributes = EMFUtil.toMetadataAttributesToMap(attribute);

        assertEquals(Map.of("timestamp", TIMESTAMP, "unit", "K", "accuracy", "high"), attributes);
        // The stored metadata is not changed by the overlay
        assertEquals("C", metadata.getExtra().get("unit").getValue());
        assertEquals(1, metadata.getExtra().size());
    }

    @Test
    void testAttributesWithProvidedMetadata() {
        EAttribute attribute = attribute(metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR));
        Metadata provided = ProviderFactory.eINSTANCE.createResourceMetadata();
        provided.setTimestamp(TIMESTAMP.plusSeconds(60));
        provided.getExtra().put("unit", EMFUtil.createMetadataValue(null, "F"));

        Map<String, Object> attributes = EMFUtil.toMetadataAttributesToMap(provided, attribute);

        assertEquals("F", attributes.get("unit"));
        assertEquals(TIMESTAMP.plusSeconds(60), attributes.get("timestamp"));
    }

    @Test
    void testAttributesDoNotChangeTheStoredMetadata() {
        ResourceMetadata metadata = metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR);
        EAttribute attribute = attribute(metadata);

        EMFUtil.toMetadataAttributesToMap(attribute).put("unit", "changed");
        EMFUtil.toMetadataAttributesToMap(attribute);

        assertSame(metadata, EMFUtil.getModelMetadata(attribute));
        assertEquals("C", metadata.getExtra().get("unit").getValue());
        assertEquals(TIMESTAMP, metadata.getTimestamp());
    }

    @Test
    void testReadOnlyViewIsTheStoredMetadataWithoutDetails() {
        ResourceMetadata metadata = metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR);

        assertSame(metadata, EMFUtil.getReadOnlyMetadataView(attribute(metadata)));
    }

    @Test
    void testReadOnlyViewIsTheMergedCopyWithDetails() {
        ResourceMetadata metadata = metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR);
        EAttribute attribute = attribute(metadata);
        attribute.getEAnnotation(EMFUtil.METADATA_ANNOTATION_SOURCE).getDetails().put("unit", "K");

        ResourceMetadata view = (ResourceMetadata) EMFUtil.getReadOnlyMetadataView(attribute);

        assertFalse(view == metadata);
        assertEquals("K", view.getExtra().get("unit").getValue());
        assertEquals("C", metadata.getExtra().get("unit").getValue());
    }

    @Test
    void testReadOnlyViewWithoutAnnotationOrContent() {
        assertNull(EMFUtil.getReadOnlyMetadataView(attribute(null)));

        EAttribute attribute = attribute(null);
        attribute.getEAnnotations().add(EcoreFactory.eINSTANCE.createEAnnotation());
        attribute.getEAnnotations().get(0).setSource(EMFUtil.METADATA_ANNOTATION_SOURCE);
        assertEquals(EMFUtil.getMergedModelMetadataView(attribute).eClass(),
                EMFUtil.getReadOnlyMetadataView(attribute).eClass());
    }

    @Test
    void testResourceTypeFromTheMetadata() {
        assertEquals(ResourceType.SENSOR,
                ResourceImpl.findResourceType(
                        attribute(metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR))));
        assertEquals(ResourceType.STATE_VARIABLE,
                ResourceImpl.findResourceType(
                        attribute(metadata(org.eclipse.sensinact.model.core.provider.ResourceType.STATE_VARIABLE))));
    }

    @Test
    void testResourceTypeWithoutMetadata() {
        assertEquals(ResourceType.PROPERTY, ResourceImpl.findResourceType(attribute(null)));
        EOperation operation = EcoreFactory.eINSTANCE.createEOperation();
        assertEquals(ResourceType.ACTION, ResourceImpl.findResourceType(operation));
    }

    @Test
    void testResourceTypeOverlaidByDetails() {
        EAttribute attribute = attribute(metadata(org.eclipse.sensinact.model.core.provider.ResourceType.SENSOR));
        attribute.getEAnnotation(EMFUtil.METADATA_ANNOTATION_SOURCE).getDetails().put("resourceType",
                "STATE_VARIABLE");

        assertEquals(ResourceType.STATE_VARIABLE, ResourceImpl.findResourceType(attribute));
        assertFalse(EMFUtil.getModelMetadata(attribute).getExtra().isEmpty());
        assertNull(EMFUtil.getModelMetadata(attribute(null)));
    }
}
