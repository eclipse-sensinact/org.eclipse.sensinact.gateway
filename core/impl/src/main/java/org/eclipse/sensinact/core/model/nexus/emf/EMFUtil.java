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
*   Data In Motion - initial API and implementation
*   Kentyou - fixes and updates to include a basic sensiNact provider
**********************************************************************/
package org.eclipse.sensinact.core.model.nexus.emf;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EModelElement;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EOperation;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EParameter;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.EFactoryImpl;
import org.eclipse.emf.ecore.impl.MinimalEObjectImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.model.core.provider.ActionMetadata;
import org.eclipse.sensinact.model.core.provider.ActionParameterMetadata;
import org.eclipse.sensinact.model.core.provider.Metadata;
import org.eclipse.sensinact.model.core.provider.MetadataValue;
import org.eclipse.sensinact.model.core.provider.ModelMetadata;
import org.eclipse.sensinact.model.core.provider.NexusMetadata;
import org.eclipse.sensinact.model.core.provider.ProviderFactory;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.eclipse.sensinact.model.core.provider.ResourceMetadata;
import org.eclipse.sensinact.model.core.provider.ServiceReferenceMetadata;
import org.osgi.util.converter.ConversionException;
import org.osgi.util.converter.Converter;
import org.osgi.util.converter.ConverterFunction;
import org.osgi.util.converter.Converters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Some Helper methods to work with Ecores.
 *
 * @author Juergen Albert
 * @since 5 Oct 2022
 */
public class EMFUtil {

    /** METADATA2 */
    public static final String METADATA_ANNOTATION_SOURCE = "Metadata";

    private static final String ORIGINAL_NAME_DETAIL = "originalName";

    private static final Logger LOG = LoggerFactory.getLogger(EMFUtil.class);

    private static final Converter converter;
    private static final ObjectMapper mapper = JsonMapper.builder().build();
    private static final Map<Class<?>, EClassifier> typeMap = new HashMap<Class<?>, EClassifier>();
    static {
        converter = Converters.newConverterBuilder().rule(EMFUtil::convertRecords)
                .errorHandler(EMFUtil::fallbackConversion).build();
        EcorePackage.eINSTANCE.getEClassifiers().forEach(ec -> typeMap.put(ec.getInstanceClass(), ec));
        ProviderPackage.eINSTANCE.getEClassifiers().forEach(ed -> typeMap.put(ed.getInstanceClass(), ed));
    }

    // TODO: what to use as good default?
    public static final String BASE_PACKAGE_URI = "https://eclipse.org/sensinact/";
    public static final String DEFAULT_SENSINACT_PACKAGE_URI = BASE_PACKAGE_URI + "default";

    private static Object fallbackConversion(Object o, Type t) {
        try {
            // Avoid infinite recursion when the input is a String
            return o instanceof String ? ConverterFunction.CANNOT_HANDLE : converter.convert(o.toString()).to(t);
        } catch (Exception e) {
            return ConverterFunction.CANNOT_HANDLE;
        }
    }

    public static Map<String, Object> toMetadataAttributesToMap(ETypedElement attribute) {
        return toMetadataAttributesToMap(null, attribute);
    }

    public static Map<String, Object> toMetadataAttributesToMap(Metadata metadata, EModelElement element) {
        // Sized for the attributes of the metadata of a resource and a few more entries, so it does not grow
        Map<String, Object> attributes = new HashMap<>(32);

        // Get merged (extra | details) metadata
        NexusMetadata nexusMetadata = getReadOnlyMetadataView(element);
        if (nexusMetadata != null) {
            attributes.put("timestamp", nexusMetadata.getTimestamp());
            nexusMetadata.getExtra().forEach(entry -> attributes.put(entry.getKey(), entry.getValue().getValue()));
        }

        // Use provided metadata
        if (metadata != null) {
            // Same attributes as toEObjectAttributesToMap, put directly: the map and the stream it needs are costly
            for (EAttribute attribute : metadata.eClass().getEAllAttributes()) {
                if (attribute.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE) {
                    attributes.put(attribute.getName(), metadata.eGet(attribute));
                }
            }
            for (Entry<String, MetadataValue> entry : metadata.getExtra()) {
                attributes.put(entry.getKey(), entry.getValue().getValue());
            }
        }
        return attributes;
    }

