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
package org.eclipse.sensinact.core.model.nexus.emf;

import java.util.List;
import java.util.function.Function;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.ETypedElement;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil;

/**
 * Values derived from an {@link EClass} that are costly to compute and read for every provider and service of a
 * snapshot: the name of a model and the resources of a service.
 * <p>
 * The values are kept in an adapter of the class, so they live and die with it. The adapter sees every change of the
 * class and of what it contains (features, operations, annotations and the metadata they hold) and drops the values.
 * The resources also depend on the super types, which do not notify their sub classes: they are checked against the
 * lists that EMF itself keeps per class and resets when a super type changes.
 */
final class EClassCache extends EContentAdapter {

    private record Resources(int version, Object attributes, Object operations, Object references,
            List<ETypedElement> resources) {
    }

    private record Name(int version, String name) {
    }

    private volatile int version;
    private volatile Resources resources;
    private volatile Name name;

    // The target of a content adapter is whatever it was last attached to, so the class is kept here
    private final EClass eClass;

    private EClassCache(EClass eClass) {
        this.eClass = eClass;
    }

    static EClassCache of(EClass eClass) {
        EClassCache cache = (EClassCache) EcoreUtil.getExistingAdapter(eClass, EClassCache.class);
        if (cache == null) {
            synchronized (eClass) {
                cache = (EClassCache) EcoreUtil.getExistingAdapter(eClass, EClassCache.class);
                if (cache == null) {
                    cache = new EClassCache(eClass);
                    eClass.eAdapters().add(cache);
                }
            }
        }
        return cache;
    }

    @Override
    public boolean isAdapterForType(Object type) {
        return type == EClassCache.class;
    }

    @Override
    public void notifyChanged(Notification notification) {
        super.notifyChanged(notification);
        switch (notification.getEventType()) {
        case Notification.REMOVING_ADAPTER:
        case Notification.RESOLVE:
            break;
        default:
            version++;
        }
    }

    /**
     * @return the cached name, or the result of the computation, which is then cached
     */
    String getName(Function<EClass, String> compute) {
        final int current = version;
        final Name cached = name;
        if (cached != null && cached.version == current) {
            return cached.name;
        }
        final String computed = compute.apply(eClass);
        name = new Name(current, computed);
        return computed;
    }

    /**
     * @return the cached resources, or the result of the computation, which is then cached
     */
    List<ETypedElement> getResources(Function<EClass, List<ETypedElement>> compute) {
        final int current = version;
        final Object attributes = eClass.getEAllAttributes();
        final Object operations = eClass.getEAllOperations();
        final Object references = eClass.getEAllReferences();
        final Resources cached = resources;
        if (cached != null && cached.version == current && cached.attributes == attributes
                && cached.operations == operations && cached.references == references) {
            return cached.resources;
        }
        final List<ETypedElement> computed = List.copyOf(compute.apply(eClass));
        resources = new Resources(current, attributes, operations, references, computed);
        return computed;
    }
}
