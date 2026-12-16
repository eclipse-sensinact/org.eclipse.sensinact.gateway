/*********************************************************************
* Copyright (c) 2023 Contributors to the Eclipse Foundation.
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

import java.util.Collection;
import java.util.List;

import org.eclipse.sensinact.core.authorization.SensinactUser;

/**
 * Provides informations about a user of a northbound provider
 */
public interface UserInfo extends SensinactUser {

    /**
     * Unique anonymous user
     */
    public static final UserInfo ANONYMOUS = new AnonymousUser();
}

class AnonymousUser implements UserInfo {

    @Override
    public String getUserId() {
        return "<ANONYMOUS>";
    }

    @Override
    public Collection<String> getGroups() {
        return List.of(ANONYMOUS_GROUP);
    }

    @Override
    public boolean isAnonymous() {
        return true;
    }

    @Override
    public boolean isAuthenticated() {
        return false;
    }
}
