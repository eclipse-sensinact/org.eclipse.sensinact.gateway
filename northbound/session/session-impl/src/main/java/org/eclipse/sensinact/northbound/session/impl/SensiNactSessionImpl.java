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

import static org.eclipse.sensinact.core.authorization.PermissionLevel.ACT;
import static org.eclipse.sensinact.core.authorization.PermissionLevel.DESCRIBE;
import static org.eclipse.sensinact.core.authorization.PermissionLevel.READ;
import static org.eclipse.sensinact.core.authorization.PermissionLevel.UPDATE;
import static org.eclipse.sensinact.core.twin.SensinactDigitalTwin.SnapshotOption.INCLUDE_LINKED_PROVIDER_IDS;
import static org.eclipse.sensinact.northbound.security.api.PreAuthorizer.PreAuth.ALLOW;
import static org.eclipse.sensinact.northbound.security.api.PreAuthorizer.PreAuth.DENY;
import static org.eclipse.sensinact.northbound.security.api.PreAuthorizer.PreAuth.UNKNOWN;

import java.lang.reflect.InvocationTargetException;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.sensinact.core.annotation.dto.NullAction;
import org.eclipse.sensinact.core.authorization.Authorizer;
import org.eclipse.sensinact.core.authorization.NotPermittedException;
import org.eclipse.sensinact.core.authorization.PermissionLevel;
import org.eclipse.sensinact.core.command.AbstractTwinCommand;
import org.eclipse.sensinact.core.command.GatewayThread;
import org.eclipse.sensinact.core.command.GetLevel;
import org.eclipse.sensinact.core.command.ResourceCommand;
import org.eclipse.sensinact.core.model.ResourceType;
import org.eclipse.sensinact.core.model.ValueType;
import org.eclipse.sensinact.core.notification.ClientActionListener;
import org.eclipse.sensinact.core.notification.ClientDataListener;
import org.eclipse.sensinact.core.notification.ClientLifecycleListener;
import org.eclipse.sensinact.core.notification.ClientMetadataListener;
import org.eclipse.sensinact.core.push.DataUpdate;
import org.eclipse.sensinact.core.push.dto.BulkGenericDto;
import org.eclipse.sensinact.core.push.dto.GenericDto;
import org.eclipse.sensinact.core.snapshot.CommonProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.core.snapshot.LinkedProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceSnapshot;
import org.eclipse.sensinact.core.snapshot.ResourceValueFilter;
import org.eclipse.sensinact.core.snapshot.ServiceSnapshot;
import org.eclipse.sensinact.core.snapshot.Snapshot;
import org.eclipse.sensinact.core.twin.DefaultTimedValue;
import org.eclipse.sensinact.core.twin.SensinactDigitalTwin;
import org.eclipse.sensinact.core.twin.SensinactDigitalTwin.SnapshotOption;
import org.eclipse.sensinact.core.twin.SensinactProvider;
import org.eclipse.sensinact.core.twin.SensinactResource;
import org.eclipse.sensinact.core.twin.SensinactService;
import org.eclipse.sensinact.core.twin.TimedValue;
import org.eclipse.sensinact.gateway.geojson.GeoJsonObject;
import org.eclipse.sensinact.northbound.security.api.PreAuthorizer;
import org.eclipse.sensinact.northbound.security.api.PreAuthorizer.PreAuth;
import org.eclipse.sensinact.northbound.security.api.PrincipalUserInfo;
import org.eclipse.sensinact.northbound.security.api.UserInfo;
import org.eclipse.sensinact.northbound.session.NotFoundException;
import org.eclipse.sensinact.northbound.session.ProviderDescription;
import org.eclipse.sensinact.northbound.session.ResourceDescription;
import org.eclipse.sensinact.northbound.session.ResourceShortDescription;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SensiNactSessionActivityChecker;
import org.eclipse.sensinact.northbound.session.SensiNactSessionExpirationListener;
import org.eclipse.sensinact.northbound.session.ServiceDescription;
import org.eclipse.sensinact.northbound.session.SnapshotUpdate;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableLinkedProviderSnapshot;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableProviderSnapshot;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableResourceSnapshot;
import org.eclipse.sensinact.northbound.session.snapshot.ImmutableServiceSnapshot;
import org.osgi.framework.BundleContext;
import org.osgi.util.promise.Promise;
import org.osgi.util.promise.PromiseFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.ObjectMapper;

public class SensiNactSessionImpl implements SensiNactSession {

    private static final Logger LOG = LoggerFactory.getLogger(SensiNactSessionImpl.class);

    private final Object lock = new Object();

    private final String sessionId = UUID.randomUUID().toString();

    private final Map<String, AbstractSensinactSessionEventManager> listenerRegistrations = new HashMap<>();

    private Instant expiry;

    private boolean expired;

    /**
     * Session expiration listeners
     */
    private final List<SensiNactSessionExpirationListener> expirationListeners = new ArrayList<>();

    /**
     * Session activity checker
     */
    private final SensiNactSessionActivityChecker activityChecker;

    private final BundleContext context;

    private final GatewayThread thread;

    private final UserInfo user;

    private final Authorizer authorizer;

    private final PreAuthorizer preAuthorizer;

    private final PromiseFactory promiseFactory;

    public SensiNactSessionImpl(final UserInfo user, final PreAuthorizer preAuthorizer, final Authorizer authorizer,
            final GatewayThread thread, final Duration expiry, final SensiNactSessionActivityChecker activityChecker,
            final BundleContext context, PromiseFactory promiseFactory) {
        this.user = user;
        this.preAuthorizer = Objects.requireNonNull(preAuthorizer, "No PreAuthorizer given");
        this.authorizer = Objects.requireNonNull(authorizer, "No Authorizer given");
        this.thread = thread;
        this.activityChecker = activityChecker;
        this.context = context;
        this.promiseFactory = promiseFactory;
        Objects.requireNonNull(expiry, "No session duration given");
        if(expiry.isZero() || expiry.isNegative()) {
            // Infinite session
            this.expiry = Instant.MAX;
        } else {
            this.expiry = Instant.now().plus(expiry);
        }
    }

    @Override
    public Map<String, List<String>> activeListeners() {
        synchronized (lock) {
            return listenerRegistrations.entrySet().stream().collect(Collectors.toMap(Entry::getKey, e -> e.getValue().getRequestedTopics()));
        }
    }

    @Override
    public String addListener(List<String> topics, boolean escapeTopics, ClientDataListener cdl, ClientMetadataListener cml,
            ClientLifecycleListener cll, ClientActionListener cal) {
        return doAddListener(subId -> new SensinactSessionEventListener(sessionId,
                subId, topics, escapeTopics, authorizer, cll, cdl, cml, cal));
    }

