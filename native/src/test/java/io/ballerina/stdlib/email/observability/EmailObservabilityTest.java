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
import org.testng.Assert;
import org.testng.annotations.Test;

import java.net.ConnectException;
import java.net.SocketException;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Properties;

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
    public void testCursorAgeOfDrainedFolder() {
        EmailEventObserver observer = listener();
        Instant readStart = Instant.parse("2026-01-01T10:00:00Z");
        Assert.assertEquals(observer.backlog("INBOX", 0, null, readStart, readStart.plusSeconds(1)), 0.0);
        // Reads that fail afterwards leave the cursor where it was, so its age grows from the last drained read
        Assert.assertEquals(observer.backlogAge("INBOX", readStart.plusSeconds(90)), 90.0);
    }

    @Test
    public void testCursorAgeWithMessagesWaiting() {
        EmailEventObserver observer = listener();
        Instant arrived = Instant.parse("2026-01-01T09:58:00Z");
        Instant readStart = Instant.parse("2026-01-01T10:00:00Z");
        Assert.assertEquals(observer.backlog("INBOX", 3, arrived, readStart, readStart), 120.0);
        Assert.assertEquals(observer.backlogAge("INBOX", readStart.plusSeconds(60)), 180.0);
        // Once the folder is drained the age is zero again
        Assert.assertEquals(observer.backlog("INBOX", 0, null, readStart.plusSeconds(60),
                readStart.plusSeconds(60)), 0.0);
        // The cursor is kept per folder
        Assert.assertEquals(observer.backlog("Archive", 1, arrived, readStart, readStart), 120.0);
    }

    @Test
    public void testCursorResetOnClose() {
        EmailEventObserver observer = listener();
        Instant arrived = Instant.parse("2000-01-01T00:00:00Z");
        observer.backlog("INBOX", 1, arrived, arrived, arrived);
        observer.closed();
        Assert.assertTrue(observer.backlogAge("INBOX", Instant.now().plusSeconds(1)) < 60);
    }

    @Test
    public void testNoBacklogAfterClose() {
        EmailEventObserver observer = listener();
        observer.closed();
        // A read that ends after the close
        Instant arrived = Instant.parse("2000-01-01T00:00:00Z");
        observer.backlog("INBOX", 1, Date.from(arrived), arrived);
        observer.readFailed("Archive");
        Assert.assertFalse(observer.isTracked("INBOX"));
        Assert.assertFalse(observer.isTracked("Archive"));
    }

    @Test
    public void testSharedBacklogKeptUntilLastClose() {
        EmailEventObserver first = new EmailEventObserver(true, EmailObservabilityConstants.PROTOCOL_IMAP,
                EmailObservabilityConstants.TYPE_CLIENT, "shared.example.com", 993L);
        EmailEventObserver second = new EmailEventObserver(true, EmailObservabilityConstants.PROTOCOL_IMAP,
                EmailObservabilityConstants.TYPE_CLIENT, "Shared.Example.com", 993L);
        Instant readStart = Instant.parse("2026-01-01T10:00:00Z");
        first.backlog("INBOX", 0, null, readStart, readStart);
        first.backlog("INBOX", 1, readStart, readStart, readStart);
        second.readFailed("INBOX");
        Assert.assertEquals(second.backlogOwners("INBOX"), 2);
        first.closed();
        Assert.assertEquals(second.backlogOwners("INBOX"), 1);
        second.closed();
        Assert.assertEquals(second.backlogOwners("INBOX"), 0);
    }

    @Test
    public void testTrackedFolderLimit() {
        EmailEventObserver observer = listener();
        Instant readStart = Instant.parse("2026-01-01T10:00:00Z");
        for (int i = 0; i < EmailObservabilityConstants.MAX_TRACKED_FOLDERS; i++) {
            observer.backlog("folder" + i, 0, null, readStart, readStart);
        }
        observer.backlog("INBOX", 1, Date.from(readStart), readStart);
        observer.readFailed("Archive");
        Assert.assertFalse(observer.isTracked("INBOX"));
        Assert.assertFalse(observer.isTracked("Archive"));
        // A folder already tracked is still reported
        observer.readFailed("folder0");
        Assert.assertTrue(observer.isTracked("folder0"));
    }

    @Test
    public void testCursorAgeWithUnknownArrival() {
        EmailEventObserver observer = listener();
        Instant readStart = Instant.parse("2026-01-01T10:00:00Z");
        Assert.assertEquals(observer.backlog("INBOX", 2, null, readStart, readStart.plusSeconds(5)), 5.0);
        // An arrival time in the future, from a skewed clock, is not a negative age
        Assert.assertEquals(observer.backlog("INBOX", 1, readStart.plusSeconds(30), readStart, readStart), 0.0);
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
                EmailDelivery.of(message, null));
        Object traceProperties = context.getProperty(ObservabilityConstants.PROPERTY_TRACE_PROPERTIES);
        Assert.assertTrue(traceProperties instanceof Map);
        Assert.assertEquals(((Map<?, ?>) traceProperties).get("traceparent"), TRACEPARENT);
    }

    @Test
    public void testHandlerContextWithoutDelivery() {
        EmailDeliveryObserverContext context = new EmailDeliveryObserverContext(listener(), null);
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
        observer.readFailed("INBOX");
        observer.linkState(true);
        Assert.assertFalse(observer.isLinkUp());
        Assert.assertNull(observer.arrivalOf(null));
        Assert.assertEquals(EmailTracingUtil.sizeOf(null), -1);
    }
}
