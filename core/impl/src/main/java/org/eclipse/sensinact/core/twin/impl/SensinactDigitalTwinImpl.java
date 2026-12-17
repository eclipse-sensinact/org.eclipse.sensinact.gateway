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
package org.eclipse.sensinact.core.twin.impl;

import java.time.Instant;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.sensinact.core.command.impl.CommandScopedImpl;
import org.eclipse.sensinact.core.emf.twin.SensinactEMFDigitalTwin;
import org.eclipse.sensinact.core.emf.twin.SensinactEMFProvider;
import org.eclipse.sensinact.core.impl.snapshot.ProviderSnapshotImpl;
import org.eclipse.sensinact.core.impl.snapshot.ResourceSnapshotImpl;
import org.eclipse.sensinact.core.impl.snapshot.ServiceSnapshotImpl;
import org.eclipse.sensinact.core.model.ResourceType;
import org.eclipse.sensinact.core.model.nexus.ModelNexus;
import org.eclipse.sensinact.core.model.nexus.emf.EMFUtil;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.core.twin.DefaultTimedValue;
import org.eclipse.sensinact.core.twin.SensinactResource;
import org.eclipse.sensinact.core.twin.SensinactService;
import org.eclipse.sensinact.core.twin.TimedValue;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.model.core.provider.Metadata;
import org.eclipse.sensinact.model.core.provider.Provider;
import org.eclipse.sensinact.model.core.provider.ProviderPackage;
import org.eclipse.sensinact.model.core.provider.Service;
import org.osgi.util.promise.PromiseFactory;

public class SensinactDigitalTwinImpl extends CommandScopedImpl implements SensinactEMFDigitalTwin {

    private static final EnumSet<SnapshotOption> NO_SNAPSHOT_OPTIONS = EnumSet.noneOf(SnapshotOption.class);
    private final ModelNexus nexusImpl;
    private final PromiseFactory pf;

    public SensinactDigitalTwinImpl(ModelNexus nexusImpl, PromiseFactory pf) {
        super(new AtomicBoolean(true));
        this.nexusImpl = nexusImpl;
        this.pf = pf;
    }

    /**
     * Returns the known providers
     */
    @Override
    public List<SensinactProviderImpl> getProviders() {
        checkValid();
        return nexusImpl.getProviders().stream().map(this::toProvider).collect(Collectors.toList());
    }

    /*
     * (non-Javadoc)
     *
     * @see org.eclipse.sensinact.core.twin.SensinactDigitalTwin#getProvider(org.
     * eclipse.emf.ecore.EClass, java.lang.String)
     */
    @Override
    public SensinactProviderImpl getProvider(EClass model, String id) {
        if (model != ProviderPackage.Literals.PROVIDER
                || !model.getEAllSuperTypes().contains(ProviderPackage.Literals.PROVIDER)) {
            throw new IllegalArgumentException("The requested eClass must have Provider as a super class");
        }
        final Provider provider = nexusImpl.getProvider(model, id);
        if (provider == null) {
            return null;
        }

        return toProvider(provider);
    }

    /**
     * Returns the known providers
     */
    @Override
    public List<SensinactProviderImpl> getProviders(String modelPackageUri, String model) {
        checkValid();
        return nexusImpl.getProviders(modelPackageUri, model).stream().map(this::toProvider)
                .collect(Collectors.toList());
    }

    @Override
    public SensinactProviderImpl getProvider(String modelPackageUri, String model, String providerName) {
        checkValid();
        final Provider provider = nexusImpl.getProvider(modelPackageUri, model, providerName);
        if (provider == null) {
            return null;
        }

        return toProvider(provider);
    }

    @Override
    public SensinactProviderImpl getProvider(String providerName) {
        checkValid();
        final Provider provider = nexusImpl.getProvider(providerName);
        if (provider == null) {
            return null;
        }

        return toProvider(provider);
    }

    @Override
    public SensinactEMFProvider createProvider(String modelPackageUri, String model, String providerName) {
        return toProvider(nexusImpl.createProviderInstance(modelPackageUri, model, providerName));
    }

