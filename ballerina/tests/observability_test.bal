// Copyright (c) 2026 WSO2 LLC. (http://www.wso2.com).
//
// WSO2 LLC. licenses this file to you under the Apache License,
// Version 2.0 (the "License"); you may not use this file except
// in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

import ballerina/jballerina.java;
import ballerina/lang.runtime;
import ballerina/log;
import ballerina/observe;
import ballerina/observe.mockextension;
import ballerina/test;

// Observability is turned on for the tests in tests/Config.toml. These tests use their own mail server, ports and
// users, so the series and spans they check are their own: other tests use other ports.
// The mock tracer has no context propagator, so a send injects no traceparent and a handler span cannot continue the
// sender's trace here. The traced emails below are put in the mailbox with a traceparent of their own instead.

const string OBS_GROUP = "observability";
// Tests that read the mock tracer's spans. The mock tracer cannot return spans in a GraalVM native image, so the
// build leaves this group out of GraalVM test runs.
const string OBS_SPAN_GROUP = "observability-spans";

const string OBS_HOST = "127.0.0.1";
const int OBS_SMTP_PORT = 3725;
const int OBS_IMAP_PORT = 3743;
const int OBS_POP_PORT = 3710;
// Nothing listens on this port
const int OBS_CLOSED_PORT = 3799;
const string OBS_PASSWORD = "changeme";
const string OBS_FOLDER = "INBOX";

const string OBS_IMAP_SUBJECT = "Observed IMAP E-Mail";
const string OBS_POP_SUBJECT = "Observed POP E-Mail";
const string OBS_LISTENER_SUBJECT = "Observed Listener E-Mail";
const string OBS_IDLE_SUBJECT = "Observed Idle Listener E-Mail";
const string OBS_TRACED_SUBJECT = "Traced E-Mail";
const string OBS_TRACEPARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

// The tag keys of each event_* metric, from the observability design
final readonly & map<string[]> OBS_ALLOWED_TAG_KEYS = {
    "event_total": ["module", "protocol", "type", "server.address", "server.port", "destination.template",
        "destination.kind", "consumer.group", "destination.partition", "event.stage", "event.outcome",
        "event.outcome_reason", "handler.name", "event.type", "event.backfill"],
    "event_bytes_transferred_total": ["module", "protocol", "type", "server.address", "server.port",
        "destination.template", "destination.kind", "direction"],
    "event_internal_operation_duration_seconds": ["module", "protocol", "type", "server.address", "server.port",
        "destination.template", "destination.kind", "operation.type", "error.type"],
    "event_links_active": ["module", "protocol", "type", "server.address", "server.port", "destination.template",
        "link.kind"]
};

// Tags whose values are unbounded: spans only
final readonly & string[] OBS_EVENT_SCOPED_TAGS = ["event.id", "event.position", "event.created", "event.size",
    "destination.name"];

isolated function startObservabilityServer() returns error? = @java:Method {
    'class: "io.ballerina.stdlib.email.testutils.ObservabilityTestServer"
} external;

isolated function stopObservabilityServer() returns error? = @java:Method {
    'class: "io.ballerina.stdlib.email.testutils.ObservabilityTestServer"
} external;

isolated function deliverTracedEmail(string user, string subject, string traceparent) returns error? = @java:Method {
    'class: "io.ballerina.stdlib.email.testutils.ObservabilityTestServer"
} external;

@test:BeforeGroups {value: [OBS_GROUP]}
function beforeObservabilityTests() returns error? {
    check startObservabilityServer();
}

@test:AfterGroups {value: [OBS_GROUP]}
function afterObservabilityTests() returns error? {
    check stopObservabilityServer();
}

function obsServerTags(string protocol, string 'type, int port) returns map<string> => {
    "module": "email",
    "protocol": protocol,
    "type": 'type,
    "server.address": OBS_HOST,
    "server.port": port.toString()
};