    private String doAddListener(Function<String, AbstractSensinactSessionEventManager> creator) {
        synchronized (lock) {
            if(expired) {
                throw new IllegalStateException("The session is expired");
            }
        }

        String subscriptionId = UUID.randomUUID().toString();

        AbstractSensinactSessionEventManager ssem = creator.apply(subscriptionId);
        boolean destroy;
        synchronized (lock) {
            if(expired) {
                destroy = true;
            } else {
                try {
                    listenerRegistrations.put(subscriptionId, ssem);
                    destroy = false;
                } catch (Exception e) {
                    destroy = true;
                }
            }
        }

        if(destroy) {
            ssem.destroy();
            throw new IllegalStateException("The session is expired");
        } else {
            // Synchronously register to ensure that the session is immediately
            // responsive to events. Note that callers may receive events before
            // the id is returned and must handle this in a non-blocking fashion
            ssem.register(context);
        }
        return subscriptionId;
    }

    @Override
    public void removeListener(String id) {
        AbstractSensinactSessionEventManager ssem;
        synchronized (lock) {
            ssem = listenerRegistrations.remove(id);
        }
        if(ssem != null) {
            ssem.destroy();
        }
    }

    @Override
    public String subscribe(ICriterion filter, Consumer<SnapshotUpdate> updateListener) {
        return doAddListener(subId -> new SensinactSessionSnapshotListener(sessionId,
                subId, List.of(), authorizer, filter, updateListener,
                () -> asyncFilteredSnapshot(filter, EnumSet.of(SnapshotOption.INCLUDE_LINKED_PROVIDERS_FULL), false)));
    }

    private <I, T> T executeGetCommand(Function<SensinactDigitalTwin, I> caller, Function<I, T> converter) {
        return executeGetCommand(caller, converter, null);
    }

    private <I, T> T executeGetCommand(Function<SensinactDigitalTwin, I> caller, Function<I, T> converter,
            T defaultValue) {
        return safeExecute(getCommand(caller, converter, defaultValue));
    }

    private <I, T> AbstractTwinCommand<T> getCommand(Function<SensinactDigitalTwin, I> caller, Function<I, T> converter,
            T defaultValue) {
        return new AbstractTwinCommand<T>() {
            @Override
            protected Promise<T> call(SensinactDigitalTwin model, PromiseFactory pf) {
                try {
                    I modelValue = caller.apply(model);
                    T value;
                    if (modelValue != null) {
                        value = converter.apply(modelValue);
                    } else {
                        value = defaultValue;
                    }
                    return pf.resolved(value);
                } catch (Exception e) {
                    return pf.failed(e);
                }
            }
        };
    }

    private <T> T safeExecute(AbstractTwinCommand<T> command) {

        // Check session validity before calling the gateway thread
        checkWithException();

        return safeGetValue(thread.execute(command));
    }

    private <T> T safeGetValue(Promise<T> promise) {
        try {
            Throwable t = promise.getFailure();
            if(t != null) {
                if(t instanceof RuntimeException) {
                    throw (RuntimeException) t;
                } else {
                    throw new RuntimeException(t);
                }
            }
            return promise.getValue();
        } catch (InvocationTargetException ite) {
            // Re-throw cause as a runtime exception
            Throwable cause = ite.getCause();
            if(cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            } else {
                throw new RuntimeException(cause);
            }
        } catch (InterruptedException e) {
            // Re-throw as a runtime exception
            throw new RuntimeException(e);
        }
    }

    @Override
    public <T> TimedValue<T> getResourceTimedValue(String provider, String service, String resource, Class<T> clazz,
            GetLevel getLevel) {
        return doGetResourceTimedValue(provider, service, resource, sr -> sr.getValue(clazz, getLevel));
    }

