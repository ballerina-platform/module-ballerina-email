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

import io.ballerina.runtime.api.creators.ErrorCreator;
import io.ballerina.runtime.api.creators.ValueCreator;
import io.ballerina.runtime.api.utils.StringUtils;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.observability.ObservabilityConstants;
import io.ballerina.runtime.observability.ObserverContext;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.EOFException;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import javax.mail.FolderClosedException;
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.StoreClosedException;
import javax.mail.internet.MimeMessage;

/**
 * Tests the parts of the email observability that do not need a mail server.
 */
public class EmailObservabilityTest {

    private static final String TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    private static EmailEventObserver listener() {
        return new EmailEventObserver(true, EmailObservabilityConstants.PROTOCOL_IMAP,
                EmailObservabilityConstants.TYPE_LISTENER, "Imap.Example.COM ", 993L);
    }

    @Test
    public void testServerTags() {
        EmailEventObserver observer = listener();
        Assert.assertEquals(observer.getServerAddress(), "imap.example.com");
        Assert.assertEquals(observer.getServerPort(), "993");
        Assert.assertEquals(observer.getProtocol(), "imap");
        Assert.assertTrue(observer.isListener());
    }

    @Test
    public void testHandlerNameFollowsAttachedService() {
        EmailEventObserver observer = listener();
        Assert.assertEquals(observer.handlerName(), "none");
        observer.handlerAttached(true);
        Assert.assertEquals(observer.handlerName(), EmailObservabilityConstants.HANDLER_ON_MESSAGE);
        EmailEventObserver client = new EmailEventObserver(true, EmailObservabilityConstants.PROTOCOL_IMAP,
                EmailObservabilityConstants.TYPE_CLIENT, "imap.example.com", 993L);
        client.handlerAttached(true);
        Assert.assertEquals(client.handlerName(), "none");
    }

    @Test
    public void testCanonicalHost() {
        Assert.assertEquals(EmailEventObserver.canonicalHost("[::1]"), "::1");
        Assert.assertEquals(EmailEventObserver.canonicalHost(""), "none");
        Assert.assertEquals(EmailEventObserver.canonicalHost(null), "none");
    }

    @Test
    public void testPort() {
        Assert.assertEquals(EmailEventObserver.port(465L), "465");
        Assert.assertEquals(EmailEventObserver.port(110), "110");
        Assert.assertEquals(EmailEventObserver.port(0L), "none");
        Assert.assertEquals(EmailEventObserver.port(null), "none");
    }

    @Test
    public void testErrorType() {
        Assert.assertEquals(EmailEventObserver.errorType(null), "none");
        Assert.assertEquals(EmailEventObserver.errorType(new Object()), "none");
        Assert.assertEquals(EmailEventObserver.errorType(new MessagingException("failed")), "MessagingException");
        Assert.assertEquals(EmailEventObserver.errorType(new IllegalStateException()), "IllegalStateException");
    }

    @Test
    public void testConnectionErrors() {
        Assert.assertTrue(EmailEventObserver.isConnectionError(new StoreClosedException(null, "closed")));
        Assert.assertTrue(EmailEventObserver.isConnectionError(
                new MessagingException("connect failed", new ConnectException("refused"))));
        Assert.assertTrue(EmailEventObserver.isConnectionError(new IllegalStateException("Not connected")));
        Assert.assertFalse(EmailEventObserver.isConnectionError(new MessagingException("bad message")));
        Assert.assertFalse(EmailEventObserver.isConnectionError(null));
    }

    @Test
    public void testLinkState() {
        EmailEventObserver observer = listener();
        Assert.assertFalse(observer.isLinkUp());
        observer.linkState(true);
        Assert.assertTrue(observer.isLinkUp());
        // A failure that is not a connection error leaves the link up
        observer.failed(new MessagingException("bad message"));
        Assert.assertTrue(observer.isLinkUp());
        observer.failed(new MessagingException("lost", new SocketException("reset")));
        Assert.assertFalse(observer.isLinkUp());
        observer.linkState(true);
        Assert.assertTrue(observer.isLinkUp());
        observer.closed();
        Assert.assertFalse(observer.isLinkUp());
        // A closed client never comes back up
        observer.linkState(true);
        Assert.assertFalse(observer.isLinkUp());
    }

    @Test
    public void testTraceHeaders() {
        Assert.assertTrue(EmailDelivery.traceHeadersOf(null, "a=b", "k=v").isEmpty());
        Map<String, String> traceContext = EmailDelivery.traceHeadersOf(" " + TRACEPARENT + " ", "vendor=1", null);
        Assert.assertEquals(traceContext.get("traceparent"), TRACEPARENT);
        Assert.assertEquals(traceContext.get("tracestate"), "vendor=1");
        Assert.assertFalse(traceContext.containsKey("baggage"));
    }

