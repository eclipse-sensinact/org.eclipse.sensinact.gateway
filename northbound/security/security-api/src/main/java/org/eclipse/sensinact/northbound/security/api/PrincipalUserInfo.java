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
package org.eclipse.sensinact.northbound.security.api;

import java.security.Principal;

/**
 * A user that is described by the {@link Principal} of a northbound security
 * layer that sensiNact does not know, such as a servlet or JAX-RS filter. It
 * lets an {@link AuthorizationEngine} read the groups, roles or tokens from the
 * principal itself, which {@link UserInfo} does not carry.
 */
public interface PrincipalUserInfo extends UserInfo {

    /**
     * Returns the principal this user is read from.
     *
     * @return the principal, or <code>null</code> when it can't be read at the
     *         time of the call, for instance outside of the request that
     *         authenticated it
     */
    Principal getPrincipal();
}