    private <T> TimedValue<T> doGetResourceTimedValue(String provider, String service, String resource,
            Function<SensinactResource, Promise<TimedValue<T>>> action) {
        return doResourceWork(provider, service, resource, action, READ, () -> String.format("The user %s does not have permission to read resource %s",
                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
    }

    @Override
    public <T> TimedValue<List<T>> getResourceTimedMultiValue(String provider, String service, String resource, Class<T> clazz,
            GetLevel getLevel) {
        return doGetResourceTimedValue(provider, service, resource, sr -> sr.getMultiValue(clazz, getLevel));
    }

    @Override
    public void setResourceValue(String provider, String service, String resource, Object o) {
        setResourceValue(provider, service, resource, o, Instant.now());
    }

    @Override
    public void setResourceValue(String provider, String service, String resource, Object o, Instant instant) {
        doSetResourceValue(provider, service, resource, o, instant);
    }

    private void doSetResourceValue(String provider, String service, String resource, Object o, Instant instant) {
        doResourceWork(provider, service, resource, sr -> sr.setValue(o, instant), UPDATE, () -> String.format("The user %s does not have permission to set resource %s",
                user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
    }

    private <T> T doResourceWork(String provider, String service, String resource, Function<SensinactResource, Promise<T>> work,
            PermissionLevel permissionLevel, Supplier<String> authFailureMessage) {

        final PreAuth preAuth = preAuthorizer.preAuthResource(permissionLevel, provider, service, resource);
        if(preAuth == DENY) {
            throw new NotPermittedException(authFailureMessage.get());
        }

        return safeExecute(new AbstractTwinCommand<T>() {
            @Override
            protected Promise<T> call(SensinactDigitalTwin model, PromiseFactory pf) {
                try {
                    final SensinactResource sensinactResource = model.getResource(provider, service, resource);
                    if (sensinactResource != null) {
                        if(preAuth == UNKNOWN) {
                            // Authorisation check
                            SensinactProvider sp = sensinactResource.getService().getProvider();
                            if(!authorizer.hasResourcePermission(permissionLevel, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                                return pf.failed(new NotPermittedException(authFailureMessage.get()));
                            }
                        }
                        // An action has no value nor metadata to work on: only ACT applies to it
                        if (permissionLevel != ACT && sensinactResource.getResourceType() == ResourceType.ACTION) {
                            return pf.resolved(null);
                        }
                        return work.apply(sensinactResource);
                    } else {
                        if(preAuth == UNKNOWN) {
                            // Still do an authorization check to avoid leaking that a provider exists
                            SensinactProvider sp = model.getProvider(provider);
                            if(sp != null) {
                                if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                                    return pf.failed(new NotPermittedException(authFailureMessage.get()));
                                }
                            } else {
                                if(!authorizer.hasResourcePermission(DESCRIBE, null, null, provider, service, resource)) {
                                    return pf.failed(new NotPermittedException(authFailureMessage.get()));
                                }
                            }
                        }
                        return pf.failed(new NotFoundException("Resource not found"));
                    }
                } catch (Throwable t) {
                    return pf.failed(t);
                }
            }
        });
    }

    @Override
    public Map<String, Object> getResourceMetadata(String provider, String service, String resource) {
        return Map.copyOf(doResourceWork(provider, service, resource, SensinactResource::getMetadataValues, READ, () -> String.format("The user %s does not have permission to read metadata for resource %s",
                user.getUserId(), String.format("%s/%s/%s", provider, service, resource))));
    }

    @Override
    public void setResourceMetadata(String provider, String service, String resource, Map<String, Object> metadata) {
        final Instant timestamp = Instant.now();
        Function<SensinactResource, Promise<Object>> setMetadata = sr -> thread.getPromiseFactory()
                .all(metadata.entrySet().stream()
                        .map(e -> sr.setMetadataValue(e.getKey(), e.getValue(), timestamp))
                        .collect(Collectors.toList()))
                .map(x -> null);
        doResourceWork(provider, service, resource, setMetadata, UPDATE, () -> String.format("The user %s does not have permission to set metadata for resource %s",
                user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
    }

    @Override
    public TimedValue<Object> getResourceMetadataValue(String provider, String service, String resource,
            String metadata) {
        return doResourceWork(provider, service, resource, sr -> sr.getMetadataValue(metadata), READ, () -> String.format("The user %s does not have permission to read metadata for resource %s",
                user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
    }

    @Override
    public void setResourceMetadata(String provider, String service, String resource, String metadata, Object value) {
        final Instant timestamp = Instant.now();
        safeExecute(new ResourceCommand<Void>(provider, service, resource) {
            @Override
            protected Promise<Void> call(SensinactResource resource, PromiseFactory pf) {
                return resource.setMetadataValue(metadata, value, timestamp);
            }
        });
    }

    @Override
    public Object actOnResource(String provider, String service, String resource, Map<String, Object> parameters) {
        // Read on the calling thread: a REST user only gives its principal during the request
        final UserInfo caller = getCaller();
        return doResourceWork(provider, service, resource, sr -> sr.act(parameters, caller), ACT,
                () -> String.format("The user %s does not have permission to act on resource %s", user.getUserId(),
                        String.format("%s/%s/%s", provider, service, resource)));
    }

    /**
     * The user of this session as seen by the actions, null if it is anonymous
     */
    private UserInfo getCaller() {
        if (user.isAnonymous()) {
            return null;
        }
        return user instanceof PrincipalUserInfo pui ? RequestUser.of(pui) : user;
    }

    /**
     * Copy of a user that can only be read during its request
     */
    private record RequestUser(String userId, Collection<String> groups, Principal principal)
            implements PrincipalUserInfo {

        static RequestUser of(PrincipalUserInfo user) {
            Collection<String> groups;
            try {
                groups = user.getGroups();
            } catch (UnsupportedOperationException e) {
                // A servlet or JAX-RS user can't list its groups: only its principal may know them
                groups = null;
            }
            return new RequestUser(user.getUserId(), groups == null ? List.of() : List.copyOf(groups),
                    user.getPrincipal());
        }

        @Override
        public String getUserId() {
            return userId;
        }

        @Override
        public Collection<String> getGroups() {
            return groups;
        }

        @Override
        public Principal getPrincipal() {
            return principal;
        }

        @Override
        public boolean isAuthenticated() {
            return true;
        }

        // The principal may print its token
        @Override
        public String toString() {
            return "RequestUser[userId=" + userId + "]";
        }
    }

    @Override
    public ResourceDescription describeResource(String provider, String service, String resource) {
        final PreAuth preAuth = preAuthorizer.preAuthResource(DESCRIBE, provider, service, resource);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
        }
        // Avoid ResourceCommand as we return null on missing resources, not fail
        return safeExecute(new AbstractTwinCommand<ResourceDescription>() {
            @Override
            protected Promise<ResourceDescription> call(SensinactDigitalTwin model, PromiseFactory pf) {
                try {
                    final SensinactResource sensinactResource = model.getResource(provider, service, resource);

                    if (sensinactResource != null) {
                        if(preAuth == UNKNOWN) {
                            SensinactProvider sp = sensinactResource.getService().getProvider();
                            if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                                throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                        user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                            }
                        }

                        ResourceType resourceType = sensinactResource.getResourceType();

                        final ResourceDescription result = new ResourceDescription();
                        result.provider = provider;
                        result.service = service;
                        result.resource = resource;
                        result.contentType = sensinactResource.getType();
                        result.resourceType = resourceType;

                        final Promise<ResourceDescription> val;
                        switch (resourceType) {
                        case ACTION:
                            result.actMethodArgumentsTypes = sensinactResource.getArguments();
                            val = pf.resolved(result);
                                break;

                            default: {
                                final SensinactProvider sp = sensinactResource.getService().getProvider();
                                if (!canReadValue(sp.getModelPackageUri(), sp.getModelName(), provider, service,
                                        resource)) {
                                    // DESCRIBE does not give the value: show a resource that has none
                                    result.valueType = ValueType.UPDATABLE;
                                    val = pf.resolved(result);
                                    break;
                                }
                                Promise<? extends TimedValue<?>> promise;
                                if (sensinactResource.isMultiple()) {
                                    promise = sensinactResource.getMultiValue(Object.class, GetLevel.NORMAL);
                                } else {
                                    promise = sensinactResource.getValue(Object.class, GetLevel.NORMAL);
                                }

                                val = promise.map(tv -> {
                                    // Add the current value
                                    result.valueType = ValueType.UPDATABLE;
                                    result.value = tv.getValue();
                                    result.timestamp = tv.getTimestamp();
                                    return result;
                                });

                                break;
                            }
                        }

                        final Promise<Map<String, Object>> metadata = sensinactResource.getMetadataValues();
                        return metadata.flatMap(x -> val.thenAccept(r -> r.metadata = x));
                    } else {
                        if(preAuth == UNKNOWN) {
                            SensinactProvider sp = model.getProvider(provider);
                            if(sp != null) {
                                if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                                    throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                            user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                                }
                            } else {
                                if(!authorizer.hasResourcePermission(DESCRIBE, null, null, provider, service, resource)) {
                                    throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                            user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                                }
                            }
                        }
                        return pf.failed(new NotFoundException("Resource not found"));
                    }
                } catch (Throwable t) {
                    return pf.failed(t);
                }
            }
        });
    }

    @Override
    public ResourceShortDescription describeResourceShort(String provider, String service, String resource) {

        final PreAuth preAuth = preAuthorizer.preAuthResource(DESCRIBE, provider, service, resource);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
        }

        return executeGetCommand((m) -> {
                SensinactResource sr = m.getResource(provider, service, resource);
                if(sr != null) {
                    if(preAuth == UNKNOWN) {
                        SensinactProvider sp = sr.getService().getProvider();
                        if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                        }
                    }
                } else if(preAuth == UNKNOWN) {
                    SensinactProvider sp = m.getProvider(provider);
                    if(sp != null) {
                        if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                        }
                    } else {
                        if(!authorizer.hasResourcePermission(DESCRIBE, null, null, provider, service, resource)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s",
                                    user.getUserId(), String.format("%s/%s/%s", provider, service, resource)));
                        }
                    }
                }
                return sr;
            }, (rc) -> {
            final ResourceShortDescription result = new ResourceShortDescription();
            result.contentType = rc.getType();
            result.name = rc.getName();
            result.resourceType = rc.getResourceType();
            if (result.resourceType == ResourceType.ACTION) {
                result.actMethodArgumentsTypes = rc.getArguments();
            } else {
                // TODO: get it from the description
                result.valueType = ValueType.UPDATABLE;
            }
            return result;
        });
    }