    /**
     * This method will look if the element has an {@link EAnnotation} with the
     * source {@link EMFUtil#METADATA_ANNOTATION_SOURCE}. If one is found it will
     * look if the content list contains a {@link NexusMetadata} object and return
     * it as is. It will return null otherwise.
     *
     * @param element the Feature to look
     * @return The {@link NexusMetadata} found in the content list of the
     *         {@link EAnnotation} or null
     */
    public static NexusMetadata getModelMetadata(EModelElement element) {
        EAnnotation eAnnotation = element.getEAnnotation(METADATA_ANNOTATION_SOURCE);
        if (eAnnotation != null) {
            return eAnnotation.getContents().stream().filter(meta -> meta instanceof NexusMetadata)
                    .map(NexusMetadata.class::cast).findFirst().orElseGet(() -> null);
        }
        return null;
    }

    /**
     * This method returns a {@link NexusMetadata} object that merges both the extra
     * and details of the {@link EAnnotation} with the source
     * {@link EMFUtil#METADATA_ANNOTATION_SOURCE}.
     *
     * The result is therefore an unlinked view of the metadata loaded from the
     * model element. To update the metadata of the model element, use the
     * {@link #getModelMetadata(EModelElement)} method to get direct access to the
     * metadata object.
     *
     * If no annotation is found, an empty NexusMetadata object will be created and
     * returned.
     *
     * @param element the Feature to look
     * @return A merged view of the metadata found in the content list and details
     *         of the {@link EAnnotation}.
     */
    public static NexusMetadata getMergedModelMetadataView(EModelElement element) {
        return getMergedModelMetadataView(element, null);
    }

    /**
     * This method returns a {@link NexusMetadata} object that merges both the extra
     * and details of the {@link EAnnotation} with the source
     * {@link EMFUtil#METADATA_ANNOTATION_SOURCE}.
     *
     * The result is therefore an unlinked view of the metadata loaded from the
     * model element. To update the metadata of the model element, use the
     * {@link #getModelMetadata(EModelElement)} method to get direct access to the
     * metadata object.
     *
     * If no annotation is found, an empty NexusMetadata object will be created and
     * returned.
     *
     * @param element  the Feature to look
     * @param metadata the existing metadata to merge
     * @return A merged view of the metadata found in the content list and details
     *         of the {@link EAnnotation}.
     */
    public static NexusMetadata getMergedModelMetadataView(EModelElement element, Metadata metadata) {
        final EAnnotation eAnnotation = element.getEAnnotation(METADATA_ANNOTATION_SOURCE);
        if (eAnnotation == null) {
            return null;
        }

        final NexusMetadata result = eAnnotation.getContents().stream().filter(meta -> meta instanceof NexusMetadata)
                .map(NexusMetadata.class::cast).findFirst()
                .map(m -> EcoreUtil.copy(m))
                .orElseGet(() -> createCorrectNexusMetadata(element));

        EMap<String, MetadataValue> resultExtra = result.getExtra();
        if (eAnnotation != null && !eAnnotation.getDetails().isEmpty()) {
            for (final Entry<String, String> entry : eAnnotation.getDetails().entrySet()) {
                final EStructuralFeature eStructuralFeature = result.eClass().getEStructuralFeature(entry.getKey());
                if (eStructuralFeature instanceof EAttribute attribute) {
                    result.eSet(eStructuralFeature,
                            EcoreUtil.createFromString(attribute.getEAttributeType(), entry.getValue()));
                } else {
                    resultExtra.put(entry.getKey(), createMetadataValue(null, entry.getValue()));
                }
            }
        }

        if (metadata != null) {
            // Merge provided metadata
            streamAttributes(metadata.eClass())
                    .filter(metadata::eIsSet)
                    .forEach(a -> result.eSet(a, metadata.eGet(a)));

            // Copy on put, to avoid the change of container setting the value in the
            // metadata EMap to null
            metadata.getExtra().forEach(e -> resultExtra.put(e.getKey(), EcoreUtil.copy(e.getValue())));
        }

        return result;
    }

