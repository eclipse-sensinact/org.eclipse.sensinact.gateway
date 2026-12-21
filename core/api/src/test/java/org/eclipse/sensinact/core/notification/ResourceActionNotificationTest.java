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

import java.time.Instant;

import org.junit.jupiter.api.Test;

public class ResourceActionNotificationTest {

    private static final String MODEL = "m.o del";
    private static final String PROVIDER = "pro$vider";
    private static final String SERVICE = "se~rvice";
    private static final String RESOURCE = "a.b𐍈";

    @Test
    void testActionTopicIsEscapedOnce() {
        final Instant now = Instant.now();
        final String action = new ResourceActionNotification(null, MODEL, PROVIDER, SERVICE, RESOURCE, now)
                .getTopic();
        final String data = new ResourceDataNotification(null, MODEL, PROVIDER, SERVICE, RESOURCE, null, null, now,
                null, null)
                .getTopic();

        assertEquals(data.replaceFirst("^DATA/", "ACTION/"), action);
        assertEquals("ACTION/m$002eo$0020del/pro$0024vider/se$007ervice/a$002eb𐍈", action);
        assertEquals("ACTION/" + MODEL + "/" + PROVIDER + "/" + SERVICE + "/" + RESOURCE,
                TopicUtils.unescapeTopic(action));
    }

    @Test
    void testSimpleResourceName() {
        assertEquals("ACTION/m/p/s/a$002eb",
                new ResourceActionNotification(null, "m", "p", "s", "a.b", Instant.now()).getTopic());
    }
}
