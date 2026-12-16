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
package org.eclipse.sensinact.core.authorization;

import java.security.Principal;
import java.util.Collection;

/**
 * Provides informations about a user
 */
public interface SensinactUser {

    /**
     * Name of the anonymous group
     */
    public static final String ANONYMOUS_GROUP = "anonymous";

    /**
     * Returns the user ID
     *
     * @return the user ID
     */
    public String getUserId();

    /**
     * Returns the list of groups the user is a member of
     */
    public Collection<String> getGroups();

    /**
     * Checks if the user is a member of the given group.
     *
     * Implementations should try to cache this information
     *
     * @param group Group name
     * @return True if the user is a member of the given group
     */
    default public boolean isMemberOfGroup(String group) {
        final Collection<String> groups = getGroups();
        return groups != null && groups.contains(group);
    }

    /**
     * Checks if the user is a member of all of the given groups. This method allows
     * to avoid calling {@link #isMemberOfGroup(String)} for each individual group
     * when it becomes expensive due to the underlying authorization/authentication
     * provider.
     *
     * This method returns false if the given collection is empty.
     *
     * @param groups Collection of group names
     * @return True if the user is a member of all of the given groups
     */
    default public boolean isMemberOfAllGroups(Collection<String> groups) {
        return !groups.isEmpty() && groups.stream().allMatch(this::isMemberOfGroup);
    }

    /**
     * Checks if the user is a member of any of the given groups. This method allows
     * to avoid calling {@link #isMemberOfGroup(String)} for each individual group
     * when it becomes expensive due to the underlying authorization/authentication
     * provider.
     *
     * This method returns false if the given collection is empty.
     *
     * @param groups Collection of group names
     * @return True if the user is a member of one of the given groups
     */
    default public boolean isMemberOfAnyGroup(Collection<String> groups) {
        return !groups.isEmpty() && groups.stream().anyMatch(this::isMemberOfGroup);
    }

    /**
     * Indicates if the user is anonymous, i.e. not authenticated
     *
     * @return true if the user is anonymous
     */
    default boolean isAnonymous() {
        return !isAuthenticated();
    }

    /**
     * Indicates if the user is authenticated, i.e. not anonymous
     *
     * @return true if the user is authenticated
     */
    boolean isAuthenticated();

    /**
     * Returns the principal this user is read from, which may give more details
     * such as the claims of a token
     *
     * @return the principal, or <code>null</code> if there is none or if it can't
     *         be read at the time of the call
     */
    default Principal getPrincipal() {
        return this instanceof Principal p ? p : null;
    }
}