    /**
     * Returns the same metadata as {@link #getMergedModelMetadataView(EModelElement)}, for callers that only read
     * it. When the element has no details to merge, the metadata stored in the {@link EAnnotation} is returned
     * as is, instead of a copy, as copying it for every resource of every snapshot is costly.
     *
     * The result must not be modified, as it can be the stored metadata itself.
     *
     * @param element the element to look
     * @return the metadata to read, or null if the element has no metadata annotation
     */
    public static NexusMetadata getReadOnlyMetadataView(EModelElement element) {
        final EAnnotation eAnnotation = element.getEAnnotation(METADATA_ANNOTATION_SOURCE);
        if (eAnnotation != null && eAnnotation.getDetails().isEmpty()) {
            for (EObject content : eAnnotation.getContents()) {
                if (content instanceof NexusMetadata stored) {
                    return stored;
                }
            }
        }
        return getMergedModelMetadataView(element);
    }

    public static MetadataValue createMetadataValue(Instant timestamp, Object value) {
        return handleMetadataValue(ProviderFactory.eINSTANCE.createMetadataValue(), timestamp, value);
    }

    public static MetadataValue handleMetadataValue(MetadataValue customMetadata, Instant timestamp, Object value) {
        customMetadata.setTimestamp(timestamp);
        customMetadata.setValue(value);
        return customMetadata;
    }

    private static NexusMetadata createCorrectNexusMetadata(EModelElement element) {

        if (element instanceof EAttribute || element instanceof EReference) {
            return ProviderFactory.eINSTANCE.createResourceMetadata();
        } else if (element instanceof EOperation) {
            return ProviderFactory.eINSTANCE.createActionMetadata();
        } else if (element instanceof EParameter) {
            return ProviderFactory.eINSTANCE.createActionParameterMetadata();
        } else if (element instanceof EClass) {
            return ProviderFactory.eINSTANCE.createModelMetadata();
        }
        throw new UnsupportedOperationException(
                element.eClass().getName() + " is unsupported and we can't create fitting Metadata for it.");
    }

    public static Map<String, Object> toEObjectAttributesToMap(EObject eObject) {
        return toEObjectAttributesToMap(eObject, false);
    }

    public static Map<String, Object> toEObjectAttributesToMap(EObject eObject, boolean ignoreUnset) {
        return toEObjectAttributesToMap(eObject, ignoreUnset, Collections.emptyList(), null, null);
    }

    public static Map<String, Object> toEObjectAttributesToMap(EObject eObject, boolean ignoreUnset,
            List<EStructuralFeature> ignoreList, EStructuralFeature replacementFeature, Object replacementValue) {
        Map<String, Object> result = new HashMap<String, Object>();
        streamAttributes(eObject.eClass()).filter(Predicate.not(ignoreList::contains))
                .filter(ea -> !ignoreUnset || eObject.eIsSet(ea))
                .forEach(a -> result.put(a.getName(), eObject.eGet(a)));
        if (replacementFeature != null) {
            result.put(replacementFeature.getName(), replacementValue);
        }
        return result;
    }

    /**
     * Provides a {@link Stream} of all {@link EAttribute}s, filtering out all
     * Attributes that are part of {@link EObject} and above
     *
     * @param eClass the {@link EClass} to get Attributes from
     */
    public static Stream<EAttribute> streamAttributes(EClass eClass) {
        return eClass.getEAllAttributes().stream()
                // We don't want attributes from EObject and anything above
                .filter(ea -> ea.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE);
    }

