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
import io.ballerina.runtime.api.utils.TypeUtils;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.observability.ObserveUtils;
import io.ballerina.runtime.observability.ObserverContext;

import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

import javax.mail.FolderClosedException;
import javax.mail.Message;
import javax.mail.StoreClosedException;

import static io.ballerina.stdlib.email.observability.EmailObservabilityConstants.NONE;

/**
 * Records the {@code event_*} metrics of one IMAP, POP3 or SMTP client, or of the internal client a listener reads
 * through. It is kept on the Ballerina client object as native data.
 *
 * @since 2.15.0
 */
public final class EmailEventObserver {

    private static final String NATIVE_DATA_KEY = "EmailEventObserver";
    private static final EmailEventObserver DISABLED = new EmailEventObserver(false,
            EmailObservabilityConstants.PROTOCOL_SMTP, EmailObservabilityConstants.TYPE_CLIENT, null, null);

    private enum LinkState { NEW, UP, DOWN, CLOSED }

    private final boolean enabled;
    private final String protocol;
    private final String type;
    private final String serverAddress;
    private final String serverPort;

    private LinkState linkState = LinkState.NEW;
    private volatile boolean handlerAttached;

    EmailEventObserver(boolean enabled, String protocol, String type, String host, Object port) {
        this.enabled = enabled;
        this.protocol = protocol;
        this.type = type;
        this.serverAddress = canonicalHost(host);
        this.serverPort = port(port);
    }

    /**
     * Creates an observer and attaches it to the client object, closing the one attached before.
     */
    public static EmailEventObserver attach(BObject object, String protocol, String type, String host,
                                            Object port) {
        EmailEventObserver observer = new EmailEventObserver(ObserveUtils.isMetricsEnabled(), protocol, type, host,
                port);
        observer.attachTo(object);
        observer.registerLink();
        return observer;
    }

    /**
     * Replaces the observer attached to the client object with this one, closing the earlier one.
     */
    public void attachTo(BObject object) {
        if (object != null) {
            of(object).closed();
            object.addNativeData(NATIVE_DATA_KEY, this);
        }
    }

    /**
     * Gives the client object a listener observer for the same server, keeping its connection and its link.
     */
    public static void asListener(BObject object, boolean connected) {
        EmailEventObserver current = of(object);
        if (current == DISABLED || current.isListener()) {
            return;
        }
        attach(object, current.protocol, EmailObservabilityConstants.TYPE_LISTENER, current.serverAddress,
                current.serverPort).linkState(connected);
    }

    /**
     * Returns the observer attached to the client object, or one that records nothing.
     */
    public static EmailEventObserver of(BObject object) {
        Object observer = object == null ? null : object.getNativeData(NATIVE_DATA_KEY);
        return observer instanceof EmailEventObserver emailEventObserver ? emailEventObserver : DISABLED;
    }

    String getProtocol() {
        return protocol;
    }

    String getServerAddress() {
        return serverAddress;
    }

    String getServerPort() {
        return serverPort;
    }

    boolean isListener() {
        return EmailObservabilityConstants.TYPE_LISTENER.equals(type);
    }

    // A listener with no service has chosen no handler, so its events are settled with none
    String handlerName() {
        return isListener() && handlerAttached ? EmailObservabilityConstants.HANDLER_ON_MESSAGE : NONE;
    }

    /**
     * Records whether a service is attached to the listener this observer reads for.
     */
    public void handlerAttached(boolean attached) {
        if (enabled) {
            handlerAttached = attached;
        }
    }

    // SMTP recipients are unbounded and personal, so a send has no destination
    private String destinationKind(String folder) {
        return folder == null ? NONE : EmailObservabilityConstants.DESTINATION_KIND_FOLDER;
    }

    public void published(boolean success, long bytes) {
        if (!enabled) {
            return;
        }
        EmailMetricsUtil.reportEventStage(destinationContext(null), EmailObservabilityConstants.STAGE_PUBLISHED,
                success ? EmailObservabilityConstants.OUTCOME_SUCCESS : EmailObservabilityConstants.OUTCOME_FAILURE,
                NONE, NONE, 1);
        if (success) {
            EmailMetricsUtil.reportBytesTransferred(destinationContext(null),
                    EmailObservabilityConstants.DIRECTION_OUTBOUND, bytes);
        }
    }

    // A listener counts the event in dispatched(), once it knows whether a service takes it
    public void received(String folder, Message message) {
        if (!enabled) {
            return;
        }
        if (!isListener()) {
            EmailMetricsUtil.reportEventStage(destinationContext(folder), EmailObservabilityConstants.STAGE_RECEIVED,
                    EmailObservabilityConstants.OUTCOME_SUCCESS, NONE, NONE, 1);
        }
        EmailMetricsUtil.reportBytesTransferred(destinationContext(folder),
                EmailObservabilityConstants.DIRECTION_INBOUND, sizeOf(message));
    }

    public void dispatched(String folder, boolean handled) {
        if (!enabled) {
            return;
        }
        EmailMetricsUtil.reportEventStage(destinationContext(folder), EmailObservabilityConstants.STAGE_RECEIVED,
                handled ? EmailObservabilityConstants.OUTCOME_SUCCESS : EmailObservabilityConstants.OUTCOME_SKIPPED,
                handled ? NONE : EmailObservabilityConstants.REASON_NO_HANDLER_MATCHED, NONE, 1);
    }

    static long sizeOf(Message message) {
        try {
            return message == null ? 0 : Math.max(0, message.getSize());
        } catch (Exception e) {
            return 0;
        }
    }