    @Override
    public SensinactEMFProvider createProvider(String modelPackageUri, String model, String providerName,
            Instant instant) {
        return instant == null ? createProvider(model, providerName)
                : toProvider(nexusImpl.createProviderInstance(modelPackageUri, model, providerName, instant));
    }

    @Override
    public SensinactEMFProvider createProvider(Provider provider) {
        return createProvider(provider.eClass().getEPackage().getNsURI(), EMFUtil.getModelName(provider.eClass()),
                provider.getId());
    }

    @Override
    public SensinactServiceImpl getService(String modelPackageUri, String model, String providerName, String service) {
        checkValid();
        return getService(nexusImpl.getProvider(modelPackageUri, model, providerName), model, service);
    }

    @Override
    public SensinactServiceImpl getService(String providerName, String service) {
        checkValid();
        Provider provider = nexusImpl.getProvider(providerName);
        return getService(provider, nexusImpl.getProviderModel(providerName), service);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.twin.SensinactDigitalTwin#getService(java.lang.
     * String, java.lang.String, java.lang.String)
     */
    @Override
    public SensinactService getService(String model, String providerName, String service) {
        return getService(null, model, providerName, service);
    }

    private SensinactServiceImpl getService(Provider provider, String model, String serviceName) {
        if (provider == null) {
            return null;
        }
        EClass serviceType = provider.getServiceEClass(serviceName);
        if (serviceType == null) {
            return null;
        }
        final SensinactProviderImpl snProvider = toProvider(provider);
        return toService(provider, serviceName, serviceType, snProvider);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.twin.SensinactDigitalTwin#getResource(java.lang.
     * String, java.lang.String, java.lang.String, java.lang.String)
     */
    @Override
    public SensinactResource getResource(String model, String providerName, String service, String resource) {
        return getResource(null, model, providerName, service, resource);
    }

    @Override
    public SensinactResourceImpl getResource(String modelPackageUri, String model, String providerName, String service,
            String resource) {
        checkValid();
        return getResource(nexusImpl.getProvider(modelPackageUri, model, providerName), model, service, resource);
    }

    @Override
    public SensinactResourceImpl getResource(String providerName, String service, String resource) {
        checkValid();
        Provider provider = nexusImpl.getProvider(providerName);
        return getResource(provider, nexusImpl.getProviderModel(providerName), service, resource);
    }

    private SensinactResourceImpl getResource(Provider provider, String model, String serviceName, String resource) {
        if (provider == null) {
            return null;
        }
        final EClass serviceEClass = provider.getServiceEClass(serviceName);
        if (serviceEClass == null) {
            return null;
        }

        final ETypedElement rcFeature = Optional.ofNullable(serviceEClass.getEStructuralFeature(resource))
                .map(ETypedElement.class::cast)
                .or(() -> serviceEClass.getEOperations().stream()
                        .filter(o -> o.getEContainingClass().getEPackage() != EcorePackage.eINSTANCE)
                        .filter(o -> resource.equals(o.getName())).map(ETypedElement.class::cast).findFirst())
                .orElseGet(() -> null);
        if (rcFeature == null) {
            return null;
        }

        // Construct the resource
        final SensinactProviderImpl snProvider = toProvider(provider);
        final SensinactServiceImpl snService = toService(provider, serviceName, serviceEClass, snProvider);
        return toResource(snService, provider, serviceName, rcFeature);
    }

    public <T> TimedValue<T> getResourceValue(String modelPackageUri, String model, String providerName, String service,
            String resource, Class<T> type) {
        checkValid();
        return getResourceValue(nexusImpl.getProvider(modelPackageUri, model, providerName), service, resource, type);
    }

    public <T> TimedValue<T> getResourceValue(String providerName, String service, String resource, Class<T> type) {
        checkValid();
        return getResourceValue(nexusImpl.getProvider(providerName), service, resource, type);
    }

