/*********************************************************************
* Copyright (c) 2024 Contributors to the Eclipse Foundation.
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
package org.eclipse.sensinact.filters.resource.selector.impl;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.eclipse.sensinact.core.notification.TopicUtils;
import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceValueFilter;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.filters.location.api.LocationMatchFactory;
import org.eclipse.sensinact.filters.resource.selector.api.ResourceSelector;
import org.eclipse.sensinact.filters.resource.selector.api.Selection;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ResourceSelectorCriterion implements ICriterion {

    private static final Logger LOG = LoggerFactory.getLogger(ResourceSelectorCriterion.class);

    static final Predicate<?> ALWAYS = x -> Boolean.TRUE;
    static final Predicate<?> NEVER = x -> Boolean.FALSE;
    static final BiPredicate<?,?> BI_ALWAYS = (x,y) -> Boolean.TRUE;

    private final ResourceSelector rs;

    private final Supplier<LocationMatchFactory> getCurrentMatchFactory;

    private final List<ProviderSelectionCriterion> providerSelections;

    private final List<ResourceSelectionCriterion> additionalResources;

    private final Predicate<ProviderSnapshot> providerFilter;
    private final Predicate<ServiceSnapshot> serviceFilter;
    private final Predicate<ResourceSnapshot> resourceFilter;

    private final ResourceValueFilter valueFilter;

    private final ReadWriteLock rwLock = new ReentrantReadWriteLock();

    /**
     * Guarded by {@link #rwLock}
     */
    private LocationMatchFactory locationMatchFactory;
    /**
     * Guarded by {@link #rwLock}
     */
    private BiPredicate<ProviderSnapshot, GeoJsonObject> locationFilter;

    public ResourceSelectorCriterion(ResourceSelector rs, Supplier<LocationMatchFactory> lmfSupplier) {
        this.rs = rs;
        this.getCurrentMatchFactory = lmfSupplier;

        this.providerSelections = rs.providers().stream().map(ProviderSelectionCriterion::new).toList();
        this.additionalResources = rs.resources().stream().map(ResourceSelectionCriterion::new).toList();

        this.providerFilter = providerSelections.stream()
                .map(ProviderSelectionCriterion::providerFilter)
                .reduce(ResourceSelectorCriterion::combineFilters)
                .orElse(null);

        Stream<Predicate<ServiceSnapshot>> services = Stream.concat(
                providerSelections.stream().map(ProviderSelectionCriterion::serviceFilter),
                additionalResources.stream().map(ResourceSelectionCriterion::serviceFilter));

        this.serviceFilter = services
                .reduce(ResourceSelectorCriterion::combineFilters)
                .orElse(null);

        Stream<Predicate<ResourceSnapshot>> resources = Stream.concat(
                providerSelections.stream().map(ProviderSelectionCriterion::resourceFilter),
                additionalResources.stream().map(ResourceSelectionCriterion::resourceFilter));

        this.resourceFilter = resources
                .reduce(ResourceSelectorCriterion::combineFilters)
                .orElse(null);

        this.valueFilter = (p, rl) -> providerSelections.stream()
                .anyMatch(ps -> ps.resourceValueFilter().test(p, rl));
    }

    static <T> Predicate<T> fromSelection(Function<T,String> nameExtractor, Selection s) {
        if(s == null) return always();
        Predicate<String> test = s.asPredicate();
        return t -> test.test(nameExtractor.apply(t));
    }

    static <T> Predicate<T> combineFilters(Predicate<T> a, Predicate<T> b) {
        return a == ALWAYS ? a : b == ALWAYS ? b : a.or(b);
    }

    static <T,U> BiPredicate<T,U> combineFilters(BiPredicate<T,U> a, BiPredicate<T,U> b) {
        return a == BI_ALWAYS ? a : b == BI_ALWAYS ? b : a.or(b);
    }

    @SuppressWarnings("unchecked")
    static <T> Predicate<T> always() {
        return (Predicate<T>) ALWAYS;
    }

    @SuppressWarnings("unchecked")
    static <T> Predicate<T> never() {
        return (Predicate<T>) NEVER;
    }

    @SuppressWarnings("unchecked")
    static <T,U> BiPredicate<T, U> biAlways() {
        return (BiPredicate<T, U>) BI_ALWAYS;
    }

    @Override
    public BiPredicate<ProviderSnapshot, GeoJsonObject> getLocationFilter() {
        // No need to lock if no location filtering applies
        if(providerSelections.stream()
                .noneMatch(ProviderSelectionCriterion::hasLocationRestriction)) {
            return null;
        }
        // Check for cached filter
        Lock read = rwLock.readLock();
        read.lock();
        LocationMatchFactory lmf;
        BiPredicate<ProviderSnapshot, GeoJsonObject> filter = null;
        try {
            lmf = getCurrentMatchFactory.get();
            if(locationMatchFactory == lmf) {
                filter = locationFilter;
            }
        } finally {
            read.unlock();
        }
        // If we find it return it
        if(filter != null) {
            return filter == BI_ALWAYS ? null : filter;
        }

        // Now make it outside the lock
        filter = providerSelections.stream()
                .map(psc -> psc.locationFilter(lmf))
                .reduce(ResourceSelectorCriterion::combineFilters)
                .orElse(biAlways());
        // Check the race and set the cache
        Lock write = rwLock.writeLock();
        try {
            write.lock();
            // Check again as someone may have beaten us to it
            LocationMatchFactory lmf2 = getCurrentMatchFactory.get();
            if(lmf != lmf2) {
                // Uh oh, it changed underneath us
                filter = null;
            } else if (locationMatchFactory == lmf) {
                // Someone else won, use theirs
                filter = locationFilter;
            } else {
                // We won, set the cache
                locationMatchFactory = lmf;
                locationFilter = filter;
            }
        } finally {
            write.unlock();
        }
        if(filter == null) {
            // Try again
            return getLocationFilter();
        }
        return filter == BI_ALWAYS ? null : filter;
    }

    @Override
    public BiPredicate<String, String> getModelFilter() {
        BiPredicate<String, String> filter = null;
        for (ProviderSelectionCriterion selection : providerSelections) {
            BiPredicate<String, String> next = selection.modelFilter();
            if (next == null) {
                // This selection takes any model, and so does the criterion
                return null;
            }
            filter = filter == null ? next : filter.or(next);
        }
        return filter;
    }

    @Override
    public Predicate<ProviderSnapshot> getProviderFilter() {
        return providerFilter == ALWAYS ? null : providerFilter;
    }

    @Override
    public Predicate<ServiceSnapshot> getServiceFilter() {
        return serviceFilter == ALWAYS ? null : serviceFilter;
    }

    @Override
    public Predicate<ResourceSnapshot> getResourceFilter() {
        return resourceFilter == ALWAYS ? null : resourceFilter;
    }

    @Override
    public ResourceValueFilter getResourceValueFilter() {
        return valueFilter;
    }

    @Override
    public ICriterion negate() {

        // We used to override this, but I'm not convinced that it is worth
        // optimising further. It can be reinstated if that turns out to be
        // incorrect

        return ICriterion.super.negate();
    }

    @Override
    public List<String> dataTopics() {
        // Keeps insertion order so that the result is stable
        Set<String> found = new LinkedHashSet<>();
        if(providerSelections.isEmpty()) {
            // Resource selections without a provider selection apply to every provider
            addResourceTopics(found, "+", "+", additionalResources);
        }
        for(ProviderSelectionCriterion ps : providerSelections) {
            CharSequence model = topicPart(ps.exactModel());
            CharSequence provider = topicPart(ps.exactProvider());
            addResourceTopics(found, model, provider,
                    Stream.concat(ps.getResources().stream(), additionalResources.stream()).toList());
        }

        if(found.contains(ALL_RESOURCES)) {
            // One unconstrained selection covers everything else
            return List.of("DATA/" + ALL_RESOURCES);
        }
        return found.stream().map("DATA/"::concat).toList();
    }

    private static final String ALL_RESOURCES = "+/+/+/+";

    private static void addResourceTopics(Set<String> found, CharSequence model, CharSequence provider,
            List<ResourceSelectionCriterion> resources) {
        if(resources.isEmpty()) {
            // Without resource selections the provider is still selected as a whole
            found.add(String.format("%s/%s/+/+", model, provider));
            return;
        }
        for(ResourceSelectionCriterion rsc : resources) {
            found.add(String.format("%s/%s/%s/%s", model, provider,
                    topicPart(rsc.exactService()), topicPart(rsc.exactResource())));
        }
    }

    /**
     * @return the escaped topic segment, or a single level wildcard if the name is not exact
     */
    private static CharSequence topicPart(String exactName) {
        return exactName == null ? "+" : TopicUtils.escapeTopicPart(exactName, false);
    }

    @Override
    public Predicate<ResourceDataNotification> dataEventFilter() {
        // TODO Auto-generated method stub
        return ICriterion.super.dataEventFilter();
    }
}