function obsEventTags(string protocol, string 'type, int port, string stage, string outcome,
        string? folder = OBS_FOLDER, string handlerName = "none", string reason = "none") returns map<string> {
    map<string> tags = obsServerTags(protocol, 'type, port);
    tags["destination.template"] = folder ?: "none";
    tags["destination.kind"] = folder is () ? "none" : "queue";
    tags["consumer.group"] = "none";
    tags["destination.partition"] = "none";
    tags["event.stage"] = stage;
    tags["event.outcome"] = outcome;
    tags["event.outcome_reason"] = reason;
    tags["handler.name"] = handlerName;
    tags["event.type"] = "message";
    tags["event.backfill"] = "none";
    return tags;
}

function obsMetricValue(string name, map<string> tags) returns float {
    float total = 0;
    foreach observe:Metric metric in observe:getAllMetrics() {
        if metric.name != name || !obsHasTags(metric.tags, tags) {
            continue;
        }
        int|float value = metric.value;
        total += value is int ? <float>value : value;
    }
    return total;
}

function obsHasTags(map<string> actual, map<string> expected) returns boolean {
    foreach [string, string] [key, value] in expected.entries() {
        if actual[key] != value {
            return false;
        }
    }
    return true;
}

function obsFindMetrics(string name, map<string> tags) returns observe:Metric[] =>
    from observe:Metric metric in observe:getAllMetrics()
    where metric.name == name && obsHasTags(metric.tags, tags)
    select metric;

function obsEventCount(map<string> tags) returns int => <int>obsMetricValue("event_total", tags);

function obsBytes(string protocol, string 'type, int port, string direction) returns float {
    map<string> tags = obsServerTags(protocol, 'type, port);
    tags["direction"] = direction;
    return obsMetricValue("event_bytes_transferred_total", tags);
}

function obsLinks(string protocol, string 'type, int port) returns float {
    map<string> tags = obsServerTags(protocol, 'type, port);
    tags["link.kind"] = "connection";
    tags["destination.template"] = "none";
    return obsMetricValue("event_links_active", tags);
}

// Polls the condition every 100 ms for up to the given number of seconds
function obsWaitUntil(function () returns boolean condition, decimal timeoutSeconds = 30) returns boolean {
    int attempts = <int>(timeoutSeconds * 10);
    foreach int _ in 0 ..< attempts {
        if condition() {
            return true;
        }
        runtime:sleep(0.1);
    }
    return condition();
}

function obsSend(int port, string to, string subject) returns Error? {
    SmtpClient smtpClient = check new (OBS_HOST, clientConfig = {port, security: START_TLS_NEVER});
    return smtpClient->sendMessage({to, subject, body: "This is an observed e-mail.", 'from: "sender@localhost"});
}

// The mock tracer keeps the spans per service: calls made outside a service belong to the default service, and
// the runtime names the services of this package ballerina_email_svc_<N>
function obsSpans() returns mockextension:Span[] {
    mockextension:Span[] spans = mockextension:getFinishedSpans("Ballerina").clone();
    foreach int i in 0 ..< 100 {
        spans.push(...mockextension:getFinishedSpans(string `ballerina_email_svc_${i}`));
    }
    return spans;
}
@test:Config {groups: [OBS_GROUP]}
function testObservedSendAndImapReceive() returns error? {
    map<string> published = obsEventTags("smtp", "client", OBS_SMTP_PORT, "published", "success", ());
    int publishedBefore = obsEventCount(published);
    float outboundBefore = obsBytes("smtp", "client", OBS_SMTP_PORT, "outbound");

    check obsSend(OBS_SMTP_PORT, "obsimap@localhost", OBS_IMAP_SUBJECT);

    test:assertEquals(obsEventCount(published), publishedBefore + 1, "the send was not counted");
    test:assertTrue(obsBytes("smtp", "client", OBS_SMTP_PORT, "outbound") > outboundBefore,
            "the bytes of the send were not counted");
    // SMTP connects for each send, so it has no link
    test:assertEquals(obsFindMetrics("event_links_active", obsServerTags("smtp", "client", OBS_SMTP_PORT)).length(),
            0);
    // An email from a traced sender
    check deliverTracedEmail("obsimap", OBS_TRACED_SUBJECT, OBS_TRACEPARENT);

    float linksBefore = obsLinks("imap", "client", OBS_IMAP_PORT);
    map<string> received = obsEventTags("imap", "client", OBS_IMAP_PORT, "received", "success");
    map<string> settled = obsEventTags("imap", "client", OBS_IMAP_PORT, "settled", "accepted");
    int receivedBefore = obsEventCount(received);
    int settledBefore = obsEventCount(settled);
    float inboundBefore = obsBytes("imap", "client", OBS_IMAP_PORT, "inbound");

    ImapClient imapClient = check new (OBS_HOST, "obsimap", OBS_PASSWORD,
        {port: OBS_IMAP_PORT, security: START_TLS_NEVER});
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), linksBefore + 1.0, "the link is not up");

    Message? email = check imapClient->receiveMessage();
    if email is () {
        test:assertFail("the observed email was not received over IMAP");
    }
    test:assertEquals(email.subject, OBS_IMAP_SUBJECT);
    Message? traced = check imapClient->receiveMessage();
    if traced is () {
        test:assertFail("the traced email was not received over IMAP");
    }
    test:assertEquals(traced.subject, OBS_TRACED_SUBJECT);
    test:assertEquals(obsEventCount(received), receivedBefore + 2, "the receives were not counted");
    test:assertEquals(obsEventCount(settled), settledBefore + 2, "the emails were not settled");
    test:assertTrue(obsBytes("imap", "client", OBS_IMAP_PORT, "inbound") > inboundBefore,
            "the bytes of the receive were not counted");

    // An empty folder has no event to count
    Message? nothing = check imapClient->receiveMessage(timeout = 0);
    test:assertTrue(nothing is ());
    test:assertEquals(obsEventCount(received), receivedBefore + 2);

    // The runtime's own metrics of the client calls carry the client's tags, but no event-scoped tag
    map<string> runtimeTags = {"module": "email", "protocol": "imap", "type": "client",
        "destination.template": OBS_FOLDER};
    observe:Metric[] requests = obsFindMetrics("requests_total", runtimeTags);
    test:assertTrue(requests.length() > 0, "the runtime's metrics of receiveMessage are not tagged");
    foreach observe:Metric metric in requests {
        test:assertTrue(metric.tags.hasKey("host"));
        foreach string key in OBS_EVENT_SCOPED_TAGS {
            test:assertFalse(metric.tags.hasKey(key), key + " on requests_total");
        }
    }

    check imapClient->close();
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), linksBefore, "the link is still up after close");
    // A closed client never counts its link again
    check imapClient->close();
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), linksBefore);
}