    private <T> TimedValue<T> getResourceValue(Provider provider, String serviceName, String resource, Class<T> type) {
        if (type == null) {
            throw new IllegalArgumentException("Resource type must not be null");
        }

        if (provider == null) {
            return null;
        }

        final Service svc = provider.getService(serviceName);
        if (svc == null) {
            return null;
        }

        final EStructuralFeature rcFeature = svc.eClass().getEStructuralFeature(resource);
        if (rcFeature == null) {
            return null;
        }

        // Get the resource metadata
        final Metadata metadata = svc.getMetadata().get(rcFeature);
        final Instant timestamp;
        if (metadata != null) {
            timestamp = metadata.getTimestamp();
        } else {
            timestamp = null;
        }

        // Check value type
        final Object rawValue = svc.eGet(rcFeature);
        if (rawValue == null) {
            return new DefaultTimedValue<T>(null, timestamp);
        } else if (!type.isAssignableFrom(rawValue.getClass())) {
            throw new IllegalArgumentException(
                    "Expected a " + type.getName() + " but resource is a " + rawValue.getClass().getName());
        } else {
            return new DefaultTimedValue<T>(type.cast(rawValue), timestamp);
        }
    }

    private SensinactProviderImpl toProvider(final Provider modelProvider) {
        return new SensinactProviderImpl(active, modelProvider, nexusImpl, pf);
    }

    private SensinactResourceImpl toResource(final SensinactServiceImpl parent, Provider provider, String serviceName,
            final ETypedElement rcFeature) {
        return new SensinactResourceImpl(active, parent, provider, serviceName, rcFeature,
                rcFeature.getEType().getInstanceClass(), nexusImpl, pf);
    }

    private SensinactServiceImpl toService(Provider provider, String serviceName, final EClass serviceEClass,
            final SensinactProviderImpl snProvider) {
        return new SensinactServiceImpl(active, snProvider, provider, serviceName, serviceEClass, nexusImpl, pf);
    }

    /**
     * Fills the fields of the given resource snapshot
     *
     * @param rcSnapshot Resource snapshot
     */
    private void fillInResource(final ResourceSnapshotImpl rcSnapshot) {
        // Add resource value
        if (rcSnapshot.getResourceType() == ResourceType.ACTION) {
            // Skip values for actions
            return;
        }

        // Get the resource metadata
        final ETypedElement rcFeature = rcSnapshot.getFeature();
        final Service svc = rcSnapshot.getService().getModelService();
        if (svc == null || !svc.eIsSet((EStructuralFeature) rcFeature)) {
            return;
        }

        final Metadata metadata = svc == null ? null : svc.getMetadata().get(rcFeature);
        final Instant timestamp;
        if (metadata != null) {
            timestamp = metadata.getTimestamp();
        } else {
            timestamp = null;
        }

        rcSnapshot.setValue(
                new DefaultTimedValue<Object>(svc == null ? null : svc.eGet((EStructuralFeature) rcFeature), timestamp));
    }

    @Override
    public List<ProviderSnapshot> filteredSnapshot(BiPredicate<ProviderSnapshot, GeoJsonObject> geoFilter,
            Predicate<ProviderSnapshot> providerFilter, Predicate<ServiceSnapshot> svcFilter,
            Predicate<ResourceSnapshot> rcFilter) {
        return filteredSnapshot(geoFilter, providerFilter, svcFilter, rcFilter, NO_SNAPSHOT_OPTIONS);
    }

    @Override
    public List<ProviderSnapshot> filteredSnapshot(BiPredicate<ProviderSnapshot, GeoJsonObject> geoFilter,
            Predicate<ProviderSnapshot> providerFilter, Predicate<ServiceSnapshot> svcFilter,
            Predicate<ResourceSnapshot> rcFilter, EnumSet<SnapshotOption> snapshotOptions) {
        return filteredSnapshot(geoFilter, providerFilter, svcFilter, rcFilter, snapshotOptions, null);
    }

