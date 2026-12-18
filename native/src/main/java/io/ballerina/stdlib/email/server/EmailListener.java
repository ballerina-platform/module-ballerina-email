/*
 * Copyright (c) 2020, WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.email.server;

import io.ballerina.runtime.api.Runtime;
import io.ballerina.runtime.api.concurrent.StrandMetadata;
import io.ballerina.runtime.api.types.ObjectType;
import io.ballerina.runtime.api.utils.TypeUtils;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.observability.ObservabilityConstants;
import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.stdlib.email.observability.EmailEventObserver;
import io.ballerina.stdlib.email.observability.EmailTracingUtil;
import io.ballerina.stdlib.email.util.EmailConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static io.ballerina.stdlib.email.util.EmailConstants.ON_CLOSE;
import static io.ballerina.stdlib.email.util.EmailConstants.ON_ERROR;
import static io.ballerina.stdlib.email.util.EmailConstants.ON_MESSAGE;

/**
 * Email connector listener for Ballerina.
 *
 * @since 1.3.0
 */
public class EmailListener {

    private static final Logger log = LoggerFactory.getLogger(EmailListener.class);

    private final Runtime runtime;

    private Map<String, BObject> registeredServices = new HashMap<>();

    private volatile EmailEventObserver observer = EmailEventObserver.of(null);

    /**
     * Constructor for listener class for email.
     * @param runtime Current Ballerina runtime
     */
    public EmailListener(Runtime runtime) {
        this.runtime = runtime;
    }

    /**
     * Place an email in Ballerina when received.
     * @param emailEvent Email object to be received
     * @return If successful return true
     */
    public boolean onMessage(EmailEvent emailEvent) {
        Thread.startVirtualThread(() -> {
            Object email = emailEvent.getEmailObject();
            if (runtime != null) {
                Set<Map.Entry<String, BObject>> services = registeredServices.entrySet();
                observer.dispatched(EmailConstants.DEFAULT_STORE_LOCATION, !services.isEmpty());
                for (Map.Entry<String, BObject> service : services) {
                    callMethod(service.getValue(), ON_MESSAGE, email);
                }
            } else {
                log.error("Runtime should not be null.");
            }
        });
        return true;
    }

    /**
     * Place an error in Ballerina when received.
     * @param error Email object to be received
     */
    public void onError(Object error) {
        Thread.startVirtualThread(() -> {
            log.error(((BError) error).getMessage());
            if (runtime != null) {
                Set<Map.Entry<String, BObject>> services = registeredServices.entrySet();
                for (Map.Entry<String, BObject> service : services) {
                    callMethod(service.getValue(), ON_ERROR, error);
                }
            } else {
                log.error("Runtime should not be null.");
            }
        });
    }

    /**
     * Place an error in Ballerina if error has occurred while closing.
     * @param error Email object to be received
     */
    public void onClose(Object error) {
        Thread.startVirtualThread(() -> {
            if (error != null) {
                log.error(((BError) error).getMessage());
            }
            if (runtime != null) {
                Set<Map.Entry<String, BObject>> services = registeredServices.entrySet();
                for (Map.Entry<String, BObject> service : services) {
                    callMethod(service.getValue(), ON_CLOSE, error);
                }
            } else {
                log.error("Runtime should not be null.");
            }
        });
    }

    protected void addService(BObject service) {
        if (service != null) {
            ObjectType serviceType = (ObjectType) TypeUtils.getReferredType(TypeUtils.getType(service));
            if (serviceType != null && serviceType.getName() != null) {
                registeredServices.put(serviceType.getName(), service);
                observer.handlerAttached(true);
            }
        }
    }

    protected void setObserver(EmailEventObserver observer) {
        this.observer = observer;
        observer.handlerAttached(!registeredServices.isEmpty());
    }

    private void callMethod(BObject service, String methodName, Object args) {
        ObjectType serviceType = (ObjectType) TypeUtils.getReferredType(TypeUtils.getType(service));
        boolean isConcurrentSafe = serviceType.isIsolated() && serviceType.isIsolated(methodName);
        runtime.callMethod(service, methodName, new StrandMetadata(isConcurrentSafe, properties(methodName, args)),
                args);
    }

    private Map<String, Object> properties(String methodName, Object args) {
        ObserverContext observerContext = EmailTracingUtil.createHandlerContext(observer,
                ON_MESSAGE.equals(methodName) ? args : null, methodName, EmailConstants.DEFAULT_STORE_LOCATION);
        if (observerContext == null) {
            return null;
        }
        Map<String, Object> properties = new HashMap<>();
        properties.put(ObservabilityConstants.KEY_OBSERVER_CONTEXT, observerContext);
        return properties;
    }

}
