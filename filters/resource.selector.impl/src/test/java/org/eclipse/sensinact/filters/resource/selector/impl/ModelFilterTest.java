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
package org.eclipse.sensinact.filters.resource.selector.impl;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.BiPredicate;

import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.filters.resource.selector.api.ResourceSelector;
import org.eclipse.sensinact.filters.resource.selector.api.ResourceSelector.ProviderSelection;
import org.eclipse.sensinact.filters.resource.selector.api.Selection;
import org.eclipse.sensinact.filters.resource.selector.api.Selection.MatchType;
import org.junit.jupiter.api.Test;

/**
 * The model filter of a criterion is a necessary condition of its provider filter, which lets a snapshot skip the
 * providers of other models
 */
public class ModelFilterTest {

    private static final String URI = "https://example.org/model";

    private static ProviderSelection selection(Selection modelUri, Selection model, Selection provider) {
        return new ProviderSelection(modelUri, model, provider, null, null);
    }

    private static ICriterion criterion(ProviderSelection... selections) {
        return new ResourceSelectorCriterion(new ResourceSelector(List.of(selections), null), () -> null);
    }

    @Test
    void noProviderSelectionDoesNotRestrictTheModel() {
        assertNull(criterion().getModelFilter());
    }

    @Test
    void exactModel() {
        BiPredicate<String, String> filter = criterion(selection(null, new Selection("stop"), null)).getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertTrue(filter.test("anything", "stop"));
        assertFalse(filter.test(URI, "vehicle"));
    }

    @Test
    void modelAndUriMustBothMatch() {
        BiPredicate<String, String> filter = criterion(selection(new Selection(URI), new Selection("stop"), null))
                .getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertFalse(filter.test("other", "stop"));
        assertFalse(filter.test(URI, "vehicle"));
    }

    @Test
    void uriAlone() {
        BiPredicate<String, String> filter = criterion(selection(new Selection(URI), null, null)).getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "whatever"));
        assertFalse(filter.test("other", "whatever"));
    }

    @Test
    void regexModel() {
        BiPredicate<String, String> filter = criterion(selection(null, new Selection("st.*", MatchType.REGEX, false), null))
                .getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertTrue(filter.test(URI, "station"));
        assertFalse(filter.test(URI, "vehicle"));
    }

    @Test
    void providerNameAloneDoesNotRestrictTheModel() {
        assertNull(criterion(selection(null, null, new Selection("p1"))).getModelFilter());
    }

    @Test
    void selectionsAreOred() {
        BiPredicate<String, String> filter = criterion(selection(null, new Selection("stop"), null),
                selection(null, new Selection("vehicle"), new Selection("v1"))).getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertTrue(filter.test(URI, "vehicle"));
        assertFalse(filter.test(URI, "line"));
    }

    @Test
    void oneUnrestrictedSelectionTakesAnyModel() {
        assertNull(criterion(selection(null, new Selection("stop"), null),
                selection(null, null, new Selection("p1"))).getModelFilter());
    }

    @Test
    void andOfCriteria() {
        ICriterion stops = criterion(selection(null, new Selection("stop"), null));
        ICriterion any = criterion(selection(null, null, new Selection("p1")));
        // A criterion with no model restriction leaves the other one as it is
        BiPredicate<String, String> filter = stops.and(any).getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertFalse(filter.test(URI, "vehicle"));
        // Two restrictions must both hold
        BiPredicate<String, String> both = stops.and(criterion(selection(null, new Selection("vehicle"), null)))
                .getModelFilter();
        assertFalse(both.test(URI, "stop"));
        assertFalse(both.test(URI, "vehicle"));
    }

    @Test
    void orOfCriteria() {
        ICriterion stops = criterion(selection(null, new Selection("stop"), null));
        ICriterion vehicles = criterion(selection(null, new Selection("vehicle"), null));
        BiPredicate<String, String> filter = stops.or(vehicles).getModelFilter();
        assertNotNull(filter);
        assertTrue(filter.test(URI, "stop"));
        assertTrue(filter.test(URI, "vehicle"));
        assertFalse(filter.test(URI, "line"));
        // One side that takes any model does too
        assertNull(stops.or(criterion(selection(null, null, new Selection("p1")))).getModelFilter());
    }

    @Test
    void negationDoesNotRestrictTheModel() {
        assertNull(criterion(selection(null, new Selection("stop"), null)).negate().getModelFilter());
    }
}