    @Override
    public List<ProviderSnapshot> filteredSnapshot(BiPredicate<ProviderSnapshot, GeoJsonObject> geoFilter,
            Predicate<ProviderSnapshot> providerFilter, Predicate<ServiceSnapshot> svcFilter,
            Predicate<ResourceSnapshot> rcFilter, EnumSet<SnapshotOption> snapshotOptions,
            BiPredicate<String, String> modelFilter) {

        final Instant snapshotTime = Instant.now();

        Stream<Provider> providers = nexusImpl.getProviders().stream();
        if (modelFilter != null) {
            // The providers of the other models are dropped before their snapshot is built. The answer is kept by
            // model class, which many providers share, for the time of this snapshot
            final Map<EClass, Boolean> accepted = new IdentityHashMap<>();
            providers = providers.filter(p -> accepted.computeIfAbsent(p.eClass(),
                    c -> modelFilter.test(c.getEPackage().getNsURI(), EMFUtil.getModelName(c))));
        }

        // Filter providers with their API model
        Stream<ProviderSnapshotImpl> providersStream = providers
                .map(p -> new ProviderSnapshotImpl(p, snapshotTime));
        if (providerFilter != null) {
            providersStream = providersStream.filter(providerFilter);
        }

        // Filter providers by location (raw provider)
        if (geoFilter != null) {
            // Filter the provider location
            providersStream = providersStream
                    .filter(p -> geoFilter.test(p, p.getModelProvider().getAdmin().getLocation()));
        }

        // Filter providers according to their services. The links are resolved here, in the command, for the kept
        // providers only
        providersStream = providersStream.map(p -> {
            snapshotServicesAndResources(svcFilter, rcFilter, snapshotTime, p, false);
            p.resolveLinkedProviders(snapshotOptions);
            return p;
        });

        return providersStream.collect(Collectors.toList());
    }

    private void snapshotServicesAndResources(Predicate<ServiceSnapshot> svcFilter,
            Predicate<ResourceSnapshot> rcFilter, final Instant snapshotTime, ProviderSnapshotImpl p,
            boolean keepEmptyServices) {
        final Provider modelProvider = p.getModelProvider();
        nexusImpl.getServiceInstancesForProvider(modelProvider).entrySet().stream()
                .map(e -> new ServiceSnapshotImpl(p, e.getKey(), e.getValue(), snapshotTime))
                .filter(svcFilter != null ? svcFilter : x -> Boolean.TRUE)
                // Filter services according to their resources
                .map(s -> {
                    snapshotResources(rcFilter, snapshotTime, s);
                    return s;
                })
                .filter(s -> keepEmptyServices || !s.getResources().isEmpty())
                .forEach(p::add);
    }

    private void snapshotResources(Predicate<ResourceSnapshot> rcFilter, final Instant snapshotTime,
            ServiceSnapshotImpl s) {
        nexusImpl.getResourcesForService(s.getModelEClass())
                .map(f -> new ResourceSnapshotImpl(s, f, snapshotTime))
                .filter(rcFilter != null ? rcFilter : x -> Boolean.TRUE)
                .forEach(r -> {
                    fillInResource(r);
                    s.add(r);
                });
    }

    @Override
    public ProviderSnapshot snapshotProvider(String providerName) {
        return snapshotProvider(providerName, null, null, NO_SNAPSHOT_OPTIONS);
    }

    @Override
    public ProviderSnapshot snapshotProvider(String providerName, Predicate<ServiceSnapshot> serviceFilter,
            Predicate<ResourceSnapshot> resourceFilter) {
        return snapshotProvider(providerName, serviceFilter, resourceFilter, NO_SNAPSHOT_OPTIONS);
    }

    @Override
    public ProviderSnapshot snapshotProvider(String providerName, Predicate<ServiceSnapshot> serviceFilter,
            Predicate<ResourceSnapshot> resourceFilter, EnumSet<SnapshotOption> snapshotOptions) {
        final Instant snapshotTime = Instant.now();

        final Provider nexusProvider = nexusImpl.getProvider(providerName);
        if (nexusProvider == null) {
            // Provider not found
            return null;
        }

        final ProviderSnapshotImpl providerSnapshot = new ProviderSnapshotImpl(nexusProvider, snapshotTime);

        snapshotServicesAndResources(serviceFilter, resourceFilter, snapshotTime, providerSnapshot, true);
        providerSnapshot.resolveLinkedProviders(snapshotOptions);
        return providerSnapshot;
    }