@test:Config {groups: [OBS_GROUP, OBS_SPAN_GROUP], dependsOn: [testObservedSendAndImapReceive]}
function testObservedSendAndImapReceiveSpans() {
    mockextension:Span[] sends = obsSpans().filter(span => span.operationName == "ballerina/email/SmtpClient:sendMessage"
        && span.tags["server.port"] == OBS_SMTP_PORT.toString());
    // The other tests of the group may also have sent through this port by now
    test:assertTrue(sends.length() > 0, "no span of the send");
    foreach mockextension:Span send in sends {
        test:assertTrue(obsHasTags(send.tags, {"module": "email", "protocol": "smtp", "type": "client",
            "server.address": OBS_HOST, "destination.template": "none", "event.type": "message"}),
            "tags of the send span: " + send.tags.toString());
        test:assertTrue(int:fromString(send.tags["event.size"] ?: "") is int, "no event.size on the send span");
        // A send has no destination
        test:assertFalse(send.tags.hasKey("destination.name"));
    }

    mockextension:Span[] receives = obsSpans().filter(span => span.tags["server.port"] == OBS_IMAP_PORT.toString()
        && span.tags["type"] == "client" && span.tags["event.position"] is string);
    test:assertEquals(receives.length(), 2, "the receive spans of the emails");
    foreach mockextension:Span receive in receives {
        test:assertEquals(receive.operationName, "ballerina/email/ImapClient:receiveMessage");
        test:assertTrue(obsHasTags(receive.tags, {"module": "email", "protocol": "imap", "server.address": OBS_HOST,
            "destination.kind": "queue", "destination.name": OBS_FOLDER, "destination.template": OBS_FOLDER,
            "event.type": "message"}), "tags of the receive span: " + receive.tags.toString());
        test:assertTrue(receive.tags.hasKey("event.size"));
        test:assertTrue(receive.tags.hasKey("event.created"));
        // The sender's trace is linked, not made the parent: the receive span stays in the receiver's trace
        test:assertNotEquals(receive.traceId, "0af7651916cd43dd8448eb211c80319c");
    }
    // An IMAP UID only grows within a folder
    test:assertNotEquals(receives[0].tags["event.position"], receives[1].tags["event.position"]);
}

