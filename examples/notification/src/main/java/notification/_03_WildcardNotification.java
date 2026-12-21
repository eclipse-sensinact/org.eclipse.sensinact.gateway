/*********************************************************************
* Copyright (c) 2022 Contributors to the Eclipse Foundation.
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
package notification;

import org.eclipse.sensinact.core.notification.ResourceDataNotification;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.typedevent.TypedEventHandler;
import org.osgi.service.typedevent.propertytypes.EventTopics;

/**
 * This component only listens to the data events of resources named
 * "temperature". Topics have the form DATA/model/provider/service/resource.
 * <p>
 * The "+" wildcard matches exactly one whole segment and can be used in any
 * position, whereas "*" matches all remaining segments and can only be the last
 * one. Names containing characters that are not valid in a topic segment must
 * be escaped, e.g. with TopicUtils.escapeTopicPart(name, false).
 */
@Component
@EventTopics("DATA/+/+/+/temperature") // Any model, provider and service
public class _03_WildcardNotification implements TypedEventHandler<ResourceDataNotification> {

    /**
     * Method called when a typed event with a matching topic is received
     *
     * @param topic Event topic
     * @param event Received data event
     */
    @Override
    public void notify(String topic, ResourceDataNotification event) {
        // TODO Auto-generated method stub
    }
}
