/*********************************************************************
* Copyright (c) 2025 Contributors to the Eclipse Foundation.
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
package org.eclipse.sensinact.northbound.session.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Tests the derivation of lifecycle topics from data topics
 */
public class SnapshotLifecycleTopicsTest {

    private static List<String> topics(String... dataTopics) {
        return List.copyOf(SensinactSessionSnapshotListener.lifecycleTopics(List.of(dataTopics)));
    }

    @Test
    void fullWildcard() {
        assertEquals(List.of("LIFECYCLE/*"), topics("DATA/*"));
        assertEquals(List.of("LIFECYCLE/*"), topics("DATA/m/p/s/r", "DATA/*"));
    }

    @Test
    void modelWildcard() {
        assertEquals(List.of("LIFECYCLE/m/*"), topics("DATA/m/*"));
    }

    @Test
    void providerWildcard() {
        assertEquals(List.of("LIFECYCLE/m/p", "LIFECYCLE/m/p/*"), topics("DATA/m/p/*"));
    }

    @Test
    void fullTopic() {
        assertEquals(List.of("LIFECYCLE/m/p", "LIFECYCLE/m/p/s", "LIFECYCLE/m/p/s/r"), topics("DATA/m/p/s/r"));
    }

    @Test
    void allPlus() {
        assertEquals(List.of("LIFECYCLE/+/+", "LIFECYCLE/+/+/+", "LIFECYCLE/+/+/+/+"), topics("DATA/+/+/+/+"));
    }

    @Test
    void mixedPlus() {
        assertEquals(List.of("LIFECYCLE/+/p", "LIFECYCLE/+/p/+", "LIFECYCLE/+/p/+/r"), topics("DATA/+/p/+/r"));
    }

    @Test
    void deduplicatesSharedProvider() {
        assertEquals(List.of("LIFECYCLE/m/p", "LIFECYCLE/m/p/s", "LIFECYCLE/m/p/s/r1", "LIFECYCLE/m/p/s/r2"),
                topics("DATA/m/p/s/r1", "DATA/m/p/s/r2"));
    }

    @Test
    void malformedTopicsAreSkipped() {
        assertTrue(topics("DATA", "DATA/m").isEmpty());
        assertEquals(List.of("LIFECYCLE/m/p", "LIFECYCLE/m/p/s", "LIFECYCLE/m/p/s/r"),
                topics("DATA/m", "DATA/m/p/s/r"));
    }

    @Test
    void namedProviderSubscriptionCoversProviderLifecycle() {
        SensinactSessionSnapshotListener listener = new SensinactSessionSnapshotListener("session", "sub",
                List.of("m/p/+/+"), null, null, u -> {}, () -> null);

        List<String> registered = listener.getRegisteredTopics();
        assertTrue(registered.contains("LIFECYCLE/m/p"), registered::toString);
        assertTrue(registered.contains("DATA/m/p/+/+"), registered::toString);
        assertTrue(registered.contains("METADATA/m/p/+/+") || registered.contains("META/m/p/+/+"),
                registered::toString);
    }
}