    // A message whose flag could not be set stays unseen and is read again, so it is released
    public void settled(String folder, boolean flagged) {
        if (!enabled) {
            return;
        }
        EmailMetricsUtil.reportEventStage(destinationContext(folder), EmailObservabilityConstants.STAGE_SETTLED,
                flagged ? EmailObservabilityConstants.OUTCOME_ACCEPTED : EmailObservabilityConstants.OUTCOME_RELEASED,
                flagged ? NONE : EmailObservabilityConstants.REASON_ACK_FAILED, handlerName(), 1);
    }

    public void polled(String folder, long startNanos, Object result) {
        if (!enabled) {
            return;
        }
        EmailMetricsUtil.reportInternalOperationDuration(destinationContext(folder),
                EmailObservabilityConstants.OPERATION_POLL, errorType(result),
                (System.nanoTime() - startNanos) / 1_000_000_000.0);
    }

    public synchronized void linkState(boolean up) {
        if (!enabled || linkState == LinkState.CLOSED) {
            return;
        }
        if (up && linkState != LinkState.UP) {
            EmailMetricsUtil.reportLinksActive(context(), 1);
            linkState = LinkState.UP;
        } else if (!up && linkState == LinkState.UP) {
            EmailMetricsUtil.reportLinksActive(context(), -1);
            linkState = LinkState.DOWN;
        }
    }

    public void failed(Throwable error) {
        if (isConnectionError(error)) {
            linkState(false);
        }
    }

    public synchronized void closed() {
        if (!enabled || linkState == LinkState.CLOSED) {
            return;
        }
        if (linkState == LinkState.UP) {
            EmailMetricsUtil.reportLinksActive(context(), -1);
        }
        linkState = LinkState.CLOSED;
    }

    synchronized boolean isLinkUp() {
        return linkState == LinkState.UP;
    }

    // SMTP connects for each send, so it has no lasting link
    private void registerLink() {
        if (enabled && !EmailObservabilityConstants.PROTOCOL_SMTP.equals(protocol)) {
            EmailMetricsUtil.reportLinksActive(context(), 0);
        }
    }

    private EmailEventObserverContext context() {
        return new EmailEventObserverContext(protocol, type, serverAddress, serverPort);
    }

    private EmailEventObserverContext destinationContext(String folder) {
        return new EmailEventObserverContext(protocol, type, serverAddress, serverPort, folder,
                destinationKind(folder));
    }

    // Tags the runtime's own metrics of a client call or handler run so they filter like the event_* metrics
    void tagRuntimeContext(ObserverContext context, String folder) {
        if (context == null) {
            return;
        }
        context.addTag(EmailObservabilityConstants.TAG_MODULE, EmailObservabilityConstants.MODULE_EMAIL);
        context.addTag(EmailObservabilityConstants.TAG_PROTOCOL, protocol);
        context.addTag(EmailObservabilityConstants.TAG_TYPE, type);
        context.addTag(EmailObservabilityConstants.TAG_DESTINATION_TEMPLATE,
                folder == null || folder.isEmpty() ? NONE : folder);
        String instanceUrl = EmailMetricsUtil.getInstanceUrl();
        if (instanceUrl != null) {
            context.addTag(EmailObservabilityConstants.TAG_INSTANCE_URL, instanceUrl);
        }
    }

    ObserverContext tagRuntimeCall(Environment env, String folder) {
        if (!ObserveUtils.isObservabilityEnabled()) {
            return null;
        }
        try {
            ObserverContext context = ObserveUtils.getObserverContextOfCurrentFrame(env);
            tagRuntimeContext(context, folder);
            return context;
        } catch (Throwable t) {
            return null;
        }
    }

    static String errorType(Object result) {
        if (result instanceof BError bError) {
            String name = TypeUtils.getType(bError).getName();
            return name == null || name.isEmpty() ? EmailObservabilityConstants.OTHER_ERROR : name;
        }
        if (result instanceof Throwable error) {
            String name = error.getClass().getSimpleName();
            return name.isEmpty() ? EmailObservabilityConstants.OTHER_ERROR : name;
        }
        return NONE;
    }

    static boolean isConnectionError(Throwable error) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < 10; depth++) {
            if (cause instanceof StoreClosedException || cause instanceof FolderClosedException
                    || cause instanceof SocketException || cause instanceof SocketTimeoutException
                    || cause instanceof UnknownHostException || cause instanceof EOFException) {
                return true;
            }
            // com.sun.mail.util.MailConnectException and com.sun.mail.iap.ConnectionException
            String name = cause.getClass().getSimpleName();
            if ("MailConnectException".equals(name) || "ConnectionException".equals(name)) {
                return true;
            }
            if (cause instanceof IllegalStateException && cause.getMessage() != null
                    && cause.getMessage().toLowerCase(Locale.ROOT).contains("not connected")) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    static String canonicalHost(String host) {
        if (host == null || host.isBlank()) {
            return NONE;
        }
        String canonical = host.trim().toLowerCase(Locale.ROOT);
        if (canonical.startsWith("[") && canonical.endsWith("]")) {
            canonical = canonical.substring(1, canonical.length() - 1);
        }
        return canonical;
    }

    static String port(Object port) {
        if (port instanceof Long || port instanceof Integer) {
            long value = ((Number) port).longValue();
            return value > 0 ? String.valueOf(value) : NONE;
        }
        return port == null ? NONE : String.valueOf(port);
    }
}