    public static EParameter createActionParameter(Entry<String, Class<?>> entry, EPackage ePackage) {
        ActionParameterMetadata metaData = ProviderFactory.eINSTANCE.createActionParameterMetadata();
        metaData.setTimestamp(Instant.now());
        EParameter parameter = EcoreFactory.eINSTANCE.createEParameter();
        parameter.setName(entry.getKey());
        parameter.setEType(convertClass(entry.getValue(), ePackage));
        addMetaDataAnnotation(parameter, metaData);
        return parameter;
    }

    public static void addMetaDataAnnotation(EModelElement model, EObject metaData) {
        EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
        annotation.getContents().add(metaData);
        annotation.setSource(METADATA_ANNOTATION_SOURCE);
        model.getEAnnotations().add(annotation);
    }

    /**
     * Tries to find the {@link EDataType} for the given {@link Class}. If it isn't
     * found, it looks in the given ePackage as well. If none is found there as
     * well, one is created and attached to the given EPackage.
     *
     * @param clazz    the {@link Class} to find the {@link EDataType} for
     * @param ePackage the {@link EPackage} to scan or attach the new one to
     * @return the {@link EDataType}
     */
    private static EClassifier convertClass(Class<?> clazz, EPackage ePackage) {
        EClassifier eClassifier = typeMap.get(clazz);
        if (eClassifier == null) {
            eClassifier = ePackage.getEClassifiers().stream().filter(EDataType.class::isInstance)
                    .map(EDataType.class::cast).filter(dataType -> dataType.getInstanceClass().equals(clazz))
                    .findFirst().orElseGet(() -> null);
            if (eClassifier == null) {
                LOG.warn(
                        "The class {} has no matching EClassifier in the Ecore, Provider or give or {} EPackage. Creating an anonymous EDataType",
                        clazz, ePackage.getName());
                EDataType dataType = EcorePackage.eINSTANCE.getEcoreFactory().createEDataType();
                dataType.setInstanceClass(clazz);
                dataType.setName("Anonymous EDataType for class " + clazz.getName());
                ePackage.getEClassifiers().add(dataType);
                eClassifier = dataType;
            }
        }
        return eClassifier;
    }

    /**
     * @param name   the name of the {@link EAttribute}
     * @param eClass the {@link EClass} to add the Attribute to
     * @param type   the data type of the attribute
     */
    public static void addAttribute(String name, EClassifier type, EClass eClass) {
        EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
        attribute.setName(name);
        attribute.setEType(type);
        eClass.getEAttributes().add(attribute);
    }

    /**
     * @param name      the name of the EClass
     * @param superType the super type {@link EClass} to use
     */
    public static EClass createEClass(String name, EPackage ePackage,
            Function<EClass, List<EAnnotation>> annotationCreator, EClass... superTypes) {
        EClass eClass = EcoreFactory.eINSTANCE.createEClass();
        eClass.setName(name);
        eClass.getESuperTypes().addAll(Arrays.asList(superTypes));
        ePackage.getEClassifiers().add(eClass);
        if (annotationCreator != null) {
            eClass.getEAnnotations().addAll(annotationCreator.apply(eClass));
        }
        return eClass;
    }

    public static EPackage createPackage(String name, String nsUri, String prefix, ResourceSet resourceSet) {
        Resource resource = new XMIResourceImpl(URI.createURI(nsUri));
        EPackage ePackage = EcoreFactory.eINSTANCE.createEPackage();
        resource.getContents().add(ePackage);
        ePackage.setName(name);
        ePackage.setNsPrefix(prefix);
        ePackage.setNsURI(nsUri);
        ePackage.setEFactoryInstance(new EFactoryImpl() {
            @Override
            protected EObject basicCreate(EClass eClass) {
                return eClass.getInstanceClassName() == "java.util.Map$Entry"
                        ? new MinimalEObjectImpl.Container.Dynamic.BasicEMapEntry<String, String>(eClass)
                        : new MinimalEObjectImpl.Container.Dynamic.Permissive(eClass);
            }
        });
        resourceSet.getPackageRegistry().put(nsUri, ePackage);
        return ePackage;
    }

