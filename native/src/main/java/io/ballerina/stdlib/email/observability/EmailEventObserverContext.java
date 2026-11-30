/*
 * Copyright (c) 2026, WSO2 LLC. (https://www.wso2.com).
 *
 * WSO2 LLC. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.email.observability;

import io.ballerina.runtime.observability.ObserverContext;

import static io.ballerina.stdlib.email.observability.EmailObservabilityConstants.NONE;

/**
 * Observer context of the {@code event_*} metrics, with the identity and server tags set.
 *
 * @since 2.15.0
 */
class EmailEventObserverContext extends ObserverContext {

    EmailEventObserverContext(String protocol, String type, String serverAddress, String serverPort) {
        addTag(EmailObservabilityConstants.TAG_MODULE, EmailObservabilityConstants.MODULE_EMAIL);
        addTag(EmailObservabilityConstants.TAG_PROTOCOL, protocol);
        addTag(EmailObservabilityConstants.TAG_TYPE, type);
        addTag(EmailObservabilityConstants.TAG_SERVER_ADDRESS, serverAddress != null ? serverAddress : NONE);
        addTag(EmailObservabilityConstants.TAG_SERVER_PORT, serverPort != null ? serverPort : NONE);
    }

    EmailEventObserverContext(String protocol, String type, String serverAddress, String serverPort,
                              String destination, String destinationKind) {
        this(protocol, type, serverAddress, serverPort);
        addTag(EmailObservabilityConstants.TAG_DESTINATION_TEMPLATE,
                destination != null && !destination.isEmpty() ? destination : NONE);
        addTag(EmailObservabilityConstants.TAG_DESTINATION_KIND, destinationKind != null ? destinationKind : NONE);
    }
}