    @Test
    public void testDeliveryOfEmail() throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setHeader("traceparent", TRACEPARENT);
        message.setHeader("Baggage", "user=1");
        message.setHeader("Message-ID", "<1234@example.com>");
        message.setSentDate(new Date(1767261600000L));
        message.setText("hello");
        EmailDelivery delivery = EmailDelivery.of(message, null);
        Assert.assertEquals(delivery.getTraceContext().get("traceparent"), TRACEPARENT);
        // Header names are case-insensitive
        Assert.assertEquals(delivery.getTraceContext().get("baggage"), "user=1");
        // The Message-ID can carry a user name, so it is never a tag
        Assert.assertFalse(delivery.getSpanTags().containsKey("event.id"));
        Assert.assertEquals(delivery.getSpanTags().get("event.created"), "1767261600000");
        Assert.assertTrue(delivery.linkAttributes().isEmpty());
        Assert.assertNull(delivery.getFolder());
    }

    @Test
    public void testDeliveryOfEmailWithoutTraceContext() throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setText("hello");
        EmailDelivery delivery = EmailDelivery.of(message, null);
        Assert.assertTrue(delivery.getTraceContext().isEmpty());
        Assert.assertFalse(delivery.getSpanTags().containsKey("event.id"));
    }

    @Test
    public void testHandlerContextCarriesTraceContext() throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setHeader("traceparent", TRACEPARENT);
        message.setText("hello");
        EmailDeliveryObserverContext context = new EmailDeliveryObserverContext(listener(),
                EmailDelivery.of(message, null), EmailObservabilityConstants.HANDLER_ON_MESSAGE);
        Object traceProperties = context.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES);
        Assert.assertTrue(traceProperties instanceof Map);
        Assert.assertEquals(((Map<?, ?>) traceProperties).get("traceparent"), TRACEPARENT);
    }

    @Test
    public void testHandlerContextWithoutDelivery() {
        EmailDeliveryObserverContext context = new EmailDeliveryObserverContext(listener(), null,
                EmailObservabilityConstants.HANDLER_ON_MESSAGE);
        Assert.assertNull(context.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES));
    }

    @Test
    public void testStandardSpanTags() {
        Map<String, String> tags = EmailTracingUtil.standardSpanTags(listener(), "INBOX");
        Assert.assertEquals(tags.get("server.address"), "imap.example.com");
        Assert.assertEquals(tags.get("destination.name"), "INBOX");
        Assert.assertEquals(tags.get("destination.kind"), "queue");
        Assert.assertEquals(tags.get("event.type"), "message");
        Assert.assertFalse(EmailTracingUtil.standardSpanTags(listener(), null).containsKey("destination.name"));
    }

    @Test
    public void testDisabledObserver() {
        EmailEventObserver observer = EmailEventObserver.of(null);
        // Records nothing and never fails
        observer.received("INBOX", null);
        observer.dispatched("INBOX", false);
        observer.settled("INBOX", true);
        observer.published(true, 10);
        observer.polled("INBOX", System.nanoTime(), null);
        observer.handlerAttached(true);
        Assert.assertEquals(observer.handlerName(), "none");
        observer.linkState(true);
        Assert.assertFalse(observer.isLinkUp());
        Assert.assertEquals(EmailTracingUtil.sizeOf(null), -1);
    }

    @Test
    public void testAsListenerKeepsTheServer() {
        BObject client = objectWithNativeData();
        // A client without an observer has nothing to give a listener
        EmailEventObserver.asListener(client, true);
        Assert.assertNull(client.getNativeData("EmailEventObserver"));

        EmailEventObserver clientObserver = EmailEventObserver.attach(client, EmailObservabilityConstants.PROTOCOL_IMAP,
                EmailObservabilityConstants.TYPE_CLIENT, "Imap.Example.com", 993L);
        Assert.assertSame(EmailEventObserver.of(client), clientObserver);
        Assert.assertFalse(clientObserver.isListener());

        EmailEventObserver.asListener(client, true);
        EmailEventObserver listenerObserver = EmailEventObserver.of(client);
        Assert.assertNotSame(listenerObserver, clientObserver);
        Assert.assertTrue(listenerObserver.isListener());
        Assert.assertEquals(listenerObserver.getProtocol(), "imap");
        Assert.assertEquals(listenerObserver.getServerAddress(), "imap.example.com");
        Assert.assertEquals(listenerObserver.getServerPort(), "993");

        // A listener observer is kept as it is
        EmailEventObserver.asListener(client, false);
        Assert.assertSame(EmailEventObserver.of(client), listenerObserver);
    }

    // A client object that only keeps native data, as the Ballerina client object does
    private static BObject objectWithNativeData() {
        Map<String, Object> nativeData = new HashMap<>();
        return (BObject) Proxy.newProxyInstance(EmailObservabilityTest.class.getClassLoader(),
                new Class<?>[]{BObject.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getNativeData" -> args != null && args.length == 1 ? nativeData.get(args[0]) : null;
                    case "addNativeData" -> nativeData.put((String) args[0], args[1]);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @Test
    public void testMoreConnectionErrors() {
        Assert.assertTrue(EmailEventObserver.isConnectionError(new FolderClosedException(null)));
        Assert.assertTrue(EmailEventObserver.isConnectionError(new SocketTimeoutException()));
        Assert.assertTrue(EmailEventObserver.isConnectionError(new UnknownHostException()));
        Assert.assertTrue(EmailEventObserver.isConnectionError(new EOFException()));
        // Matched by name, as the JavaMail and IAP classes are not exported
        Assert.assertTrue(EmailEventObserver.isConnectionError(new MessagingException("failed",
                new ConnectionException())));
        Assert.assertTrue(EmailEventObserver.isConnectionError(new MailConnectException()));
        Assert.assertFalse(EmailEventObserver.isConnectionError(new IllegalStateException()));
        Assert.assertFalse(EmailEventObserver.isConnectionError(new IllegalStateException("Folder is closed")));
        // Causes are followed ten levels deep at most
        Throwable deep = new SocketException("reset");
        for (int i = 0; i < 10; i++) {
            deep = new MessagingException("level " + i, (Exception) deep);
        }
        Assert.assertFalse(EmailEventObserver.isConnectionError(deep));
    }

    @Test
    public void testErrorTypeOfBallerinaAndAnonymousErrors() {
        Assert.assertEquals(EmailEventObserver.errorType(ErrorCreator.createError(StringUtils.fromString("failed"))),
                "error");
        Assert.assertEquals(EmailEventObserver.errorType(new RuntimeException() { }), "_OTHER");
    }

    @Test
    public void testPortAndHostEdgeCases() {
        Assert.assertEquals(EmailEventObserver.port("2525"), "2525");
        Assert.assertEquals(EmailEventObserver.port(-1L), "none");
        Assert.assertEquals(EmailEventObserver.canonicalHost("  "), "none");
        Assert.assertEquals(EmailEventObserver.canonicalHost(" Mail.Example.com"), "mail.example.com");
        // Only a fully bracketed IPv6 address loses its brackets
        Assert.assertEquals(EmailEventObserver.canonicalHost("[::1"), "[::1");
    }

    @Test
    public void testSizeOfMessage() throws Exception {
        Assert.assertEquals(EmailEventObserver.sizeOf(null), 0);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setText("hello");
        Assert.assertEquals(EmailEventObserver.sizeOf(message), 0);
        MimeMessage failing = new MimeMessage(Session.getInstance(new Properties())) {
            @Override
            public int getSize() throws MessagingException {
                throw new MessagingException("no size");
            }
        };
        Assert.assertEquals(EmailEventObserver.sizeOf(failing), 0);
    }

    @Test
    public void testEnabledObserverWithMetricsOff() {
        // Metrics are off outside a Ballerina program, so the observer records nothing and never fails
        EmailEventObserver observer = listener();
        observer.handlerAttached(true);
        observer.received("INBOX", null);
        observer.dispatched("INBOX", true);
        observer.dispatched("INBOX", false);
        observer.settled("INBOX", true);
        observer.settled("INBOX", false);
        observer.polled("INBOX", System.nanoTime(), null);
        observer.polled("INBOX", System.nanoTime(), new MessagingException("failed"));
        EmailEventObserver client = new EmailEventObserver(true, EmailObservabilityConstants.PROTOCOL_SMTP,
                EmailObservabilityConstants.TYPE_CLIENT, "smtp.example.com", 25L);
        client.published(true, 10);
        client.published(false, 0);
        client.received(null, null);
        Assert.assertFalse(client.isListener());
        // Closing twice is a no-op
        client.closed();
        client.closed();
        Assert.assertFalse(client.isLinkUp());
    }

    @Test
    public void testObserverOfObjectWithoutObserver() {
        Assert.assertNotNull(EmailEventObserver.of(null));
        // Nothing to give a listener observer
        EmailEventObserver.asListener(null, true);
        listener().attachTo(null);
        Assert.assertFalse(EmailEventObserver.of(null).isListener());
    }

    @Test
    public void testTagRuntimeContext() {
        EmailEventObserver observer = listener();
        observer.tagRuntimeContext(null, "INBOX");
        ObserverContext context = new ObserverContext();
        observer.tagRuntimeContext(context, "INBOX");
        Assert.assertEquals(context.getTag("module").getValue(), "email");
        Assert.assertEquals(context.getTag("protocol").getValue(), "imap");
        Assert.assertEquals(context.getTag("type").getValue(), "listener");
        Assert.assertEquals(context.getTag("destination.template").getValue(), "INBOX");
        Assert.assertNull(context.getTag("destination.name"));
        ObserverContext withoutFolder = new ObserverContext();
        observer.tagRuntimeContext(withoutFolder, "");
        Assert.assertEquals(withoutFolder.getTag("destination.template").getValue(), "none");
        // Observability is off outside a Ballerina program
        Assert.assertNull(observer.tagRuntimeCall(null, "INBOX"));
    }

    @Test
    public void testTracingWithoutSpan() throws Exception {
        EmailEventObserver observer = listener();
        Assert.assertNull(EmailTracingUtil.startCall(null, observer, "INBOX"));
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setText("hello");
        EmailTracingUtil.injectTraceContext(null, message);
        EmailTracingUtil.injectTraceContext(new ObserverContext(), message);
        Assert.assertNull(message.getHeader("traceparent"));
        EmailTracingUtil.tracePublish(null, 10);
        EmailTracingUtil.traceReceive(null, null);
        Assert.assertNull(EmailTracingUtil.createHandlerContext(observer, null, "onMessage", "INBOX"));
        // Encoding the email again is skipped while observability is off
        Assert.assertEquals(EmailTracingUtil.sizeOf(message), -1);
    }

    @Test
    public void testDeliveryOfRecord() throws Exception {
        Assert.assertNull(EmailDelivery.from(null));
        Assert.assertNull(EmailDelivery.from("not a record"));
        var email = ValueCreator.createMapValue();
        Assert.assertNull(EmailDelivery.from(email));
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setHeader("traceparent", TRACEPARENT);
        message.setText("hello");
        // Nothing is kept while observability is off
        EmailDelivery.attach(message, null, email);
        EmailDelivery.attach(null, null, email);
        EmailDelivery.attach(message, null, null);
        Assert.assertNull(EmailDelivery.from(email));
        email.addNativeData("EmailDelivery", EmailDelivery.of(message, null));
        Assert.assertEquals(EmailDelivery.from(email).getTraceContext().get("traceparent"), TRACEPARENT);
    }

    @Test
    public void testLinkAttributesCarryPosition() {
        EmailDelivery delivery = new EmailDelivery("INBOX", Map.of("traceparent", TRACEPARENT),
                Map.of("event.position", "7", "event.size", "120"));
        Assert.assertEquals(delivery.linkAttributes(), Map.of("event.position", "7"));
        Assert.assertEquals(delivery.getFolder(), "INBOX");
    }

    @Test
    public void testTraceHeadersWithBaggage() {
        Map<String, String> traceContext = EmailDelivery.traceHeadersOf(TRACEPARENT, " ", " user=1 ");
        Assert.assertFalse(traceContext.containsKey("tracestate"));
        Assert.assertEquals(traceContext.get("baggage"), "user=1");
        Assert.assertTrue(EmailDelivery.traceHeadersOf(" ", null, null).isEmpty());
    }

    @Test
    public void testHandlerContextTagsItsSpan() {
        EmailDelivery delivery = new EmailDelivery("INBOX", Map.of(), Map.of("event.position", "7"));
        EmailDeliveryObserverContext context = new EmailDeliveryObserverContext(listener(), delivery,
                EmailObservabilityConstants.HANDLER_ON_MESSAGE);
        // An email without a trace context starts a new trace
        Assert.assertNull(context.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES));
        context.setSpan(null);
        Assert.assertNull(context.getSpan());
    }

    @Test
    public void testEventObserverContextTags() {
        EmailEventObserverContext context = new EmailEventObserverContext("imap", "client", null, null, null, null);
        Assert.assertEquals(context.getTag("server.address").getValue(), "none");
        Assert.assertEquals(context.getTag("server.port").getValue(), "none");
        Assert.assertEquals(context.getTag("destination.template").getValue(), "none");
        Assert.assertEquals(context.getTag("destination.kind").getValue(), "none");
        EmailEventObserverContext withFolder = new EmailEventObserverContext("imap", "client", "h", "1", "INBOX",
                "queue");
        Assert.assertEquals(withFolder.getTag("destination.template").getValue(), "INBOX");
        Assert.assertEquals(withFolder.getTag("destination.kind").getValue(), "queue");
    }

    @Test
    public void testStandardSpanTagsWithEmptyFolder() {
        // A call with an empty folder has no destination
        Assert.assertEquals(EmailTracingUtil.standardSpanTags(listener(), ""), Map.of(
                "server.address", "imap.example.com", "server.port", "993", "event.type", "message"));
    }

    @Test
    public void testTraceHeadersWithTraceState() {
        Map<String, String> traceContext = EmailDelivery.traceHeadersOf(" " + TRACEPARENT + " ", " vendor=email ",
                null);
        Assert.assertEquals(traceContext, Map.of("traceparent", TRACEPARENT, "tracestate", "vendor=email"));
        // A blank baggage is left out
        Assert.assertEquals(EmailDelivery.traceHeadersOf(TRACEPARENT, null, "  "), Map.of("traceparent", TRACEPARENT));
        Assert.assertTrue(EmailDelivery.traceHeadersOf(null, "vendor=email", "user=1").isEmpty());
    }

    @Test
    public void testLinkAttributesWithoutPosition() {
        EmailDelivery delivery = new EmailDelivery(null, Map.of("traceparent", TRACEPARENT),
                Map.of("event.size", "120"));
        Assert.assertTrue(delivery.linkAttributes().isEmpty());
        Assert.assertNull(delivery.getFolder());
    }

    @Test
    public void testDeliveryOfMessage() throws Exception {
        Date received = new Date(1700000000000L);
        // A message with a size, no sent date and a received date, as a mail server reports it
        MimeMessage stored = new MimeMessage(Session.getInstance(new Properties())) {
            @Override
            public int getSize() {
                return 120;
            }

            @Override
            public Date getReceivedDate() {
                return received;
            }
        };
        stored.setHeader("traceparent", TRACEPARENT);
        stored.setHeader("tracestate", "vendor=email");
        stored.setHeader("baggage", "user=1");
        EmailDelivery delivery = EmailDelivery.of(stored, null);
        Assert.assertEquals(delivery.getSpanTags(), Map.of("event.size", "120",
                "event.created", String.valueOf(received.getTime())));
        Assert.assertEquals(delivery.getTraceContext(), Map.of("traceparent", TRACEPARENT,
                "tracestate", "vendor=email", "baggage", "user=1"));
        // Without a folder there is no destination
        Assert.assertNull(delivery.getFolder());

        // A message without a size or a date has no event-scoped tags
        MimeMessage bare = new MimeMessage(Session.getInstance(new Properties())) {
            @Override
            public int getSize() {
                return -1;
            }
        };
        EmailDelivery bareDelivery = EmailDelivery.of(bare, null);
        Assert.assertTrue(bareDelivery.getSpanTags().isEmpty());
        Assert.assertTrue(bareDelivery.getTraceContext().isEmpty());
    }

    @Test
    public void testHandlerContextOfDelivery() {
        // A handler without an email, such as onError, is tagged with the server and handler only
        EmailDeliveryObserverContext withoutDelivery = new EmailDeliveryObserverContext(listener(), null, "onError");
        Assert.assertNull(withoutDelivery.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES));

        // The handler span continues the sender's trace
        EmailDelivery traced = new EmailDelivery("INBOX", Map.of("traceparent", TRACEPARENT), Map.of());
        EmailDeliveryObserverContext context = new EmailDeliveryObserverContext(listener(), traced,
                EmailObservabilityConstants.HANDLER_ON_MESSAGE);
        Assert.assertEquals(context.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES),
                Map.of("traceparent", TRACEPARENT));
    }

    @Test
    public void testEventObserverContextWithEmptyDestination() {
        EmailEventObserverContext context = new EmailEventObserverContext("imap", "client", "h", "1", "", null);
        Assert.assertEquals(context.getTag("destination.template").getValue(), "none");
        Assert.assertEquals(context.getTag("destination.kind").getValue(), "none");
    }

    @Test
    public void testTagRuntimeContextWithoutFolder() {
        ObserverContext context = new ObserverContext();
        listener().tagRuntimeContext(context, null);
        Assert.assertEquals(context.getTag("destination.template").getValue(), "none");
    }

    // Named like com.sun.mail.iap.ConnectionException
    private static final class ConnectionException extends Exception {
    }

    // Named like com.sun.mail.util.MailConnectException
    private static final class MailConnectException extends MessagingException {
    }
}