    public static EAnnotation createEAnnotation(String source, Map<String, String> detailKeys) {
        EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
        annotation.setSource(source);
        annotation.getDetails().putAll(detailKeys);
        return annotation;
    }

    public static EAnnotation createEAnnotation(String source, List<EObject> content) {
        EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
        annotation.setSource(source);
        annotation.getContents().addAll(content);
        return annotation;
    }

    public static EReference createEReference(EClass parent, String refName, EClass type, boolean containment,
            Function<EStructuralFeature, List<EAnnotation>> annotationCreator) {
        EReference feature = EcoreFactory.eINSTANCE.createEReference();
        feature.setName(refName);
        feature.setEType(type);
        feature.setContainment(containment);
        parent.getEStructuralFeatures().add(feature);
        if (annotationCreator != null) {
            List<EAnnotation> annotations = annotationCreator.apply(feature);
            feature.getEAnnotations().addAll(annotations);
        }
        return feature;
    }

    public static EReference createServiceReference(EClass parent, String refName, EClass type, boolean containment) {
        EReference feature = createEReference(parent, refName, type, containment, null);
        ServiceReferenceMetadata metaData = ProviderFactory.eINSTANCE.createServiceReferenceMetadata();
        addMetaDataAnnotation(feature, metaData);
        return feature;
    }

    public static ResourceMetadata createResourceAttribute(EClass service, String resource, Class<?> type,
            Object defaultValue, int lowerBound, int upperBound) {
        ResourceMetadata metaData = ProviderFactory.eINSTANCE.createResourceMetadata();
        EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
        attribute.setName(resource);
        attribute.setEType(convertClass(type, service.getEPackage()));
        attribute.setLowerBound(lowerBound);
        attribute.setUpperBound(upperBound);
        if (defaultValue != null) {
            attribute.setDefaultValue(defaultValue);
        }
        service.getEStructuralFeatures().add(attribute);
        addMetaDataAnnotation(attribute, metaData);
        return metaData;
    }

    public static Object convertToTargetType(EClassifier targetType, Object o) {
        return convertToTargetType(targetType.getInstanceClass(), o);
    }

    public static Object convertToTargetType(Type targetType, Object o) {
        return convertToTargetType((EDataType) typeMap.get(targetType), targetType, o);
    }

    private static Object convertToTargetType(EDataType targetEType, Type targetType, Object o) {
        Object converted;
        if (o == null || (targetType instanceof Class && ((Class<?>) targetType).isInstance(o))) {
            converted = o;
        } else {
            // Fast path this as we use GeoJSON a lot and the converter isn't able to handle
            // sealed types
            if (targetType instanceof Class && GeoJsonObject.class.isAssignableFrom((Class<?>) targetType)) {
                // Go via Jackson to use the JSON mapping
                try {
                    converted = o instanceof String ? mapper.readValue((String) o, (Class<?>) targetType)
                            : mapper.convertValue(o, (Class<?>) targetType);
                } catch (JacksonException e) {
                    LOG.error("Unable to process location data {} into target type {}", o, targetType);
                    throw new ConversionException("Unable to convert location data", e);
                }
            } else {
                EClassifier type = typeMap.get(o.getClass());
                if (type == null || targetEType == null) {
                    try {
                        converted = converter.convert(o).to(targetType);
                    } catch (ConversionException | IllegalArgumentException e) {
                        if (targetEType != null) {
                            try {
                                converted = convertToTargetType(targetEType, targetType, mapper.writeValueAsString(o));
                            } catch (Exception e2) {
                                throw e;
                            }
                        } else {
                            throw e;
                        }
                    }
                } else {
                    String string = type.getEPackage().getEFactoryInstance().convertToString((EDataType) type, o);
                    converted = targetEType.getEPackage().getEFactoryInstance().createFromString(targetEType, string);
                }
            }
        }
        return converted;
    }