    @Override
    public ServiceSnapshot snapshotService(String providerName, String serviceName) {
        return snapshotService(providerName, serviceName, null);
    }

    @Override
    public ServiceSnapshot snapshotService(String providerName, String serviceName,
            Predicate<ResourceSnapshot> resourceFilter) {
        final Instant snapshotTime = Instant.now();

        final Provider nexusProvider = nexusImpl.getProvider(providerName);
        if (nexusProvider == null) {
            // Provider not found
            return null;
        }

        Entry<EClass,Service> service = nexusImpl.getServiceInstancesForProvider(nexusProvider).get(serviceName);

        if (service == null) {
            // Service not found
            return null;
        }

        // Minimal snapshot of the provider owning the service
        final ProviderSnapshotImpl providerSnapshot = new ProviderSnapshotImpl(nexusProvider, snapshotTime);

        // Describe the service
        final ServiceSnapshotImpl svcSnapshot = new ServiceSnapshotImpl(providerSnapshot, serviceName,
                service, snapshotTime);
        providerSnapshot.add(svcSnapshot);

        // Get the resources
        snapshotResources(resourceFilter, snapshotTime, svcSnapshot);
        return svcSnapshot;
    }

    @Override
    public ResourceSnapshot snapshotResource(String providerName, String serviceName, String resourceName) {
        final Instant snapshotTime = Instant.now();

        final Provider nexusProvider = nexusImpl.getProvider(providerName);
        if (nexusProvider == null) {
            // Provider not found
            return null;
        }

        Entry<EClass, Service> service = nexusImpl.getServiceInstancesForProvider(nexusProvider).get(serviceName);

        if (service == null) {
            // Service not found
            return null;
        }

        // The EClass of the entry is the one of the stored service instance, which may be a sub
        // type of the declared service type. Resolving the resource from the declaration instead
        // hid every resource a sub type adds, and threw a NullPointerException for a service of a
        // DynamicProvider, which is no feature of the provider EClass.
        final Optional<ETypedElement> foundRc = nexusImpl.getResourcesForService(service.getKey())
                .filter(f -> f.getName().equals(resourceName)).findFirst();
        if (foundRc.isEmpty()) {
            // Resource not found
            return null;
        }

        // Minimal description of the provider owning the service
        final ProviderSnapshotImpl providerSnapshot = new ProviderSnapshotImpl(nexusProvider, snapshotTime);

        // Minimal description of the service owning the resource
        final ServiceSnapshotImpl svcSnapshot = new ServiceSnapshotImpl(providerSnapshot, serviceName,
                service, snapshotTime);
        providerSnapshot.add(svcSnapshot);

        // Describe the resource
        final ResourceSnapshotImpl rcSnapshot = new ResourceSnapshotImpl(svcSnapshot, foundRc.get(), snapshotTime);
        fillInResource(rcSnapshot);
        svcSnapshot.add(rcSnapshot);
        return rcSnapshot;
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.emf.twin.SensinactEMFDigitalTwin#getProviders(java
     * .lang.String)
     */
    @Override
    public List<? extends SensinactEMFProvider> getProviders(String model) {
        return getProviders(null, model);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.emf.twin.SensinactEMFDigitalTwin#getProvider(java.
     * lang.String, java.lang.String)
     */
    @Override
    public SensinactEMFProvider getProvider(String model, String providerName) {
        return getProvider(null, model, providerName);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.emf.twin.SensinactEMFDigitalTwin#createProvider(
     * java.lang.String, java.lang.String)
     */
    @Override
    public SensinactEMFProvider createProvider(String model, String providerName) {
        return createProvider(null, model, providerName);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * org.eclipse.sensinact.core.emf.twin.SensinactEMFDigitalTwin#createProvider(
     * java.lang.String, java.lang.String, java.time.Instant)
     */
    @Override
    public SensinactEMFProvider createProvider(String model, String providerName, Instant created) {
        return createProvider(null, model, providerName, created);
    }
}
