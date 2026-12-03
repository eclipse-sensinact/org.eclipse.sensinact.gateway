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
package org.eclipse.sensinact.northbound.rest.impl;

import static java.util.stream.Collectors.toMap;
import static org.eclipse.sensinact.filters.resource.selector.api.ResourceSelectorFilterFactory.RESOURCE_SELECTOR_FILTER;
import static org.eclipse.sensinact.northbound.query.dto.query.QueryLinkDTO.LinkAction.ADD;
import static org.eclipse.sensinact.northbound.query.dto.query.QueryLinkDTO.LinkAction.REMOVE;
import static org.eclipse.sensinact.northbound.query.dto.query.QuerySnapshotDTO.SnapshotLinkOption.FULL;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.sensinact.core.authorization.NotPermittedException;
import org.eclipse.sensinact.core.notification.ClientDataListener;
import org.eclipse.sensinact.core.notification.ClientLifecycleListener;
import org.eclipse.sensinact.core.notification.ResourceNotification;
import org.eclipse.sensinact.core.snapshot.ICriterion;
import org.eclipse.sensinact.core.snapshot.ProviderSnapshot;
import org.eclipse.sensinact.core.twin.SensinactDigitalTwin.SnapshotOption;
import org.eclipse.sensinact.filters.resource.selector.api.ResourceSelector;
import org.eclipse.sensinact.northbound.query.api.AbstractQueryDTO;
import org.eclipse.sensinact.northbound.query.api.AbstractResultDTO;
import org.eclipse.sensinact.northbound.query.api.IQueryHandler;
import org.eclipse.sensinact.northbound.query.api.StatusException;
import org.eclipse.sensinact.northbound.query.dto.SensinactPath;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceDataNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.ResourceLifecycleNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.notification.SnapshotUpdateNotificationDTO;
import org.eclipse.sensinact.northbound.query.dto.query.AccessMethodCallParameterDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryActDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryDescribeDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryGetDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryLinkDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QueryLinkDTO.LinkAction;
import org.eclipse.sensinact.northbound.query.dto.query.QueryListDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySetDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySnapshotDTO;
import org.eclipse.sensinact.northbound.query.dto.query.QuerySnapshotDTO.SnapshotLinkOption;
import org.eclipse.sensinact.northbound.query.dto.query.WrappedAccessMethodCallParametersDTO;
import org.eclipse.sensinact.northbound.query.dto.result.ErrorResultDTO;
import org.eclipse.sensinact.northbound.query.dto.result.SnapshotProviderDTO;
import org.eclipse.sensinact.northbound.rest.api.IRestNorthbound;
import org.eclipse.sensinact.northbound.session.ResourceShortDescription;
import org.eclipse.sensinact.northbound.session.SensiNactSession;
import org.eclipse.sensinact.northbound.session.SensiNactSessionManager;
import org.eclipse.sensinact.northbound.session.SnapshotUpdate;
import org.osgi.util.promise.Deferred;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ext.Providers;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

public class RestNorthbound implements IRestNorthbound {

    /**
     * Logger
     */
    private static final Logger logger = LoggerFactory.getLogger(RestNorthbound.class);

    /**
     * Server-sent events handling
     */
    @Context
    Sse sse;

    /**
     * Access to custom context resolvers
     */
    @Context
    Providers providers;

    /**
     * URI info
     */
    @Context
    UriInfo uriInfo;

    /**
     * Returns the default user session
     */
    private SensiNactSession getSession() {
        return providers.getContextResolver(SensiNactSession.class, MediaType.WILDCARD_TYPE).getContext(null);
    }

    /**
     * Prepares a new sensiNact session for the current user, with the given
     * activity checker
     */
    private SensiNactSession prepareSSESession(final SseEventSink eventSink) {
        final SensiNactSessionManager sessionManager = providers
                .getContextResolver(SensiNactSessionManager.class, MediaType.WILDCARD_TYPE).getContext(null);
        final SensiNactSession restSession = getSession();
        SensiNactSession sseSession = sessionManager.createNewSession(restSession.getUserInfo(), (pf, s) -> {
            try {
                if (eventSink.isClosed()) {
                    // Event sink is already closed: expire the session immediately
                    logger.debug("Event sink is closed. Expiring session {} immediately", s.getSessionId());
                    s.expire();
                    return pf.resolved(false);
                }

                // Send a comment to check if the connection is still alive
                final Deferred<Boolean> deferred = pf.deferred();
                eventSink
                        .send(sse.newEventBuilder().comment("liveness-check").build())
                        .toCompletableFuture()
                        .orTimeout(10, TimeUnit.SECONDS)
                        .handle((r, t) -> {
                            if (t != null) {
                                logger.error("Error handling liveness check result. Considering session inactive",
                                        t);
                                s.expire();
                                deferred.fail(t);
                            } else {
                                deferred.resolve(true);
                            }
                            return null;
                        });
                return deferred.getPromise();
            } catch (Exception e) {
                // The event sink closure detection can let us come here
                logger.error("Error sending liveness check SSE comment. Expiring session immediately", e);
                s.expire();
                return pf.resolved(false);
            }
        });
        sseSession.addExpirationListener(s -> {
            // Session expired: close the event sink
            try {
                logger.debug("SSE session {} expired. Closing event sink.", s.getSessionId());
                if (!eventSink.isClosed()) {
                    eventSink.send(sse.newEventBuilder().comment("session-expired").build());
                    eventSink.close();
                }
            } catch (Exception e) {
                logger.error("Error closing SSE after sensiNact session expiration", e);
            }
        });
        return sseSession;
    }

