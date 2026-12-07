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

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.sensinact.core.authorization.Authorizer;
import org.eclipse.sensinact.core.authorization.PermissionLevel;
import org.eclipse.sensinact.core.notification.LifecycleNotification;
import org.eclipse.sensinact.core.notification.LifecycleNotification.Status;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableProviderSnapshot;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableServiceSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.util.promise.Promise;
import org.osgi.util.promise.PromiseFactory;

/**
 * Tests the service lifecycle handling of the snapshot listener
 */
public class SensinactSessionSnapshotListenerTest {

    private static final String MODEL_URI = "test/model/uri";
    private static final String MODEL = "model";
    private static final String PROVIDER = "provider";
    private static final String SERVICE = "service";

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

    private final AtomicInteger updates = new AtomicInteger();
    private volatile List<ProviderSnapshot> current;
    private SensinactSessionSnapshotListener listener;

    @BeforeEach
    void setUp() {
        updates.set(0);
        listener = new SensinactSessionSnapshotListener("session", "subscription",
                List.of(MODEL + "/" + PROVIDER + "/" + SERVICE + "/resource"), ALLOW_ALL, null,
                u -> {}, () -> {
                    updates.incrementAndGet();
                    return resolved(current);
                });
    }

    private static Promise<List<ProviderSnapshot>> resolved(List<ProviderSnapshot> snapshots) {
        return new PromiseFactory(null).resolved(snapshots);
    }

    private static ProviderSnapshot provider(boolean withService) {
        return new ImmutableProviderSnapshot(MODEL_URI, MODEL, PROVIDER, Instant.now(),
                withService ? List.of(new ImmutableServiceSnapshot(null, SERVICE, List.of())) : List.of(),
                List.of());
    }

    private static LifecycleNotification service(Status status) {
        return new LifecycleNotification(MODEL_URI, MODEL, PROVIDER, SERVICE, null, status, null, null);
    }

    /**
     * Brings the listener to a state where it holds a snapshot of the provider
     */
    private void initialSnapshot(boolean withService) {
        current = List.of(provider(withService));
        listener.notifyLifecycle("LIFECYCLE/" + MODEL + "/" + PROVIDER,
                new LifecycleNotification(MODEL_URI, MODEL, PROVIDER, null, null, Status.PROVIDER_CREATED, null,
                        null));
        assertEquals(1, updates.get());
    }

    @Test
    void serviceCreatedAbsentFromSnapshotTriggersUpdate() {
        initialSnapshot(false);

        listener.notifyLifecycle("LIFECYCLE/" + MODEL + "/" + PROVIDER + "/" + SERVICE,
                service(Status.SERVICE_CREATED));

        assertEquals(2, updates.get());
    }

    @Test
    void serviceCreatedPresentInSnapshotIsUpToDate() {
        initialSnapshot(true);

        listener.notifyLifecycle("LIFECYCLE/" + MODEL + "/" + PROVIDER + "/" + SERVICE,
                service(Status.SERVICE_CREATED));

        assertEquals(1, updates.get());
    }

    @Test
    void serviceDeletedPresentInSnapshotTriggersUpdate() {
        initialSnapshot(true);

        listener.notifyLifecycle("LIFECYCLE/" + MODEL + "/" + PROVIDER + "/" + SERVICE,
                service(Status.SERVICE_DELETED));

        assertEquals(2, updates.get());
    }

    @Test
    void serviceDeletedAbsentFromSnapshotIsUpToDate() {
        initialSnapshot(false);

        listener.notifyLifecycle("LIFECYCLE/" + MODEL + "/" + PROVIDER + "/" + SERVICE,
                service(Status.SERVICE_DELETED));

        assertEquals(1, updates.get());
    }
}