    /**
     * {@link ConverterFunction} that handles record inputs and targets.
     *
     * Returns {@link ConverterFunction#CANNOT_HANDLE} if neither input nor target
     * are records.
     *
     * @param obj        Input object
     * @param targetType Target type
     * @return The converted object or {@link ConverterFunction#CANNOT_HANDLE}
     * @throws ConversionException Error accessing input record value
     * @throws Exception           Error calling target record constructor
     */
    private static Object convertRecords(Object obj, Type targetType) throws Exception {

        final Map<String, Object> recordAsMap;

        if (Record.class.isInstance(obj)) {
            // Input is record
            RecordComponent[] recordComponents = obj.getClass().getRecordComponents();
            recordAsMap = Arrays.stream(recordComponents).collect(Collectors.toMap(rc -> rc.getName(), rc -> {
                try {
                    return rc.getAccessor().invoke(obj);
                } catch (IllegalAccessException | IllegalArgumentException | InvocationTargetException e) {
                    throw new ConversionException("Error accessing " + rc.getName(), e);
                }
            }));
        } else if (targetType instanceof Class targetClass && targetClass.isRecord()) {
            // Other input with a record target
            recordAsMap = converter.convert(obj).to(new org.osgi.util.converter.TypeReference<Map<String, Object>>() {
            });
        } else {
            // Neither input nor output are records
            return ConverterFunction.CANNOT_HANDLE;
        }

        if (targetType instanceof Class targetClass && targetClass.isRecord()) {
            RecordComponent[] targetRecordComponents = targetClass.getRecordComponents();
            @SuppressWarnings("unchecked")
            Constructor<?> recordConstructor = targetClass.getConstructor(
                    Arrays.stream(targetRecordComponents).map(rc -> rc.getType()).toArray(Class[]::new));
            return recordConstructor.newInstance(Arrays.stream(targetRecordComponents)
                    .map(rc -> converter.convert(recordAsMap.get(rc.getName())).to(rc.getGenericType())).toArray());
        }

        return converter.convert(recordAsMap).to(targetType);
    }

    /**
     * Updates the given NexusMetadata with the given values.
     *
     * @param meta      Metadata to update
     * @param timestamp Update timestamp
     * @param locked    Nexus Metadata lock flag
     * @param name      Original container name
     * @param extra     Additional metadata to add/update
     */
    public static void fillMetadata(NexusMetadata meta, Instant timestamp, boolean locked, String name,
            EMap<String, MetadataValue> extra) {
        meta.setTimestamp(timestamp);
        meta.setLocked(locked);
        meta.setOriginalName(name);

        EMap<String, MetadataValue> metadataExtra = meta.getExtra();
        extra.forEach(e -> metadataExtra.put(e.getKey(), e.getValue()));
    }

    public static EOperation createAction(EClass serviceEClass, String name, Class<?> type, List<EParameter> params,
            int lowerBound, int upperBound) {
        ActionMetadata metaData = ProviderFactory.eINSTANCE.createActionMetadata();
        EOperation operation = EcoreFactory.eINSTANCE.createEOperation();
        operation.setName(name);
        operation.setEType(convertClass(type, serviceEClass.getEPackage()));
        operation.getEParameters().addAll(params);
        operation.setLowerBound(lowerBound);
        operation.setUpperBound(upperBound);
        serviceEClass.getEOperations().add(operation);
        addMetaDataAnnotation(operation, metaData);
        return operation;
    }

