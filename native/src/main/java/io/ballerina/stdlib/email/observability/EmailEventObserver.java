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
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    // Clients with the same server and folder share the backlog series, so only the last one to close removes them
    private static final Object BACKLOG_OWNERS_LOCK = new Object();
    private static final Map<String, Integer> BACKLOG_OWNERS = new HashMap<>();

    private enum LinkState { NEW, UP, DOWN, CLOSED }

    private final boolean enabled;
    private final String protocol;
    private final String type;
    private final String serverAddress;
    private final String serverPort;
    private final Instant createdAt = Instant.now();

    private LinkState linkState = LinkState.NEW;

    // Per folder: the arrival of the oldest message not taken yet, or the start of the last read that emptied it
    private final Map<String, Instant> pendingSince = new ConcurrentHashMap<>();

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
        if (object != null) {
            of(object).closed();
            object.addNativeData(NATIVE_DATA_KEY, observer);
        }
        observer.registerLink();
        return observer;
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

    private String handlerName() {
        return isListener() ? EmailObservabilityConstants.HANDLER_ON_MESSAGE : NONE;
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

    // POP3 has no received date, so the sent date stands in
    public Date arrivalOf(Message message) {
        if (!enabled || message == null) {
            return null;
        }
        try {
            Date received = message.getReceivedDate();
            return received != null ? received : message.getSentDate();
        } catch (Exception e) {
            return null;
        }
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

    // Synchronized with closed(), so a read that ends after the close cannot bring back the series it removed
    public synchronized void backlog(String folder, int remaining, Date oldestRemaining, Instant readStart) {
        if (!enabled || linkState == LinkState.CLOSED) {
            return;
        }
        double age = backlog(folder, remaining, oldestRemaining == null ? null : oldestRemaining.toInstant(),
                readStart, Instant.now());
        if (!isTracked(folder)) {
            return;
        }
        EmailMetricsUtil.reportBacklog(destinationContext(folder), Math.max(0, remaining));
        EmailMetricsUtil.reportBacklogAge(folderContext(folder), age);
    }

    // The cursor did not move, so its age keeps growing while reads fail
    public synchronized void readFailed(String folder) {
        if (!enabled || linkState == LinkState.CLOSED) {
            return;
        }
        track(folder, null);
        if (!isTracked(folder)) {
            return;
        }
        EmailMetricsUtil.reportBacklogAge(folderContext(folder), backlogAge(folder, Instant.now()));
    }

    double backlog(String folder, int remaining, Instant oldestRemaining, Instant readStart, Instant now) {
        Instant since = remaining > 0 && oldestRemaining != null ? oldestRemaining : readStart;
        track(folder, since);
        return remaining > 0 ? secondsBetween(since, now) : 0;
    }

    double backlogAge(String folder, Instant now) {
        return secondsBetween(pendingSince.getOrDefault(folder, createdAt), now);
    }

    // A folder past the limit gets no series, as closed() removes only the tracked ones
    boolean isTracked(String folder) {
        return pendingSince.containsKey(folder);
    }

    // A null time keeps the folder's cursor, or starts it at the observer's creation
    private void track(String folder, Instant since) {
        if (pendingSince.size() >= EmailObservabilityConstants.MAX_TRACKED_FOLDERS
                && !pendingSince.containsKey(folder)) {
            return;
        }
        Instant previous = since == null ? pendingSince.putIfAbsent(folder, createdAt)
                : pendingSince.put(folder, since);
        if (previous == null && enabled) {
            synchronized (BACKLOG_OWNERS_LOCK) {
                BACKLOG_OWNERS.merge(backlogKey(folder), 1, Integer::sum);
            }
        }
    }

    // Returns whether this was the last owner of the folder's backlog series
    private boolean releaseBacklog(String folder) {
        synchronized (BACKLOG_OWNERS_LOCK) {
            Integer owners = BACKLOG_OWNERS.computeIfPresent(backlogKey(folder),
                    (key, count) -> count > 1 ? count - 1 : null);
            return owners == null;
        }
    }

    int backlogOwners(String folder) {
        synchronized (BACKLOG_OWNERS_LOCK) {
            return BACKLOG_OWNERS.getOrDefault(backlogKey(folder), 0);
        }
    }

    private String backlogKey(String folder) {
        return String.join("|", protocol, type, serverAddress, serverPort, folder);
    }

    private static double secondsBetween(Instant from, Instant to) {
        return Math.max(0, Duration.between(from, to).toMillis() / 1000.0);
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
        for (String folder : pendingSince.keySet()) {
            if (releaseBacklog(folder)) {
                EmailMetricsUtil.removeBacklog(destinationContext(folder), folderContext(folder));
            }
        }
        pendingSince.clear();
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

    private EmailEventObserverContext folderContext(String folder) {
        EmailEventObserverContext observerContext = context();
        observerContext.addTag(EmailObservabilityConstants.TAG_DESTINATION_TEMPLATE,
                folder == null || folder.isEmpty() ? NONE : folder);
        return observerContext;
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