    /**
     * Returns the query handler
     */
    private IQueryHandler getQueryHandler() {
        return providers.getContextResolver(IQueryHandler.class, MediaType.WILDCARD_TYPE).getContext(null);
    }

    /**
     * Runs the given query
     *
     * @param query Query to forwards to the handler
     * @return
     */
    private AbstractResultDTO handleQuery(final AbstractQueryDTO query) {
        return getQueryHandler().handleQuery(getSession(), query);
    }

    /**
     * Injects the query filter in a description query
     *
     * @param query Query to update
     */
    private void injectFilter(final QueryDescribeDTO query) {
        final MultivaluedMap<String, String> queryParameters = uriInfo.getQueryParameters(true);
        query.filter = queryParameters.getFirst("filter");
        if (query.filter != null) {
            if (queryParameters.containsKey("filterLanguage")) {
                query.filterLanguage = queryParameters.getFirst("filterLanguage");
            } else {
                query.filterLanguage = "ldap";
            }
        } else if ((query.filter = queryParameters.getFirst("ldap")) != null) {
            // LDAP-only legacy attribute
            query.filterLanguage = "ldap";
        }
    }

    /**
     * Injects the query filter in a list query
     *
     * @param query Query to update
     */
    private void injectFilter(final QueryListDTO query) {
        final MultivaluedMap<String, String> queryParameters = uriInfo.getQueryParameters(true);
        query.filter = queryParameters.getFirst("filter");
        if (queryParameters.containsKey("filterLanguage")) {
            query.filterLanguage = queryParameters.getFirst("filterLanguage");
        } else {
            query.filterLanguage = "ldap";
        }
    }

