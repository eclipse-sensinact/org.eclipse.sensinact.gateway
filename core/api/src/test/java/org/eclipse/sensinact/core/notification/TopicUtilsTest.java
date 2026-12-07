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
package org.eclipse.sensinact.core.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

public class TopicUtilsTest {

    @Test
    void testEscapeTopic() {
        // Test that normal topics are not changed
        String topic = "a/b/c";
        assertEquals(topic, TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopic(topic));

        // Test '-' (not escaped) and wildcard characters (escaped)
        topic = "a/b-c/d+e/f*g";
        assertEquals("a/b-c/d$002be/f$002ag", TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopic(TopicUtils.escapeTopic(topic)));

        // Test that topics with special characters are escaped
        topic = "a/$b/c/d~e";
        assertEquals("a/$0024b/c/d$007ee", TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopic(TopicUtils.escapeTopic(topic)));

        // Test topics with UTF-32 characters
        topic = "a/𐍈/c";
        assertEquals("a/𐍈/c", TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopic(TopicUtils.escapeTopic(topic)));
        topic = "a/🙂/c";
        assertEquals("a/$d83d$de42/c", TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topic)));

        // Test URL encoding
        topic = "http://example.com/resource";
        assertEquals("http$003a//example$002ecom/resource", TopicUtils.escapeTopic(topic));
        assertEquals(topic, TopicUtils.unescapeTopic(TopicUtils.escapeTopic(topic)));
    }

    @Test
    void testEscapeTopicFilter() {
        // Test that normal topics are not changed
        String topicFilter = "a/b/c";
        assertEquals(topicFilter, TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(topicFilter));

        // Test '-' and wildcard characters
        topicFilter = "a/b-c/+/*";
        assertEquals(topicFilter, TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));

        // ... even if the topic is invalid
        topicFilter = "a/b-c/d+e/f*g";
        assertEquals(topicFilter, TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));

        // Test that topics with special characters are escaped
        topicFilter = "a/$b/c/d~e";
        assertEquals("a/$0024b/c/d$007ee", TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));

        // Test topics with UTF-32 characters
        topicFilter = "a/𐍈/c";
        assertEquals("a/𐍈/c", TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));

        topicFilter = "a/🙂/c";
        assertEquals("a/$d83d$de42/c", TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));

        // Test URL encoding
        topicFilter = "http://example.com/resource";
        assertEquals("http$003a//example$002ecom/resource", TopicUtils.escapeTopicFilter(topicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(TopicUtils.escapeTopicFilter(topicFilter)));
    }

    @Test
    void testNestedEscapeTopic() {
        String topic = "a/𐍈/🙂/+/c";
        String escapedTopic = TopicUtils.escapeTopic(topic);
        assertEquals("a/𐍈/$d83d$de42/$002b/c", escapedTopic);
        String nestedEscapedTopic = TopicUtils.escapeTopic(escapedTopic);
        assertEquals("a/𐍈/$0024d83d$0024de42/$0024002b/c", nestedEscapedTopic);
        assertEquals(escapedTopic, TopicUtils.unescapeTopic(nestedEscapedTopic));
        assertEquals(topic, TopicUtils.unescapeTopic(escapedTopic));
    }

    @Test
    void testNestedEscapeTopicFilter() {
        String topicFilter = "a/𐍈/🙂/+/c";
        String escapedTopicFilter = TopicUtils.escapeTopicFilter(topicFilter);
        assertEquals("a/𐍈/$d83d$de42/+/c", escapedTopicFilter);
        String nestedEscapedTopicFilter = TopicUtils.escapeTopicFilter(escapedTopicFilter);
        assertEquals("a/𐍈/$0024d83d$0024de42/+/c", nestedEscapedTopicFilter);
        assertEquals(escapedTopicFilter, TopicUtils.unescapeTopicFilter(nestedEscapedTopicFilter));
        assertEquals(topicFilter, TopicUtils.unescapeTopicFilter(escapedTopicFilter));
    }

    @Test
    @SuppressWarnings("deprecation")
    void mergeLifecycleFilters() {
        assertEquals(List.of("LIFECYCLE/model/*"), TopicUtils.mergeSharedWildcardPrefixes(
                List.of("LIFECYCLE/model/+", "LIFECYCLE/model/+/service", "LIFECYCLE/model/+/service/resource")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void mergeMixedWildcards() {
        assertEquals(List.of("DATA/m/*"),
                TopicUtils.mergeSharedWildcardPrefixes(List.of("DATA/m/*", "DATA/m/+/s", "DATA/m/+/s/r")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void distinctPrefixesUnchanged() {
        List<String> in = List.of("DATA/a/+/s", "DATA/b/+/s", "DATA/c/*");
        assertEquals(in, TopicUtils.mergeSharedWildcardPrefixes(in));
    }

    @Test
    @SuppressWarnings("deprecation")
    void exactTopicsUnchanged() {
        List<String> in = List.of("DATA/a/p/s/r", "DATA/a/p/s/r2", "LIFECYCLE/a/p");
        assertEquals(in, TopicUtils.mergeSharedWildcardPrefixes(in));
        // An exact topic does not share a prefix with a wildcard filter
        assertEquals(List.of("DATA/a/p", "DATA/a/+/s"),
                TopicUtils.mergeSharedWildcardPrefixes(List.of("DATA/a/p", "DATA/a/+/s")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void emptyPrefixMergedToMatchAll() {
        assertEquals(List.of("*"), TopicUtils.mergeSharedWildcardPrefixes(List.of("+/p/s/r", "+/p/s", "DATA/x")));
        assertEquals(List.of("*"), TopicUtils.mergeSharedWildcardPrefixes(List.of("DATA/x", "*")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void deduplicationOrderAndNulls() {
        assertEquals(List.of("B/+/x", "A/*", "C"), TopicUtils.mergeSharedWildcardPrefixes(
                java.util.Arrays.asList("B/+/x", null, "A/+", "C", "A/+/y", "B/+/x", "C")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void matchesAnyFilterSemantics() {
        assertTrue(TopicUtils.matchesAnyFilter(List.of("a/b/c"), "a/b/c"));
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/b/c"), "a/b/d"));
        // Multi-level wildcard needs one or more trailing segments
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/*"), "a"));
        assertTrue(TopicUtils.matchesAnyFilter(List.of("a/*"), "a/b"));
        assertTrue(TopicUtils.matchesAnyFilter(List.of("a/*"), "a/b/c"));
        // Single-level wildcard matches exactly one segment
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/+/c"), "a/c"));
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/+/c"), "a/x/y/c"));
        assertTrue(TopicUtils.matchesAnyFilter(List.of("a/+/c"), "a/x/c"));
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/+"), "a"));
        assertFalse(TopicUtils.matchesAnyFilter(List.of("a/+"), "a/b/c"));
        assertTrue(TopicUtils.matchesAnyFilter(List.of("+/p/s/r"), "m/p/s/r"));
        // Lone wildcard matches everything, any matching filter is enough
        assertTrue(TopicUtils.matchesAnyFilter(List.of("*"), "x/y"));
        assertTrue(TopicUtils.matchesAnyFilter(List.of("x/y", "a/*"), "a/b"));
        assertFalse(TopicUtils.matchesAnyFilter(List.of(), "a"));
    }
}
