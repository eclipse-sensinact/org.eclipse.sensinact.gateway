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
package org.eclipse.sensinact.core.annotation.verb;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A parameter annotation used to indicate that the user calling an action
 * should be passed to the {@link ACT} method. The type of the annotated
 * parameter must be
 * <code>org.eclipse.sensinact.core.authorization.SensinactUser</code>.
 * <p>
 * The value is <code>null</code> when the user is anonymous, or when the action
 * is called without a user. It must therefore never be handled as a privileged
 * user. It is never read from the parameters given by the caller of the action.
 * <p>
 * Some northbound providers can't list the groups of their users, for example
 * when a REST user is authenticated by a servlet or JAX-RS filter. The user then
 * has no group and <code>isMemberOfGroup()</code> returns <code>false</code>:
 * the groups must be read from its principal.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface UserParam {
}