    /**
     * Checks if an Attribute is Marked to have a special Provider name. If not it
     * uses the ID Attribute
     *
     * @param eObject the {@link EObject} to check
     * @return the providerName or null
     */
    public static String getProviderName(EObject eObject) {
        return eObject.eClass().getEAllAttributes().stream().filter(ea -> ea.getEAnnotation("ProviderName") != null)
                .findFirst()
                .map(ea -> !eObject.eIsSet(ea) ? null
                        : EcoreUtil.convertToString(ea.getEAttributeType(), eObject.eGet(ea)))
                .orElseGet(() -> EcoreUtil.getID(eObject));
    }

    /**
     * Get the name of the model:
     * <ol>
     * <li>From the model {@link EAnnotation}</li>
     * <li>From the {@link ModelMetadata#getOriginalName()}</li>
     * <li>From the name of the {@link EClass}</li>
     * </ol>
     *
     * The name is kept per class, see {@link EClassCache}: like the rest of the EMF model, it is read from the thread of
     * the gateway.
     *
     * @param model EClass of the model
     * @return model name
     */
    public static String getModelName(EClass model) {
        return EClassCache.of(model).getName(EMFUtil::readModelName);
    }

    private static String readModelName(EClass model) {
        EAnnotation modelAnnotation = model.getEAnnotation("model");
        if (modelAnnotation != null) {
            return modelAnnotation.getDetails().get("name");
        }
        // Read the name in place: the merged view copies the whole metadata, and this
        // method is called for every provider of every listing
        EAnnotation metadataAnnotation = model.getEAnnotation(METADATA_ANNOTATION_SOURCE);
        if (metadataAnnotation != null) {
            String override = metadataAnnotation.getDetails().get(ORIGINAL_NAME_DETAIL);
            if (override != null) {
                return override;
            }
            for (EObject content : metadataAnnotation.getContents()) {
                if (content instanceof ModelMetadata metadata) {
                    return metadata.getOriginalName();
                }
            }
            return null;
        }
        return model.getName();
    }

    /**
     * The resources of a service: its attributes, then its operations, then its containment references, without those
     * of EMF itself and the ones of the service base class that are not resources. The result is kept per class
     * and is read only. Like the rest of the EMF model, it is read from the thread of the gateway.
     *
     * @param svcClass the class of the service
     * @return the resources of the service
     */
    public static List<ETypedElement> getServiceResources(EClass svcClass) {
        return EClassCache.of(svcClass).getResources(EMFUtil::readServiceResources);
    }

    private static List<ETypedElement> readServiceResources(EClass svcClass) {
        return Stream.concat(
                Stream.concat(
                        svcClass.getEAllAttributes().stream()
                                .filter(o -> o.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE),
                        svcClass.getEAllOperations().stream()
                                .filter(o -> o.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE)
                                .filter(Predicate
                                        .not(ProviderPackage.Literals.SERVICE___EIS_SET__ESTRUCTURALFEATURE::equals))),
                svcClass.getEAllReferences().stream().filter(EReference::isContainment)
                        .filter(ref -> ref != ProviderPackage.Literals.SERVICE__METADATA)
                        .filter(o -> o.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE))
                .collect(Collectors.toList());
    }

    /**
     * TODO: we have to sanitize the name, so it fits the conventions of EMF
     *
     * @param modelName the model name to construct a URI from
     * @return the constructed uri of the package, using the given basepackage
     */
    public static String constructPackageUri(String baseUri, String modelName) {
        StringBuilder uri = new StringBuilder(baseUri);
        if (!baseUri.endsWith("/")) {
            uri.append("/");
        }
        return uri.append(modelName).toString();
    }

    /**
     * @param modelName
     * @return
     */
    public static String constructPackageUri(String modelName) {
        return constructPackageUri(BASE_PACKAGE_URI, modelName);
    }

    /**
     * @param model
     * @return
     */
    public static String constructPackageUri(EClass eClass) {
        return constructPackageUri(BASE_PACKAGE_URI, getModelName(eClass));
    }
}