@test:Config {groups: [OBS_GROUP], dependsOn: [testObservedSendAndImapReceive]}
function testObservedPopReceive() returns error? {
    check obsSend(OBS_SMTP_PORT, "obspop@localhost", OBS_POP_SUBJECT);

    float linksBefore = obsLinks("pop3", "client", OBS_POP_PORT);
    map<string> received = obsEventTags("pop3", "client", OBS_POP_PORT, "received", "success");
    map<string> settled = obsEventTags("pop3", "client", OBS_POP_PORT, "settled", "accepted");
    int receivedBefore = obsEventCount(received);
    int settledBefore = obsEventCount(settled);

    PopClient popClient = check new (OBS_HOST, "obspop", OBS_PASSWORD, {port: OBS_POP_PORT, security: START_TLS_NEVER});
    test:assertEquals(obsLinks("pop3", "client", OBS_POP_PORT), linksBefore + 1.0, "the link is not up");
    Message? email = check popClient->receiveMessage();
    if email is () {
        test:assertFail("the observed email was not received over POP3");
    }
    test:assertEquals(email.subject, OBS_POP_SUBJECT);
    test:assertEquals(obsEventCount(received), receivedBefore + 1, "the receive was not counted");
    test:assertEquals(obsEventCount(settled), settledBefore + 1, "the email was not settled");
    test:assertTrue(obsBytes("pop3", "client", OBS_POP_PORT, "inbound") > 0.0);
    check popClient->close();
    test:assertEquals(obsLinks("pop3", "client", OBS_POP_PORT), linksBefore, "the link is still up after close");
}

@test:Config {groups: [OBS_GROUP, OBS_SPAN_GROUP], dependsOn: [testObservedPopReceive]}
function testObservedPopReceiveSpan() {
    mockextension:Span[] receives = obsSpans().filter(span => span.tags["server.port"] == OBS_POP_PORT.toString()
        && span.tags["destination.name"] == OBS_FOLDER);
    test:assertEquals(receives.length(), 1, "the receive span of the email");
    test:assertTrue(receives[0].tags.hasKey("event.size"));
    test:assertTrue(receives[0].tags.hasKey("event.created"));
    // POP3 has no ordered message id
    test:assertFalse(receives[0].tags.hasKey("event.position"));
}

isolated boolean obsListenerReceived = false;