    @Override
    public ServiceDescription describeService(String provider, String service) {
        final PreAuth preAuth = preAuthorizer.preAuthService(DESCRIBE, provider, service);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s",
                    user.getUserId(), String.format("%s/%s", provider, service)));
        }

        return executeGetCommand((m) -> {
            SensinactService ss = m.getService(provider, service);
            if(ss != null) {
                if(preAuth == UNKNOWN) {
                    // The twin object gives the authorizer the resources of the service
                    if(!authorizer.hasServicePermission(DESCRIBE, ss)) {
                        throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s",
                                user.getUserId(), String.format("%s/%s", provider, service)));
                    }
                }
            } else if(preAuth == UNKNOWN) {
                SensinactProvider sp = m.getProvider(provider);
                if(sp != null) {
                    if(!authorizer.hasServicePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service)) {
                        throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s",
                                user.getUserId(), String.format("%s/%s", provider, service)));
                    }
                } else {
                    if(!authorizer.hasServicePermission(DESCRIBE, null, null, provider, service)) {
                        throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s",
                                user.getUserId(), String.format("%s/%s", provider, service)));
                    }
                }
            }
            return ss;
        }, (snSvc) -> {
            final ServiceDescription description = new ServiceDescription();
            description.service = snSvc.getName();
            description.provider = snSvc.getProvider().getName();
            // Only the resources the caller may describe, as in the snapshot of the service
            final SensinactProvider sp = snSvc.getProvider();
            description.resources = snSvc.getResources().keySet().stream()
                    .filter(r -> authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(),
                            sp.getModelName(), sp.getName(), snSvc.getName(), r))
                    .toList();
            return description;
        });
    }

    @Override
    public ProviderDescription describeProvider(String provider) {
        // This does the auth checking for us, and restricts the services that come back
        ProviderSnapshot snapshot = providerSnapshot(provider, false, EnumSet.of(SnapshotOption.INCLUDE_LINKED_PROVIDER_IDS));
        return toProviderDescription(snapshot);
    }

    /**
     * Converts a snapshot to a provider description. <strong><em>Does not perform authorization checks</em></strong>
     * @param snapshot
     * @return
     */
    private ProviderDescription toProviderDescription(ProviderSnapshot snapshot) {
        ProviderDescription description = null;
        if(snapshot != null) {
            description = new ProviderDescription();
            description.provider = snapshot.getName();
            description.services = snapshot.getServices().stream().map(Snapshot::getName).toList();
            description.linkedProviders = snapshot.getLinkedProviders().stream().map(Snapshot::getName).toList();
        }
        return description;
    }

    @Override
    public List<ProviderDescription> listProviders() {
        return executeGetCommand((m) -> m.getProviders(), (providers) -> providers.stream()
                // The twin object gives the authorizer the services and resources of the provider
                .filter(snProvider -> authorizer.hasProviderPermission(DESCRIBE, snProvider))
                .map((snProvider) -> {
                    final ProviderDescription description = new ProviderDescription();
                    description.provider = snProvider.getName();
                    description.services = List.copyOf(snProvider.getServices().keySet());
                    description.linkedProviders = snProvider.getLinkedProviders().stream()
                            .filter(lp -> authorizer.hasProviderPermission(DESCRIBE, lp))
                            .map(SensinactProvider::getName)
                            .toList();
                    return description;
                }).collect(Collectors.toList()), List.of());
    }

    @Override
    public List<ProviderSnapshot> filteredSnapshot(ICriterion filter) {
        return filteredSnapshot(filter, EnumSet.noneOf(SnapshotOption.class));
    }

    @Override
    public List<ProviderSnapshot> filteredSnapshot(ICriterion filter, EnumSet<SnapshotOption> snapshotOptions) {
        return safeGetValue(asyncFilteredSnapshot(filter, snapshotOptions, true));
    }

    private Promise<List<ProviderSnapshot>> asyncFilteredSnapshot(ICriterion filter,
            EnumSet<SnapshotOption> snapshotOptions, boolean waitForGateway) {
        // We check validity here as we don't use the blocking safeExecute
        checkWithException();
        Predicate<ResourceSnapshot> resource = this::authorizeResource;

        Promise<List<ProviderSnapshot>> snapshots;
        if (filter == null) {
            snapshots = thread.execute(getCommand((m) -> safeProviderSnapshots(m, m.filteredSnapshot(null,
                    ps -> authorizeProvider(m, ps, false), ss -> authorizeService(m, ss), resource, snapshotOptions)),
                    this::withholdUnreadValues, null));
            if(waitForGateway) {
                safeGetValue(snapshots);
            }
        } else {
            BiPredicate<ProviderSnapshot, GeoJsonObject> location = filter.getLocationFilter();
            Predicate<ProviderSnapshot> pf = filter.getProviderFilter();
            // A provider filter that is not there takes every provider: the model test must not be used without it
            BiPredicate<String, String> modelFilter = pf == null ? null : filter.getModelFilter();
            Predicate<ServiceSnapshot> sf = filter.getServiceFilter();
            Predicate<ResourceSnapshot> rf = filter.getResourceFilter();
            snapshots = thread.execute(getCommand((m) -> {
                // The authorizer is given the twin objects, which have the descendants: the snapshots have none yet
                Predicate<ProviderSnapshot> provider = ps -> authorizeProvider(m, ps, location != null);
                Predicate<ServiceSnapshot> service = ss -> authorizeService(m, ss);
                // An item is returned only if both the filter and the authorization accept it, whatever the
                // filter reads: testing the filter first spares the authorization of the items it drops
                return safeProviderSnapshots(m, m.filteredSnapshot(location, pf == null ? provider : pf.and(provider),
                        sf == null ? service : sf.and(service), rf == null ? resource : rf.and(resource), snapshotOptions,
                        modelFilter));
            }, this::withholdUnreadValues, null)); // before the value filter, which must not see unread values
            if(waitForGateway) {
                safeGetValue(snapshots);
            }
            final ResourceValueFilter rcFilter = filter.getResourceValueFilter();
            if (rcFilter != null) {
                // Ensure that we don't block the gateway callback thread with a callback that
                // must be executed outside the gateway thread
                snapshots = promiseFactory.resolvedWith(snapshots);
                snapshots = snapshots.map(l -> l.stream()
                    .filter(p -> rcFilter.test(p, p.getServices().stream()
                            .flatMap(s -> s.getResources().stream()).toList()))
                    .toList());
            }
        }
        return snapshots;
    }

    /**
     * Takes provider snapshots and applies authorization checks to their linked providers, in the command that took
     * them
     *
     * @param twin the twin of the command that takes the snapshots
     * @param snapshots
     * @return
     */
    private List<ProviderSnapshot> safeProviderSnapshots(SensinactDigitalTwin twin, List<ProviderSnapshot> snapshots) {
        return snapshots.stream().map(ps -> safeProviderSnapshot(twin, ps)).toList();
    }

    /**
     * Takes a provider snapshot and applies authorization checks to the linked providers, in the command that took it:
     * the authorizer is given the twin objects of the linked providers, which have the descendants
     * <p>
     * <strong><em>Does not perform authorization checks on services or resources</em></strong>
     *
     * @param twin the twin of the command that takes the snapshot
     * @param ps
     * @return
     */
    private ProviderSnapshot safeProviderSnapshot(SensinactDigitalTwin twin, ProviderSnapshot ps) {
        if (ps == null) {
            return null;
        }
        // Always an immutable copy: the snapshot of the twin holds the EMF model and mutable metadata
        final List<LinkedProviderSnapshot> links = ps.getLinkedProviders();
        return new ImmutableProviderSnapshot(ps.getModelPackageUri(), ps.getModelName(), ps.getName(),
                ps.getSnapshotTime(), ps.getServices(), links.isEmpty() ? links : authorizedLinksFilter(twin, links));
    }

    /**
     * Authorizes collection of a provider snapshot, including whether location access is permitted, with the twin
     * object of the provider when it has one: a snapshot has no service yet when it is tested.
     * <p>
     * This should be used before geo-filtering, as the provider's location may not be visible to
     * the caller.
     *
     * @param twin the twin of the command that takes the snapshot
     * @param ps
     * @param useLocation
     * @return
     */
    private boolean authorizeProvider(SensinactDigitalTwin twin, CommonProviderSnapshot ps, boolean useLocation) {
        if(useLocation && !hasReadResourcePermission(ps, "admin", "location")) {
            return false;
        }
        // A snapshot has no service yet when it is tested: the twin object gives the authorizer the descendants
        final SensinactProvider provider = twin.getProvider(ps.getName());
        return provider != null ? authorizer.hasProviderPermission(DESCRIBE, provider)
                : authorizer.hasProviderPermission(DESCRIBE, ps.getModelPackageUri(), ps.getModelName(), ps.getName());
    }

    /**
     * Authorizes DESCRIBE access for the supplied service snapshot, with the twin object of the service when it has one
     * @param twin the twin of the command that takes the snapshot
     * @param ss
     * @return
     */
    private boolean authorizeService(SensinactDigitalTwin twin, ServiceSnapshot ss) {
        final ProviderSnapshot ps = ss.getProvider();
        final SensinactService service = twin.getService(ps.getName(), ss.getName());
        return service != null ? authorizer.hasServicePermission(DESCRIBE, service)
                : authorizer.hasServicePermission(DESCRIBE, ps.getModelPackageUri(), ps.getModelName(), ps.getName(),
                        ss.getName());
    }

    /**
     * Authorizes READ access for the supplied resource
     * @param ps
     * @param service
     * @param resource
     * @return
     */
    private boolean hasReadResourcePermission(CommonProviderSnapshot ps, String service, String resource) {
        return authorizer.hasResourcePermission(READ, ps.getModelPackageUri(), ps.getModelName(),
                ps.getName(), service, resource);
    }

    /**
     * Strips out linked providers that are not visible to the caller
     * @param links
     * @return
     */
    private List<LinkedProviderSnapshot> authorizedLinksFilter(SensinactDigitalTwin twin,
            List<LinkedProviderSnapshot> links) {
        return links.stream().map(lp -> mapWithPermission(twin, lp)).filter(Objects::nonNull).toList();
    }

    /**
     * Maps a Linked Provider Snapshot into one with the relevant permissions applied
     * and visibility restricted
     *
     * @param snapshot
     * @return
     */
    private LinkedProviderSnapshot mapWithPermission(SensinactDigitalTwin twin, LinkedProviderSnapshot snapshot) {
        if(authorizeProvider(twin, snapshot, false)) {
            boolean transform = false;
            String friendlyName = snapshot.getFriendlyName();
            if(friendlyName != null && !hasReadResourcePermission(snapshot, "admin", "friendlyName")) {
                friendlyName = null;
                transform = true;
            }
            String description = snapshot.getDescription();
            if(description != null && !hasReadResourcePermission(snapshot, "admin", "description")) {
                description = null;
                transform = true;
            }
            String icon = snapshot.getIcon();
            if(icon != null && !hasReadResourcePermission(snapshot, "admin", "icon")) {
                icon = null;
                transform = true;
            }
            GeoJsonObject location = snapshot.getLocation();
            if(location != null && !hasReadResourcePermission(snapshot, "admin", "location")) {
                location = null;
                transform = true;
            }
            if(transform) {
                return new ImmutableLinkedProviderSnapshot(snapshot.getModelPackageUri(), snapshot.getModelName(),
                        snapshot.getName(), friendlyName, description, icon, location, snapshot.getSnapshotTime());
            } else {
                return snapshot;
            }
        } else {
            // Not permitted to see this provider
            return null;
        }
    }

    /**
     * Whether the caller may read the value of a resource: the value needs READ, DESCRIBE gives the metadata only
     */
    private boolean canReadValue(String uri, String model, String provider, String service, String resource) {
        final PreAuth preAuth = preAuthorizer.preAuthResource(READ, provider, service, resource);
        return preAuth == ALLOW
                || (preAuth == UNKNOWN && authorizer.hasResourcePermission(READ, uri, model, provider, service, resource));
    }

    private List<ProviderSnapshot> withholdUnreadValues(List<ProviderSnapshot> snapshots) {
        return snapshots.stream().map(this::withholdUnreadValues).toList();
    }

    /**
     * Replaces each resource that the caller cannot read by a copy with no value
     *
     * @return an immutable snapshot, the given one when it already is and the caller can read all its values
     */
    private ProviderSnapshot withholdUnreadValues(ProviderSnapshot ps) {
        // One authorizer call per resource, in a single pass. Only lists of references are built here: the
        // constructors of the immutable snapshots copy their children, so they are called only if a value is hidden
        boolean anyHidden = false;
        final List<List<ResourceSnapshot>> resourcesOfServices = new ArrayList<>();
        for (ServiceSnapshot ss : ps.getServices()) {
            final List<ResourceSnapshot> resources = new ArrayList<>();
            for (ResourceSnapshot rs : ss.getResources()) {
                if (canReadValue(ps, ss, rs)) {
                    resources.add(rs);
                } else {
                    anyHidden = true;
                    resources.add(new ImmutableResourceSnapshot(null, rs.getName(), rs.getValueType(),
                            rs.getResourceType(), rs.getType(), new DefaultTimedValue<>(), rs.getMetadata(),
                            rs.getArguments(), rs.isMultiple()));
                }
            }
            resourcesOfServices.add(resources);
        }
        if (!anyHidden) {
            // Never the snapshot of the twin: it holds the EMF model and mutable metadata
            return ps instanceof ImmutableProviderSnapshot ? ps : new ImmutableProviderSnapshot(ps.getModelPackageUri(),
                    ps.getModelName(), ps.getName(), ps.getSnapshotTime(), ps.getServices(), ps.getLinkedProviders());
        }
        final List<ServiceSnapshot> services = new ArrayList<>();
        int index = 0;
        for (ServiceSnapshot ss : ps.getServices()) {
            services.add(new ImmutableServiceSnapshot(null, ss.getName(), resourcesOfServices.get(index++)));
        }
        return new ImmutableProviderSnapshot(ps.getModelPackageUri(), ps.getModelName(), ps.getName(),
                ps.getSnapshotTime(), services, ps.getLinkedProviders());
    }

    /** By names, like {@link #authorizeResource}: a snapshot has no twin object. Actions have no value. */
    private boolean canReadValue(ProviderSnapshot ps, ServiceSnapshot ss, ResourceSnapshot rs) {
        return rs.getResourceType() == ResourceType.ACTION || canReadValue(ps.getModelPackageUri(),
                ps.getModelName(), ps.getName(), ss.getName(), rs.getName());
    }

    /**
     * Authorizes DESCRIBE access for the supplied resource
     * @param sr
     * @param service
     * @param resource
     * @return
     */
    private boolean authorizeResource(ResourceSnapshot sr) {
        ServiceSnapshot ss = sr.getService();
        ProviderSnapshot ps = ss.getProvider();
        return authorizer.hasResourcePermission(DESCRIBE, ps.getModelPackageUri(), ps.getModelName(), ps.getName(),
                ss.getName(), sr.getName());
    }

    @Override
    public String getSessionId() {
        return sessionId;
    }

    @Override
    public boolean isExpired() {
        synchronized (lock) {
            if (!expired && !expiry.isAfter(Instant.now())) {
                LOG.debug("Detected session {} of user {} expiration.", sessionId, user.getUserId());
                expire();
            }
            return expired;
        }
    }

    @Override
    public Instant getExpiry() {
        synchronized (lock) {
            return isExpired() ? null : expiry;
        }
    }

    @Override
    public void extend(Duration duration) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("The extension period must be greater than zero");
        }
        synchronized (lock) {
            checkWithException();
            if (Instant.MAX.equals(expiry)) {
                // Infinite expiry
                return;
            }

            // Extend expiry
            expiry = expiry.plus(duration);
        }
    }

    @Override
    public void expire() {
        final List<SensiNactSessionExpirationListener> listenersToNotify;
        final List<AbstractSensinactSessionEventManager> eventManagersToClose;
        synchronized (lock) {
            if (expired) {
                // Nothing to do
                return;
            }

            listenersToNotify = List.copyOf(expirationListeners);
            eventManagersToClose = List.copyOf(listenerRegistrations.values());
            expired = true;
            LOG.debug("Session {} of user {} expires. {} expiration listeners to notify", sessionId, user.getUserId(),
                    listenersToNotify.size());
        }

        // Close the registrations outside of the synchronized block
        for (AbstractSensinactSessionEventManager ssem : eventManagersToClose) {
            try {
                ssem.destroy();
            } catch (Exception e) {
                LOG.error("Exception while closing session event manager", e);
            }
        }

        // Notify listeners outside of the synchronized block
        for (SensiNactSessionExpirationListener listener : listenersToNotify) {
            try {
                listener.sessionExpired(this);
            } catch (Exception e) {
                LOG.error("Exception while notifying session expiration listener", e);
            }
        }
    }

    @Override
    public void addExpirationListener(SensiNactSessionExpirationListener listener) {
        Objects.requireNonNull(listener, "Null listener provided");

        synchronized (lock) {
            if (!isExpired()) {
                expirationListeners.add(listener);
                return;
            }
        }

        try {
            // If we're already expired, notify the listener immediately
            listener.sessionExpired(this);
        } catch (Exception e) {
            LOG.error("Exception while notifying session expiration listener", e);
        }
    }

    @Override
    public void removeExpirationListener(SensiNactSessionExpirationListener listener) {
        synchronized (lock) {
            expirationListeners.remove(listener);
        }
    }

    /**
     * Checks whether an activity checker is associated to the session
     *
     * @return True if an activity checker is associated to the session
     */
    public boolean hasActivityChecker() {
        return this.activityChecker != null;
    }

    /**
     * Triggers an activity check on the session
     *
     * @param pf Promise factory provided by the session manager
     * @return A Promise resolving to true if activity is detected, false otherwise,
     *         or null if no activity checker is set
     */
    public Promise<Boolean> checkActivity(PromiseFactory pf) {
        if (this.activityChecker != null) {
            try {
                return this.activityChecker.checkActivity(pf, this);
            } catch (Exception e) {
                LOG.error("Exception while checking activity of session {}", sessionId, e);
                return pf.resolved(false);
            }
        }
        return pf.resolved(false);
    }

    /**
     * Checks whether the session is expired and throws an IllegalStateException if so
     *
     * @throws IllegalStateException if the session is expired
     */
    private void checkWithException() throws IllegalStateException {
        if (isExpired()) {
            throw new IllegalStateException("Session is expired");
        }
    }

    @Override
    public UserInfo getUserInfo() {
        return user;
    }

    @Override
    public ProviderSnapshot providerSnapshot(String provider, EnumSet<SnapshotOption> snapshotOptions) {
        return providerSnapshot(provider, true, snapshotOptions);
    }

    /**
     * Gets a specific provider snapshot, optionally including resources
     * @param provider
     * @param includeResources
     * @param snapshotOptions
     * @return
     */
    private ProviderSnapshot providerSnapshot(String provider, boolean includeResources, EnumSet<SnapshotOption> snapshotOptions) {
        final PreAuth preAuth = preAuthorizer.preAuthProvider(DESCRIBE, provider);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe provider %s",
                    user.getUserId(), String.format("%s", provider)));
        }

        return executeGetCommand((m) -> {
                // Avoid taking a snapshot until we know that we're allowed to see the provider
                if(preAuth == UNKNOWN) {
                    SensinactProvider sp = m.getProvider(provider);
                    if(sp != null) {
                        if(!authorizer.hasProviderPermission(DESCRIBE, sp)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe provider %s",
                                    user.getUserId(), String.format("%s", provider)));
                        }
                    } else {
                        if(!authorizer.hasProviderPermission(DESCRIBE, null, null, provider)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe provider %s",
                                    user.getUserId(), String.format("%s", provider)));
                        }
                        // No point doing a snapshot if the provider doesn't exist
                        return null;
                    }
                }
                // Only get the parts of the snapshot that we're allowed to see
                return safeProviderSnapshot(m, m.snapshotProvider(provider, ss -> authorizeService(m, ss),
                        includeResources ? this::authorizeResource : x -> false, snapshotOptions));
            }, this::withholdUnreadValues);
    }

    @Override
    public ServiceSnapshot serviceSnapshot(String provider, String service) {
        final PreAuth preAuth = preAuthorizer.preAuthService(DESCRIBE, provider, service);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s in provider %s",
                    user.getUserId(), String.format("%s", service), String.format("%s", provider)));
        }

        return executeGetCommand((m) -> {
                // Avoid taking a snapshot until we know that we're allowed to see the service
                if(preAuth == UNKNOWN) {
                    SensinactProvider sp = m.getProvider(provider);
                    if(sp != null) {
                        // With the service twin, the authorizer reads its resources
                        final SensinactService ss = m.getService(provider, service);
                        final boolean allowed = ss != null ? authorizer.hasServicePermission(DESCRIBE, ss)
                                : authorizer.hasServicePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service);
                        if(!allowed) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s in provider %s",
                                    user.getUserId(), String.format("%s", service), String.format("%s", provider)));
                        }
                    } else {
                        if(!authorizer.hasServicePermission(DESCRIBE, null, null, provider, service)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe service %s in provider %s",
                                    user.getUserId(), String.format("%s", service), String.format("%s", provider)));
                        }
                        // No point doing a snapshot if the provider doesn't exist
                        return null;
                    }
                }
                // Only get the parts of the snapshot that we're allowed to see
                return m.snapshotService(provider, service, this::authorizeResource);
        }, ss -> withholdUnreadValues(ss.getProvider()).getService(ss.getName()));
    }

    @Override
    public ResourceSnapshot resourceSnapshot(String provider, String service, String resource) {
        final PreAuth preAuth = preAuthorizer.preAuthResource(DESCRIBE, provider, service, resource);
        if(preAuth == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s/%s in provider %s",
                    user.getUserId(), String.format("%s", service), String.format("%s", resource), String.format("%s", provider)));
        }

        return executeGetCommand((m) -> {
                // Avoid taking a snapshot until we know that we're allowed to see the service
                if(preAuth == UNKNOWN) {
                    SensinactProvider sp = m.getProvider(provider);
                    if(sp != null) {
                        if(!authorizer.hasResourcePermission(DESCRIBE, sp.getModelPackageUri(), sp.getModelName(), provider, service, resource)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s/%s in provider %s",
                                    user.getUserId(), String.format("%s", service), String.format("%s", resource), String.format("%s", provider)));
                        }
                    } else {
                        if(!authorizer.hasResourcePermission(DESCRIBE, null, null, provider, service, resource)) {
                            throw new NotPermittedException(String.format("The user %s does not have permission to describe resource %s/%s in provider %s",
                                    user.getUserId(), String.format("%s", service), String.format("%s", resource), String.format("%s", provider)));
                        }
                        // No point doing a snapshot if the provider doesn't exist
                        return null;
                    }
                }
                // Only get the parts of the snapshot that we're allowed to see
                return m.snapshotResource(provider, service, resource);
        }, rs -> withholdUnreadValues(rs.getService().getProvider()).getResource(rs.getService().getName(),
                rs.getName()));
    }

    @Override
    public ProviderDescription linkProviders(String parent, String child) {
        return linkOrUnlinkProviders(parent, child, true);
    }

    private ProviderDescription linkOrUnlinkProviders(String parent, String child, boolean add) {
        final PreAuth preAuthParent = preAuthorizer.preAuthProvider(UPDATE, parent);
        final PreAuth preAuthChild = preAuthorizer.preAuthProvider(UPDATE, child);
        if(preAuthParent == DENY || preAuthChild == DENY) {
            throw new NotPermittedException(String.format("The user %s does not have permission to describe providers %s and %s",
                    user.getUserId(), String.format("%s", parent), String.format("%s", child)));
        }

        BiFunction<String, SensinactDigitalTwin, SensinactProvider> check = (name, twin) -> {
            SensinactProvider sp = twin.getProvider(name);
            if(sp != null) {
                if(!authorizer.hasProviderPermission(UPDATE, sp.getModelPackageUri(), sp.getModelName(), name)) {
                    throw new NotPermittedException(String.format("The user %s does not have permission to describe providers %s and %s",
                            user.getUserId(), String.format("%s", parent), String.format("%s", child)));
                }
            } else {
                if(!authorizer.hasProviderPermission(UPDATE, null, null, name)) {
                    throw new NotPermittedException(String.format("The user %s does not have permission to describe providers %s and %s",
                            user.getUserId(), String.format("%s", parent), String.format("%s", child)));
                }
            }
            return sp;
        };

        return executeGetCommand((m) -> {
                // Avoid taking a snapshot until we know that we're allowed to see the provider
                SensinactProvider parentProvider = preAuthParent == UNKNOWN ? check.apply(parent, m) : m.getProvider(parent);
                SensinactProvider childProvider = preAuthChild == UNKNOWN ? check.apply(child, m) : m.getProvider(child);
                if(add) {
                    parentProvider.addLinkedProvider(childProvider);
                } else {
                    parentProvider.removeLinkedProvider(childProvider);
                }
                // Only get the parts of the snapshot that we're allowed to see
                return safeProviderSnapshot(m, m.snapshotProvider(parent, ss -> authorizeService(m, ss),
                        x -> false, EnumSet.of(INCLUDE_LINKED_PROVIDER_IDS)));
            }, this::toProviderDescription);
    }

    @Override
    public ProviderDescription unlinkProviders(String parent, String child) {
        return linkOrUnlinkProviders(parent, child, false);
    }

    /** Prefix of the package of a model created without package, as in the model manager of the core */
    private static final String DEFAULT_PACKAGE_BASE = "https://eclipse.org/sensinact/";

    /**
     * Checks that the user may update each resource that setProvider writes. One refusal refuses the whole update.
     * <ul>
     * <li>Each resource is checked like an existing resource set alone: the pre-authorizer, then the authorizer for
     * UPDATE. The authorizer is not asked hasProviderPermission(UPDATE): about the provider, only the
     * pre-authorizer is asked, by setProvider.</li>
     * <li>The authorizer gets the model and model package that the push uses: those of the provider when it exists,
     * else those of the request, with the provider name as default model and
     * https://eclipse.org/sensinact/&lt;model&gt; as default package.</li>
     * </ul>
     */
    private void checkResourcesUpdate(String provider, String modelPackageUri, String model, List<GenericDto> dtos) {
        final List<GenericDto> toAsk = new ArrayList<>();
        for (GenericDto dto : dtos) {
            final PreAuth preAuth = preAuthorizer.preAuthResource(UPDATE, provider, dto.service, dto.resource);
            if (preAuth == DENY) {
                throw notPermittedToSet(provider, dto);
            } else if (preAuth != ALLOW) {
                toAsk.add(dto);
            }
        }
        if (!toAsk.isEmpty()) {
            checkWithException();
            for (GenericDto dto : toAsk) {
                if (!authorizer.hasResourcePermission(UPDATE, modelPackageUri, model, provider, dto.service,
                        dto.resource)) {
                    throw notPermittedToSet(provider, dto);
                }
            }
        }
    }

    private NotPermittedException notPermittedToSet(String provider, GenericDto dto) {
        return new NotPermittedException(String.format("The user %s does not have permission to set resource %s",
                user.getUserId(), String.format("%s/%s/%s", provider, dto.service, dto.resource)));
    }

    /** The model package and the name of the model of an existing provider, null when there is none */
    private String[] modelOf(String provider) {
        return safeExecute(new AbstractTwinCommand<String[]>() {
            @Override
            protected Promise<String[]> call(SensinactDigitalTwin twin, PromiseFactory pf) {
                try {
                    final SensinactProvider sp = twin.getProvider(provider);
                    return pf.resolved(sp == null ? null : new String[] { sp.getModelPackageUri(), sp.getModelName() });
                } catch (Throwable t) {
                    return pf.failed(t);
                }
            }
        });
    }

    @Override
    public ProviderDescription setProvider(String provider, Map<String, Object> rcValues, DataUpdate push) {
        if (preAuthorizer.preAuthProvider(UPDATE, provider) == DENY) {
            String msg = String.format("The user %s does not have permission to update provider %s", user.getUserId(), provider);
            throw new NotPermittedException(msg);
        }

        // Extract special values
        String modelPackageUri = (String) rcValues.remove("@modelPackageUri");
        if (modelPackageUri != null && modelPackageUri.isBlank()) {
            // The model lookups of the core read a blank package as the default one (the provider lookup does not)
            modelPackageUri = null;
        }
        String model = (String) rcValues.remove("@model");
        if (model != null && model.isBlank()) {
            // A blank model is an absent one, as a blank package
            model = null;
        }
        // The model of an existing provider is its own: what is checked is what is written. A request naming
        // another one is refused, but only once the resources are checked, so that the refusal does not tell a user
        // without rights that the provider exists
        final String[] existing = modelOf(provider);
        boolean otherModel = false;
        if (existing != null) {
            otherModel = (modelPackageUri != null && !modelPackageUri.equals(existing[0]))
                    || (model != null && !model.equals(existing[1]));
            modelPackageUri = existing[0];
            model = existing[1];
        } else if (model == null) {
            // Same default as SetValueCommand, so that the authorizer sees the model that is written
            model = provider;
        }
        if (existing == null && modelPackageUri == null) {
            // Same default as the model manager (EMFUtil.constructPackageUri in core.impl, not exported here): the
            // prefix is duplicated, so it must follow that method (which has a TODO about sanitizing the name)
            modelPackageUri = DEFAULT_PACKAGE_BASE + model;
        }
        final String svcModel = (String) rcValues.remove("@serviceModel");
        Instant timestamp = Instant.now();

        BulkGenericDto bulk = new BulkGenericDto();
        bulk.dtos = new ArrayList<>();
        for (var entry: rcValues.entrySet()) {
            final String[] parts = entry.getKey().split("/", 2);
            if (parts.length != 2) {
                continue;
            }
            final GenericDto dto = new GenericDto();
            dto.modelPackageUri = modelPackageUri;
            dto.model = model;
            dto.provider = provider;
            dto.service = parts[0];
            dto.resource = parts[1];
            dto.timestamp = timestamp;
            dto.nullAction = NullAction.UPDATE;
            dto.serviceModel = svcModel;

            Object value = entry.getValue();
            if (dto.service.equals("admin") && dto.resource.equals("location")) {
                dto.type = GeoJsonObject.class;
                dto.value = new ObjectMapper().convertValue(value, GeoJsonObject.class);
            } else {
                if (value instanceof Map) {
                    Map<String, Object> map = (Map) value;
                    if (map.containsKey("value")) {
                        value = map.get("value");
                        dto.upperBound = (int) map.getOrDefault("limit", 1);
                        dto.metadata = (Map<String, Object>) map.getOrDefault("metadata", null);
                    }
                }
                dto.value = value;
                dto.type = dto.value != null ? dto.value.getClass() : Object.class;
            }

            bulk.dtos.add(dto);
        }
        checkResourcesUpdate(provider, modelPackageUri, model, bulk.dtos);
        // Nothing to write creates nothing: the refusal would only tell that the provider exists
        if (otherModel && !bulk.dtos.isEmpty()) {
            throw new IllegalArgumentException(String.format(
                    "Provider %s already exists with another model than the requested one", provider));
        }
        try {
            push.pushUpdate(bulk).getValue();
        } catch (Exception e) {
            throw new RuntimeException("Cannot update provider");
        }

        ProviderDescription res = new ProviderDescription();
        res.provider = provider;
        return res;
    }
}
