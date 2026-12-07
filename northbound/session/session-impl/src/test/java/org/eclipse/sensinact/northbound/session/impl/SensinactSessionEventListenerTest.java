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
package org.eclipse.sensinact.northbound.session.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.sensinact.core.authorization.Authorizer;
import org.eclipse.sensinact.core.authorization.PermissionLevel;
import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;

/**
 * Tests that a listener whose filters were merged to work around the Aries
 * wildcard bug still only receives the events it asked for
 */
public class SensinactSessionEventListenerTest {

    private static final Authorizer ALLOW_ALL = new Authorizer() {
        @Override
        public boolean hasProviderPermission(PermissionLevel level, String modelPackageUri, String model,
                String provider) {
            return true;
        }

        @Override
        public boolean hasServicePermission(PermissionLevel level, String modelPackageUri, String model,
                String provider, String service) {
            return true;
        }

        @Override
        public boolean hasResourcePermission(PermissionLevel level, String modelPackageUri, String model,
                String provider, String service, String resource) {
            return true;
        }
    };

    private static BundleContext context() {
        // registerService returns null: the registration is not needed here
        return (BundleContext) Proxy.newProxyInstance(BundleContext.class.getClassLoader(),
                new Class<?>[] { BundleContext.class }, (p, m, a) -> null);
    }

    private static ResourceDataNotification data(String resource) {
        return new ResourceDataNotification("uri", "model", "p", "s", resource, null, null, null, null, null);
    }

    @Test
    void mergedFiltersStillFilterPrecisely() {
        List<String> received = new ArrayList<>();
        SensinactSessionEventListener listener = new SensinactSessionEventListener("session", "sub",
                List.of("+/p/s/r1", "+/p/s/r2"), false, ALLOW_ALL, null,
                (topic, n) -> received.add(topic), null, null);
        listener.register(context());

        listener.notify("DATA/m/p/s/r1", data("r1"));
        listener.notify("DATA/m/p/s/r2", data("r2"));
        listener.notify("DATA/m/p/s/r3", data("r3"));

        assertEquals(List.of("DATA/m/p/s/r1", "DATA/m/p/s/r2"), received);
    }
}