    @Override
    public AbstractResultDTO describeProviders() {
        final QueryDescribeDTO query = new QueryDescribeDTO();
        query.attrs = uriInfo.getQueryParameters().getOrDefault("attrs", List.of());
        query.uri = new SensinactPath();
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO listProviders() {
        final QueryListDTO query = new QueryListDTO();
        query.uri = new SensinactPath();
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO describeProvider(final String providerId) {
        final QueryDescribeDTO query = new QueryDescribeDTO();
        query.uri = new SensinactPath(providerId);
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO listServices(final String providerId) {
        final QueryListDTO query = new QueryListDTO();
        query.uri = new SensinactPath(providerId);
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO describeService(final String providerId, final String serviceName) {
        final QueryDescribeDTO query = new QueryDescribeDTO();
        query.uri = new SensinactPath(providerId, serviceName);
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO listResources(final String providerId, final String serviceName) {
        final QueryListDTO query = new QueryListDTO();
        query.uri = new SensinactPath(providerId, serviceName);
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO describeResource(final String providerId, final String serviceName, final String rcName) {
        final QueryDescribeDTO query = new QueryDescribeDTO();
        query.uri = new SensinactPath(providerId, serviceName, rcName);
        injectFilter(query);
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO resourceGet(final String providerId, final String serviceName, final String rcName,
            final boolean includeMetadata) {
        final QueryGetDTO query = new QueryGetDTO();
        query.uri = new SensinactPath(providerId, serviceName, rcName);
        query.includeMetadata = includeMetadata;
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO getSnapshot(final boolean includeMetadata, List<ResourceSelector> filter) {
        final QuerySnapshotDTO query = new QuerySnapshotDTO();
        query.uri = new SensinactPath();
        query.filter = filter;
        query.includeMetadata = includeMetadata;
        return handleQuery(query);
    }

    @Override
    public void watchSnapshots(String filter, String filterLanguage, SseEventSink eventSink) {
        if(filter == null || filter.isBlank()) {
            throw new BadRequestException("A filter must be supplied");
        }
        // Create a new session, specific to this SSE connection
        final SensiNactSession sseSession = prepareSSESession(eventSink);

        ICriterion criterion;
        try {
            criterion = getQueryHandler().parseFilter(filter,
                    filterLanguage == null ? RESOURCE_SELECTOR_FILTER : filterLanguage);
        } catch (StatusException e) {
            ErrorResultDTO errorResult = e.toErrorResult();
            throw new WebApplicationException(Response.status(e.statusCode)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(errorResult).build());
        }

        MultivaluedMap<String,String> queryParameters = uriInfo.getQueryParameters(true);
        List<SnapshotLinkOption> parsed = queryParameters
                .getOrDefault("linkOption", List.of(FULL.name())).stream()
                .map(SnapshotLinkOption::valueOf).toList();
        boolean includeMetadata = Optional.ofNullable(queryParameters.getFirst("includeMetadata"))
                    .map(Boolean::parseBoolean)
                    .orElse(Boolean.TRUE).booleanValue();
        final Consumer<SnapshotUpdate> handler = update -> {
            try {
                if (eventSink.isClosed()) {
                    // Event sink is already closed: expire the session
                    logger.debug("Expire SSE session, as the event sink is closed");
                    sseSession.expire();
                    return;
                }

                IQueryHandler queryHandler = getQueryHandler();
                Function<ProviderSnapshot, SnapshotProviderDTO> mapper = ps -> queryHandler.toSnapshotProviderDTO(ps, parsed, includeMetadata);

                eventSink.send(sse.newEventBuilder().name("update").mediaType(MediaType.APPLICATION_JSON_TYPE)
                            .data(new SnapshotUpdateNotificationDTO(
                                    update.arriving().entrySet().stream().collect(toMap(Entry::getKey, e -> mapper.apply(e.getValue()))),
                                    update.modified().entrySet().stream().collect(toMap(Entry::getKey, e -> mapper.apply(e.getValue()))),
                                    update.departing())).build());
            } catch (Exception ex) {
                logger.error("Error sending resource data notification SSE event. Closing connection and session.", ex);
                sseSession.expire();
                eventSink.close();
            }
        };

        // Register the listener
        sseSession.subscribe(criterion, handler);
    }

    /**
     * Extract the new value to set to a resource according to the given arguments
     *
     * @param parameters Given parameters
     * @return The new value
     * @throws IllegalArgumentException Invalid argument value or number of
     *                                  arguments
     */
    private Object extractSetValue(final List<AccessMethodCallParameterDTO> parameters) {
        if (parameters == null || parameters.isEmpty() || parameters.size() > 2) {
            throw new IllegalArgumentException("Only 1 or 2 arguments are accepted");
        }

        Object newValue = null;
        if (parameters.size() == 2) {
            boolean gotValue = false;
            for (final AccessMethodCallParameterDTO param : parameters) {
                if ("attributeName".equals(param.name)) {
                    if (!"value".equals(param.value)) {
                        throw new IllegalArgumentException("Only the resource value can be set");
                    }
                } else if ("value".equals(param.name)) {
                    newValue = param.value;
                    gotValue = true;
                } else {
                    throw new IllegalArgumentException("Unsupported argument: " + param.name);
                }
            }

            if (!gotValue) {
                throw new IllegalArgumentException("No value given");
            }
        } else {
            // Value only
            newValue = parameters.get(0).value;
        }

        return newValue;
    }

    @Override
    public AbstractResultDTO resourceSet(final String providerId, final String serviceName, final String rcName,
            final WrappedAccessMethodCallParametersDTO parameters) {

        final QuerySetDTO query = new QuerySetDTO();
        query.uri = new SensinactPath(providerId, serviceName, rcName);
        query.value = extractSetValue(parameters.parameters);
        return handleQuery(query);
    }

    private Map<String, Object> extractActParams(final List<Entry<String, Class<?>>> actMethodArgumentsTypes,
            final List<AccessMethodCallParameterDTO> parameters) {
        final Map<String, Object> params = new HashMap<>();

        boolean named = false;
        boolean indexed = false;
        for (final AccessMethodCallParameterDTO param : parameters) {
            String name;
            try {
                int givenIdx = Integer.parseInt(param.name);
                // Reject named arguments if one of name is indexed
                if (named) {
                    throw new IllegalArgumentException("Cannot mix positional and named arguments");
                }
                indexed = true;
                if (givenIdx < 0 || givenIdx >= actMethodArgumentsTypes.size()) {
                    throw new IllegalArgumentException("Given argument index is out of bounds: " + givenIdx);
                }
                name = actMethodArgumentsTypes.get(givenIdx).getKey();
            } catch (NumberFormatException e) {
                if (indexed) {
                    throw new IllegalArgumentException("Cannot mix positional and named arguments");
                }
                name = param.name;
            }

            if (params.containsKey(name)) {
                throw new IllegalArgumentException("Trying to overwrite given argument: " + name);
            }
            params.put(param.name, param.value);
        }

        return params;
    }

    @Override
    public AbstractResultDTO resourceAct(final String providerId, final String serviceName, final String rcName,
            final WrappedAccessMethodCallParametersDTO parameters) {

        final SensinactPath path = new SensinactPath(providerId, serviceName, rcName);
        final ResourceShortDescription rcDesc;
        try {
            rcDesc = getSession().describeResourceShort(providerId, serviceName, rcName);
        } catch (Throwable t) {
            // Thrown before the query handler: answer the same error it gives for the other operations (403 when
            // the action may not be described, 500 for an expired session or a failing authorization engine)
            if (t instanceof NotPermittedException) {
                // A routine refusal: no stack trace, so that probing hidden actions cannot flood the log
                logger.debug("Action {} refused: {}", path.toUri(), t.getMessage());
            } else {
                logger.error("Error describing the action {}: {}", path.toUri(), t.getMessage(), t);
            }
            final ErrorResultDTO error = new ErrorResultDTO(t);
            error.uri = path.toUri();
            return error;
        }
        if (rcDesc == null) {
            // Unknown resource
            final ErrorResultDTO error = new ErrorResultDTO();
            error.statusCode = 404;
            error.error = "Resource not found";
            error.uri = path.toUri();
            return error;
        }

        final List<Entry<String, Class<?>>> actMethodArgumentsTypes = rcDesc.actMethodArgumentsTypes;

        final QueryActDTO query = new QueryActDTO();
        query.uri = path;
        query.parameters = extractActParams(actMethodArgumentsTypes, parameters.parameters);
        return handleQuery(query);
    }

    @Override
    public void watchResource(String providerId, String serviceName, String rcName, SseEventSink eventSink) {
        // Create a new session, specific to this SSE connection
        final SensiNactSession sseSession = prepareSSESession(eventSink);

        // TODO replace this with a single-level wildcard when typed events permits it
        Predicate<ResourceNotification> filter = e -> providerId.equals(e.provider()) &&
                serviceName.equals(e.service()) && rcName.equals(e.resource());

        final ClientDataListener cdl = (t, e) -> {
            try {
                if (eventSink.isClosed()) {
                    // Event sink is already closed: expire the session
                    logger.debug("Expire SSE session, as the event sink is closed");
                    sseSession.expire();
                    return;
                }

                if (filter.test(e)) {
                    eventSink.send(sse.newEventBuilder().name("data").mediaType(MediaType.APPLICATION_JSON_TYPE)
                            .data(new ResourceDataNotificationDTO(e)).build());
                }
            } catch (Exception ex) {
                logger.error("Error sending resource data notification SSE event. Closing connection and session.", ex);
                sseSession.expire();
                eventSink.close();
            }
        };

        final ClientLifecycleListener cll = (t, e) -> {
            try {
                if (eventSink.isClosed()) {
                    // Event sink is already closed: expire the session
                    logger.debug("Expire SSE session, as the event sink is closed");
                    sseSession.expire();
                    return;
                }
                if (filter.test(e)) {
                    eventSink.send(sse.newEventBuilder().name("lifecycle").mediaType(MediaType.APPLICATION_JSON_TYPE)
                            .data(new ResourceLifecycleNotificationDTO(e)).build());
                }
            } catch (Exception ex) {
                logger.error("Error sending resource data notification SSE event. Closing connection and session.", ex);
                sseSession.expire();
                eventSink.close();
            }
        };

        ProviderSnapshot provider = null;
        try {
            provider = sseSession.providerSnapshot(providerId, EnumSet.noneOf(SnapshotOption.class));
        } catch (Exception e)  {
            // Just swallow it
        }
        String topic = provider == null ? "*" : String.format("%s/%s/%s/%s", provider.getModelName(),
                providerId, serviceName, rcName);
        // Register the listener
        // TODO use single level wildcard final String topic = String.join("/",
        // providerId, serviceName, rcName);
        sseSession.addListener(List.of(topic), cdl, null, cll, null);
    }

    @Override
    public AbstractResultDTO linkProvider(String providerId, String childId) {
        return doLinkOrUnlink(providerId, childId, ADD);
    }

    private AbstractResultDTO doLinkOrUnlink(String providerId, String childId, LinkAction action) {
        final QueryLinkDTO query = new QueryLinkDTO();
        query.uri = new SensinactPath(providerId);
        query.child = childId;
        query.action = action;
        return handleQuery(query);
    }

    @Override
    public AbstractResultDTO unlinkProvider(String providerId, String childId) {
        return doLinkOrUnlink(providerId, childId, REMOVE);
    }

    @Override
    public AbstractResultDTO setProvider(String providerId, WrappedAccessMethodCallParametersDTO parameters) {
        final QuerySetDTO query = new QuerySetDTO();
        query.uri = new SensinactPath(providerId);
        query.value = extractSetValue(parameters.parameters);
        return handleQuery(query);
    }
}
