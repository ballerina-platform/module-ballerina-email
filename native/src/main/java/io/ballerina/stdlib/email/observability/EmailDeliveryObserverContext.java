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

import io.ballerina.runtime.observability.ObservabilityConstants;
import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.runtime.observability.tracer.BSpan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * Observer context of a listener handler run. It makes the handler span a child of the span that sent the email, and
 * tags the span with the email when the runtime attaches it.
 *
 * @since 2.15.0
 */
class EmailDeliveryObserverContext extends ObserverContext {

    private static final Logger log = LoggerFactory.getLogger(EmailDeliveryObserverContext.class);

    private final Map<String, String> spanTags;

    EmailDeliveryObserverContext(EmailEventObserver observer, EmailDelivery delivery, String handlerName) {
        this.spanTags = EmailTracingUtil.standardSpanTags(observer, delivery == null ? null : delivery.getFolder());
        spanTags.put(EmailObservabilityConstants.TAG_HANDLER_NAME, handlerName);
        if (delivery == null) {
            return;
        }
        spanTags.putAll(delivery.getSpanTags());
        if (!delivery.getTraceContext().isEmpty()) {
            addProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES, new HashMap<>(delivery.getTraceContext()));
        }
    }

    @Override
    public void setSpan(BSpan span) {
        super.setSpan(span);
        if (span == null) {
            return;
        }
        try {
            span.addTags(spanTags);
        } catch (Throwable t) {
            log.debug("Failed to tag an email handler span", t);
        }
    }
}
