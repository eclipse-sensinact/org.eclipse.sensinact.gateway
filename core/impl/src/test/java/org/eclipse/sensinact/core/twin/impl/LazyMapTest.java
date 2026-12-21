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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LazyMapTest {

    private List<String> names;
    private AtomicInteger made;
    private LazyMap<Object> map;

    @BeforeEach
    void setup() {
        names = new ArrayList<>(List.of("b", "a", "c"));
        made = new AtomicInteger();
        map = new LazyMap<>(() -> names.iterator(), name -> {
            if (name.equals("missing")) {
                return null;
            }
            made.incrementAndGet();
            return new Object();
        });
    }

    @Test
    void testKeysKeepTheOrderOfTheNames() {
        assertEquals(List.of("b", "a", "c"), new ArrayList<>(map.keySet()));
    }

    @Test
    void testKeysOnlyMakesNoValue() {
        map.keySet().forEach(k -> {
        });
        assertEquals(3, map.size());
        assertFalse(map.isEmpty());
        assertTrue(map.containsKey("a"));
        assertTrue(map.keySet().contains("c"));
        assertEquals(0, made.get());
    }

    @Test
    void testStoppingAtTheFirstEntryMakesOneValue() {
        Iterator<Map.Entry<String, Object>> it = map.entrySet().iterator();
        Map.Entry<String, Object> first = it.next();
        assertEquals("b", first.getKey());
        assertEquals(0, made.get());
        first.getValue();
        assertEquals(1, made.get());
    }

    @Test
    void testAValueIsMadeOnceAndKept() {
        Object first = map.get("a");
        assertSame(first, map.get("a"));
        assertSame(first, map.get("a"));
        assertEquals(1, made.get());
        map.entrySet().forEach(e -> e.getValue());
        assertSame(first, map.get("a"));
        assertEquals(3, made.get());
    }

    @Test
    void testUnknownKeys() {
        assertNull(map.get("z"));
        assertNull(map.get(5));
        assertNull(map.get(null));
        assertFalse(map.containsKey("z"));
        assertFalse(map.containsKey(null));
        assertEquals(0, made.get());
    }

    @Test
    void testNameWithNoValue() {
        names.add("missing");
        assertTrue(map.containsKey("missing"));
        assertNull(map.get("missing"));
    }

    @Test
    void testEmpty() {
        names.clear();
        assertTrue(map.isEmpty());
        assertEquals(0, map.size());
        assertTrue(map.entrySet().isEmpty());
        assertEquals(Map.of(), map);
    }

    @Test
    void testSeesTheNamesAsTheyAreWhenAsked() {
        assertEquals(3, map.size());
        names.add("d");
        assertEquals(4, map.size());
        assertTrue(map.containsKey("d"));
        names.remove("a");
        assertFalse(map.containsKey("a"));
        assertEquals(List.of("b", "c", "d"), new ArrayList<>(map.keySet()));
    }

    @Test
    void testEqualsAnOrdinaryMapOfTheSameEntries() {
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach(copy::put);
        assertEquals(copy, map);
        assertEquals(map, copy);
        assertEquals(copy.hashCode(), map.hashCode());
        assertEquals(Set.of("a", "b", "c"), map.keySet());
    }

    @Test
    void testValuesInTheOrderOfTheNames() {
        Object b = map.get("b");
        Object a = map.get("a");
        Object c = map.get("c");
        assertEquals(List.of(b, a, c), new ArrayList<>(map.values()));
    }

    @Test
    void testIsNotModifiable() {
        assertThrows(UnsupportedOperationException.class, () -> map.put("x", new Object()));
        assertThrows(UnsupportedOperationException.class, () -> map.remove("a"));
        assertThrows(UnsupportedOperationException.class, () -> map.clear());
        assertThrows(UnsupportedOperationException.class, () -> map.entrySet().iterator().next().setValue(null));
        Iterator<String> keys = map.keySet().iterator();
        keys.next();
        assertThrows(UnsupportedOperationException.class, keys::remove);
        assertEquals(3, map.size());
    }
}
