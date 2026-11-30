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

import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.observability.ObserveUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.mail.Folder;
import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.UIDFolder;

/**
 * The trace context and span tags of a received email, kept on its message record for the receive or handler span.
 *
 * @since 2.15.0
 */
public final class EmailDelivery {

    private static final Logger log = LoggerFactory.getLogger(EmailDelivery.class);
    private static final String NATIVE_DATA_KEY = "EmailDelivery";
    static final List<String> TRACE_HEADERS = List.of(EmailObservabilityConstants.TRACEPARENT, "tracestate",
            "baggage");

    private final String folder;
    private final Map<String, String> traceContext;
    private final Map<String, String> spanTags;

    EmailDelivery(String folder, Map<String, String> traceContext, Map<String, String> spanTags) {
        this.folder = folder;
        this.traceContext = Map.copyOf(traceContext);
        this.spanTags = Map.copyOf(spanTags);
    }

    public static void attach(Message message, Folder folder, BMap<?, ?> record) {
        if (message == null || record == null || !ObserveUtils.isObservabilityEnabled()) {
            return;
        }
        try {
            record.addNativeData(NATIVE_DATA_KEY, of(message, folder));
        } catch (Throwable t) {
            log.debug("Failed to read the trace context of an email", t);
        }
    }

    static EmailDelivery from(Object email) {
        if (email instanceof BMap<?, ?> record) {
            Object delivery = record.getNativeData(NATIVE_DATA_KEY);
            return delivery instanceof EmailDelivery emailDelivery ? emailDelivery : null;
        }
        return null;
    }

    static EmailDelivery of(Message message, Folder folder) throws MessagingException {
        Map<String, String> traceContext = traceHeadersOf(header(message, EmailObservabilityConstants.TRACEPARENT),
                header(message, TRACE_HEADERS.get(1)), header(message, TRACE_HEADERS.get(2)));
        Map<String, String> tags = new HashMap<>();
        int size = message.getSize();
        if (size >= 0) {
            tags.put(EmailObservabilityConstants.TAG_EVENT_SIZE, String.valueOf(size));
        }
        Date created = message.getSentDate();
        if (created == null) {
            created = message.getReceivedDate();
        }
        if (created != null) {
            tags.put(EmailObservabilityConstants.TAG_EVENT_CREATED, String.valueOf(created.getTime()));
        }
        // An IMAP UID only grows within a folder, so it is the message's position; POP3 has no ordered id
        if (folder instanceof UIDFolder uidFolder) {
            long uid = uidFolder.getUID(message);
            if (uid > 0) {
                tags.put(EmailObservabilityConstants.TAG_EVENT_POSITION, String.valueOf(uid));
            }
        }
        String folderName = folder == null ? null : folder.getFullName();
        if (folderName != null && !folderName.isEmpty()) {
            tags.put(EmailObservabilityConstants.TAG_DESTINATION_NAME, folderName);
        }
        return new EmailDelivery(folderName, traceContext, tags);
    }

    // Empty without a traceparent, as tracestate and baggage mean nothing on their own
    static Map<String, String> traceHeadersOf(String traceparent, String tracestate, String baggage) {
        Map<String, String> traceContext = new HashMap<>();
        if (traceparent == null || traceparent.isBlank()) {
            return traceContext;
        }
        traceContext.put(EmailObservabilityConstants.TRACEPARENT, traceparent.trim());
        if (tracestate != null && !tracestate.isBlank()) {
            traceContext.put(TRACE_HEADERS.get(1), tracestate.trim());
        }
        if (baggage != null && !baggage.isBlank()) {
            traceContext.put(TRACE_HEADERS.get(2), baggage.trim());
        }
        return traceContext;
    }

    private static String header(Message message, String name) throws MessagingException {
        String[] values = message.getHeader(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    String getFolder() {
        return folder;
    }

    Map<String, String> getTraceContext() {
        return traceContext;
    }

    Map<String, String> getSpanTags() {
        return spanTags;
    }

    Map<String, String> linkAttributes() {
        Map<String, String> attributes = new HashMap<>();
        String position = spanTags.get(EmailObservabilityConstants.TAG_EVENT_POSITION);
        if (position != null) {
            attributes.put(EmailObservabilityConstants.TAG_EVENT_POSITION, position);
        }
        return attributes;
    }
}
