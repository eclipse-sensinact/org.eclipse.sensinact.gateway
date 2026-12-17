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

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.ENamedElement;

/**
 * An unmodifiable map whose values are made when they are read, and kept: reading the same key twice gives the same
 * object. Reading only the keys, or stopping at the first entry, makes no value. The keys are in the order of the
 * iterator of names, which is made again by each question, as the model can change between two questions.
 * <p>
 * The map is not thread safe: the values made are kept in a plain {@link HashMap}, so a map is used by one thread, as
 * the twins are used by the thread of the gateway.
 *
 * @param <V> the type of the values
 */
final class LazyMap<V> extends AbstractMap<String, V> {

    private final Supplier<Iterator<String>> names;
    private final Function<String, V> factory;
    private final Map<String, V> made = new HashMap<>();

    /**
     * @param names   makes the iterator over the names of the entries, in order
     * @param factory makes the value of a name, <code>null</code> if there is none
     */
    LazyMap(Supplier<Iterator<String>> names, Function<String, V> factory) {
        this.names = names;
        this.factory = factory;
    }

    private V value(String name) {
        return made.computeIfAbsent(name, factory);
    }

    /** The names of the named elements, one at a time */
    static Iterator<String> namesOf(Iterator<? extends ENamedElement> elements) {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return elements.hasNext();
            }

            @Override
            public String next() {
                return elements.next().getName();
            }
        };
    }

    @Override
    public int size() {
        int size = 0;
        for (Iterator<String> keys = names.get(); keys.hasNext(); keys.next()) {
            size++;
        }
        return size;
    }

    @Override
    public boolean isEmpty() {
        return !names.get().hasNext();
    }

    @Override
    public boolean containsKey(Object key) {
        if (key instanceof String name) {
            for (Iterator<String> keys = names.get(); keys.hasNext();) {
                if (name.equals(keys.next())) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public V get(Object key) {
        return containsKey(key) ? value((String) key) : null;
    }

    @Override
    public Set<String> keySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<String> iterator() {
                final Iterator<String> keys = names.get();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return keys.hasNext();
                    }

                    @Override
                    public String next() {
                        return keys.next();
                    }
                };
            }

            @Override
            public int size() {
                return LazyMap.this.size();
            }

            @Override
            public boolean contains(Object o) {
                return containsKey(o);
            }
        };
    }

    @Override
    public Set<Entry<String, V>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<String, V>> iterator() {
                Iterator<String> keys = names.get();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return keys.hasNext();
                    }

                    @Override
                    public Entry<String, V> next() {
                        return new LazyEntry(keys.next());
                    }
                };
            }

            @Override
            public int size() {
                return LazyMap.this.size();
            }
        };
    }

    /** An entry that makes its value when it is read */
    private final class LazyEntry implements Entry<String, V> {

        private final String key;

        LazyEntry(String key) {
            this.key = key;
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public V getValue() {
            return value(key);
        }

        @Override
        public V setValue(V value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Entry<?, ?> other && key.equals(other.getKey())
                    && Objects.equals(getValue(), other.getValue());
        }

        @Override
        public int hashCode() {
            return key.hashCode() ^ Objects.hashCode(getValue());
        }

        @Override
        public String toString() {
            return key + "=" + getValue();
        }
    }
}