Service obsListenerService = service object {
    remote function onMessage(Message email) {
        if email.subject == OBS_LISTENER_SUBJECT {
            lock {
                obsListenerReceived = true;
            }
        }
    }

    remote function onError(Error emailError) {
        log:printDebug("onError invoked", 'error = emailError);
    }

    remote function onClose(Error? closeError) {
        log:printDebug("onClose invoked", 'error = closeError);
    }
};

function obsListenerConfig(string username) returns ImapListenerConfiguration => {
    host: OBS_HOST,
    username,
    password: OBS_PASSWORD,
    pollingInterval: 1,
    port: OBS_IMAP_PORT,
    security: START_TLS_NEVER
};

function obsPollTags(string errorType) returns map<string> {
    map<string> tags = obsServerTags("imap", "listener", OBS_IMAP_PORT);
    tags["destination.template"] = OBS_FOLDER;
    tags["destination.kind"] = "queue";
    tags["operation.type"] = "poll";
    tags["error.type"] = errorType;
    return tags;
}

@test:Config {groups: [OBS_GROUP], dependsOn: [testObservedPopReceive]}
function testObservedListener() returns error? {
    float clientLinksBefore = obsLinks("imap", "client", OBS_IMAP_PORT);
    float listenerLinksBefore = obsLinks("imap", "listener", OBS_IMAP_PORT);
    map<string> received = obsEventTags("imap", "listener", OBS_IMAP_PORT, "received", "success");
    map<string> settled = obsEventTags("imap", "listener", OBS_IMAP_PORT, "settled", "accepted",
        handlerName = "onMessage");
    int receivedBefore = obsEventCount(received);
    int settledBefore = obsEventCount(settled);

    ImapListener obsListener = check new (obsListenerConfig("obslistener"));
    // The listener reads through a client of its own, which counts as the listener's link
    test:assertEquals(obsLinks("imap", "listener", OBS_IMAP_PORT), listenerLinksBefore + 1.0,
            "the listener's link is not up");
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), clientLinksBefore,
            "the listener's client counts as a client link");
    check obsListener.attach(obsListenerService);
    check obsListener.'start();

    check deliverTracedEmail("obslistener", OBS_LISTENER_SUBJECT, OBS_TRACEPARENT);
    test:assertTrue(obsWaitUntil(isolated function() returns boolean {
        lock {
            return obsListenerReceived;
        }
    }), "the listener did not receive the email");
    test:assertTrue(obsWaitUntil(() => obsEventCount(settled) == settledBefore + 1), "the email was not settled");
    test:assertEquals(obsEventCount(received), receivedBefore + 1, "the receive was not counted");
    test:assertTrue(obsBytes("imap", "listener", OBS_IMAP_PORT, "inbound") > 0.0);
    // Every poll is timed, including the ones that find nothing
    test:assertTrue(obsFindMetrics("event_internal_operation_duration_seconds", obsPollTags("none")).length() > 0,
            "the polls were not timed");

    // close() stops the polling job itself
    check obsListener.close();
    test:assertEquals(obsLinks("imap", "listener", OBS_IMAP_PORT), listenerLinksBefore,
            "the listener's link is still up after close");
    // A poll that still runs after close finds the connection closed: it is timed as failed, and the link stays down
    check obsListener.poll();
    test:assertTrue(obsFindMetrics("event_internal_operation_duration_seconds",
            obsPollTags("IllegalStateException")).length() > 0, "the poll after close was not timed");
    test:assertEquals(obsLinks("imap", "listener", OBS_IMAP_PORT), listenerLinksBefore,
            "the listener's link came back up after close");
}

@test:Config {groups: [OBS_GROUP, OBS_SPAN_GROUP], dependsOn: [testObservedListener]}
function testObservedListenerHandlerSpan() {
    mockextension:Span[] handlerSpans = obsSpans().filter(span => span.tags["handler.name"] == "onMessage"
        && span.tags["server.port"] == OBS_IMAP_PORT.toString());
    test:assertEquals(handlerSpans.length(), 1, "the handler span of the email");
    mockextension:Span handler = handlerSpans[0];
    test:assertTrue(obsHasTags(handler.tags, {"module": "email", "protocol": "imap", "type": "listener",
        "server.address": OBS_HOST, "destination.kind": "queue", "destination.name": OBS_FOLDER,
        "destination.template": OBS_FOLDER, "event.type": "message"}), "tags of the handler span: "
        + handler.tags.toString());
    test:assertTrue(handler.tags.hasKey("event.position"));
    test:assertTrue(handler.tags.hasKey("event.size"));
    test:assertTrue(handler.tags.hasKey("event.created"));
}

