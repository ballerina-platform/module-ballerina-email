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

import io.ballerina.runtime.api.Environment;
import io.ballerina.runtime.observability.ObserveUtils;
import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.runtime.observability.tracer.BSpan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

import javax.mail.internet.MimeMessage;

/**
 * Tags the spans the runtime starts for email calls and handlers, and carries the trace context in email headers.
 *
 * @since 2.15.0
 */
public final class EmailTracingUtil {

    private static final Logger log = LoggerFactory.getLogger(EmailTracingUtil.class);

    private EmailTracingUtil() {
    }

    // Call before the call yields: the context belongs to the calling strand
    public static ObserverContext startCall(Environment env, EmailEventObserver observer, String folder) {
        ObserverContext context = observer.tagRuntimeCall(env, folder);
        BSpan span = spanOf(context);
        if (span != null) {
            try {
                span.addTags(standardSpanTags(observer, folder));
            } catch (Throwable t) {
                log.debug("Failed to tag an email call", t);
            }
        }
        return context;
    }

    // Headers the application set are kept
    public static void injectTraceContext(ObserverContext context, MimeMessage message) {
        BSpan span = spanOf(context);
        if (span == null || message == null) {
            return;
        }
        try {
            for (Map.Entry<String, String> header : span.extractContextAsHttpHeaders().entrySet()) {
                if (message.getHeader(header.getKey()) == null) {
                    message.setHeader(header.getKey(), header.getValue());
                }
            }
        } catch (Throwable t) {
            log.debug("Failed to inject the trace context into an email", t);
        }
    }

    public static void tracePublish(ObserverContext context, long size) {
        BSpan span = spanOf(context);
        if (span == null || size < 0) {
            return;
        }
        try {
            span.addTags(Map.of(EmailObservabilityConstants.TAG_EVENT_SIZE, String.valueOf(size)));
        } catch (Throwable t) {
            log.debug("Failed to trace an email send", t);
        }
    }

    // A link, not a parent, as the receive span already has its own parent
    public static void traceReceive(ObserverContext context, Object email) {
        BSpan span = spanOf(context);
        EmailDelivery delivery = EmailDelivery.from(email);
        if (span == null || delivery == null) {
            return;
        }
        try {
            span.addTags(delivery.getSpanTags());
            if (!delivery.getTraceContext().isEmpty()) {
                new EmailSpanLink(delivery.getTraceContext(), delivery.linkAttributes()).addTo(span);
            }
        } catch (Throwable t) {
            log.debug("Failed to trace an email receive", t);
        }
    }

    // The runtime starts the handler span from this context, as a child of the span that sent the email
    public static ObserverContext createHandlerContext(EmailEventObserver observer, Object email,
                                                       String handlerName, String folder) {
        if (!ObserveUtils.isObservabilityEnabled()) {
            return null;
        }
        try {
            ObserverContext context = ObserveUtils.isTracingEnabled()
                    ? new EmailDeliveryObserverContext(observer, EmailDelivery.from(email))
                    : new ObserverContext();
            observer.tagRuntimeContext(context, folder);
            context.addTag(EmailObservabilityConstants.TAG_HANDLER_NAME, handlerName);
            return context;
        } catch (Throwable t) {
            log.debug("Failed to create the observer context of an email handler", t);
            return null;
        }
    }

    static Map<String, String> standardSpanTags(EmailEventObserver observer, String folder) {
        Map<String, String> tags = new HashMap<>();
        tags.put(EmailObservabilityConstants.TAG_SERVER_ADDRESS, observer.getServerAddress());
        tags.put(EmailObservabilityConstants.TAG_SERVER_PORT, observer.getServerPort());
        if (folder != null && !folder.isEmpty()) {
            tags.put(EmailObservabilityConstants.TAG_DESTINATION_KIND,
                    EmailObservabilityConstants.DESTINATION_KIND_FOLDER);
            tags.put(EmailObservabilityConstants.TAG_DESTINATION_NAME, folder);
        }
        tags.put(EmailObservabilityConstants.TAG_EVENT_TYPE, EmailObservabilityConstants.EVENT_TYPE_MESSAGE);
        return tags;
    }

    // Encodes the email again, so only when observability is on
    public static long sizeOf(MimeMessage message) {
        if (message == null || !ObserveUtils.isObservabilityEnabled()) {
            return -1;
        }
        try {
            CountingOutputStream counter = new CountingOutputStream();
            message.writeTo(counter);
            return counter.count;
        } catch (Throwable t) {
            return -1;
        }
    }

    // Never creates a context: one without a span would become the parent of the next observed call and break it
    private static BSpan spanOf(ObserverContext context) {
        return context == null || !ObserveUtils.isTracingEnabled() ? null : context.getSpan();
    }

    private static final class CountingOutputStream extends OutputStream {

        private long count;

        @Override
        public void write(int b) {
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            count += len;
        }
    }
}