// A send that fails once the email is built is a failed event; a send that fails before has no event. The sends
// fail before they connect, so they use the port nothing listens on, and leave the spans of the other port alone.
@test:Config {groups: [OBS_GROUP], dependsOn: [testObservedSendAndImapReceive]}
function testObservedSendFailures() returns error? {
    map<string> failedSend = obsEventTags("smtp", "client", OBS_CLOSED_PORT, "published", "failure", ());
    map<string> published = obsEventTags("smtp", "client", OBS_CLOSED_PORT, "published", "success", ());
    int failedBefore = obsEventCount(failedSend);
    int publishedBefore = obsEventCount(published);
    float outboundBefore = obsBytes("smtp", "client", OBS_CLOSED_PORT, "outbound");

    // An email without a recipient is built, but cannot be sent
    SmtpClient smtpClient = check new (OBS_HOST, clientConfig = {port: OBS_CLOSED_PORT, security: START_TLS_NEVER});
    Error? noRecipient = smtpClient->sendMessage({to: [], subject: "No Recipient", body: "Never sent.",
        'from: "sender@localhost"});
    test:assertTrue(noRecipient is Error, "a send without a recipient succeeded");
    test:assertEquals(obsEventCount(failedSend), failedBefore + 1, "the failed send was not counted");
    test:assertEquals(obsEventCount(published), publishedBefore, "the failed send was counted as published");
    test:assertEquals(obsBytes("smtp", "client", OBS_CLOSED_PORT, "outbound"), outboundBefore,
            "the bytes of the failed send were counted");

    // An OAuth2 client without a user name cannot build an email that has no sender
    SmtpClient oauth2Client = check new (OBS_HOST, "", clientConfig = {port: OBS_CLOSED_PORT,
        security: START_TLS_NEVER, auth: "obs_token"});
    Error? noSender = oauth2Client->sendMessage({to: "obsimap@localhost", subject: "No Sender", body: "Never sent."});
    test:assertTrue(noSender is Error, "a send without a sender succeeded");
    test:assertEquals(obsEventCount(failedSend), failedBefore + 1, "a send that built no email was counted");
}

// A listener without a service skips the emails it reads, and fails its polls once the server is gone.
// It runs after the span tests, so it is left out with them on GraalVM.
@test:Config {groups: [OBS_GROUP, OBS_SPAN_GROUP], dependsOn: [testObservedListener,
    testObservedSendAndImapReceiveSpans, testObservedPopReceiveSpan, testObservedListenerHandlerSpan,
    testObservedSendFailures]}
function testObservedFailures() returns error? {
    // A send to a server that is not there fails
    map<string> failedSend = obsEventTags("smtp", "client", OBS_CLOSED_PORT, "published", "failure", ());
    int failedBefore = obsEventCount(failedSend);
    Error? sendResult = obsSend(OBS_CLOSED_PORT, "obsimap@localhost", "Never Sent");
    test:assertTrue(sendResult is Error, "a send to a closed port succeeded");
    test:assertEquals(obsEventCount(failedSend), failedBefore + 1, "the failed send was not counted");

    // A client that cannot connect has no link
    ImapClient|Error notConnected = new (OBS_HOST, "obsimap", OBS_PASSWORD,
        {port: OBS_CLOSED_PORT, security: START_TLS_NEVER});
    test:assertTrue(notConnected is Error);
    test:assertEquals(obsLinks("imap", "client", OBS_CLOSED_PORT), 0.0);

    map<string> skipped = obsEventTags("imap", "listener", OBS_IMAP_PORT, "received", "skipped",
        reason = "no_handler_matched");
    map<string> settledWithoutHandler = obsEventTags("imap", "listener", OBS_IMAP_PORT, "settled", "accepted");
    int skippedBefore = obsEventCount(skipped);
    int settledBefore = obsEventCount(settledWithoutHandler);
    float listenerLinksBefore = obsLinks("imap", "listener", OBS_IMAP_PORT);
    float clientLinksBefore = obsLinks("imap", "client", OBS_IMAP_PORT);

    ImapListener idleListener = check new (obsListenerConfig("obsidle"));
    check idleListener.'start();
    check obsSend(OBS_SMTP_PORT, "obsidle@localhost", OBS_IDLE_SUBJECT);
    test:assertTrue(obsWaitUntil(() => obsEventCount(skipped) == skippedBefore + 1),
            "the email no service takes was not counted as skipped");
    test:assertEquals(obsEventCount(settledWithoutHandler), settledBefore + 1,
            "the skipped email was not settled without a handler");

    // A client whose server goes away loses its link
    ImapClient imapClient = check new (OBS_HOST, "obsimap", OBS_PASSWORD,
        {port: OBS_IMAP_PORT, security: START_TLS_NEVER});
    _ = check imapClient->receiveMessage(timeout = 0);
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), clientLinksBefore + 1.0);
    test:assertEquals(obsLinks("imap", "listener", OBS_IMAP_PORT), listenerLinksBefore + 1.0);

    // An OAuth2 send to a server without XOAUTH2 builds the email, then fails to authenticate: a failed event
    map<string> failedOAuth2Send = obsEventTags("smtp", "client", OBS_SMTP_PORT, "published", "failure", ());
    map<string> publishedOAuth2 = obsEventTags("smtp", "client", OBS_SMTP_PORT, "published", "success", ());
    int failedOAuth2Before = obsEventCount(failedOAuth2Send);
    int publishedOAuth2Before = obsEventCount(publishedOAuth2);
    SmtpClient oauth2Client = check new (OBS_HOST, "sender@localhost", clientConfig = {port: OBS_SMTP_PORT,
        security: START_TLS_NEVER, auth: "obs_token"});
    Error? notAuthenticated = oauth2Client->sendMessage({to: "obsimap@localhost", subject: "Not Authenticated",
        body: "Never sent."});
    test:assertTrue(notAuthenticated is Error, "an OAuth2 send to a server without XOAUTH2 succeeded");
    test:assertEquals(obsEventCount(failedOAuth2Send), failedOAuth2Before + 1,
            "the failed OAuth2 send was not counted");
    test:assertEquals(obsEventCount(publishedOAuth2), publishedOAuth2Before,
            "the failed OAuth2 send was counted as published");

    check stopObservabilityServer();

    Message|Error? failedReceive = imapClient->receiveMessage(timeout = 0);
    test:assertTrue(failedReceive is Error, "a receive from a stopped server succeeded");
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), clientLinksBefore,
            "the client's link is still up after its server stopped");
    // The link is already down, so closing the client does not count it again
    Error? closeResult = imapClient->close();
    test:assertEquals(obsLinks("imap", "client", OBS_IMAP_PORT), clientLinksBefore,
            "a client whose link is down counted it again on close: " + obsErrorMessage(closeResult));

    // The listener's polls fail and its link goes down
    test:assertTrue(obsWaitUntil(() => obsFailedPolls().length() > 0), "the failed polls were not timed");
    test:assertTrue(obsWaitUntil(() => obsLinks("imap", "listener", OBS_IMAP_PORT) == listenerLinksBefore),
            "the listener's link is still up after its server stopped");

    closeResult = idleListener.close();
    test:assertEquals(obsLinks("imap", "listener", OBS_IMAP_PORT), listenerLinksBefore,
            "a listener whose link is down counted it again on close: " + obsErrorMessage(closeResult));
}

function obsFailedPolls() returns observe:Metric[] =>
    obsFindMetrics("event_internal_operation_duration_seconds", obsPollTags("Error"));

// It runs after testObservedFailures, so it is left out with it on GraalVM
@test:Config {groups: [OBS_GROUP, OBS_SPAN_GROUP], dependsOn: [testObservedFailures]}
function testEventMetricsCarryOnlyDesignTags() {
    int checked = 0;
    foreach observe:Metric metric in observe:getAllMetrics() {
        if !metric.name.startsWith("event_") {
            continue;
        }
        string[]? allowed = OBS_ALLOWED_TAG_KEYS[metric.name];
        if allowed is () {
            test:assertFail("unexpected metric " + metric.name);
        }
        test:assertEquals(metric.tags.keys().sort(), allowed.clone().sort(), "tags of " + metric.name);
        test:assertEquals(metric.tags["module"], "email");
        foreach string key in OBS_EVENT_SCOPED_TAGS {
            test:assertFalse(metric.tags.hasKey(key), key + " on " + metric.name);
        }
        checked += 1;
    }
    test:assertTrue(checked > 0);
}

function obsErrorMessage(Error? result) returns string => result is Error ? result.message() : "none";
