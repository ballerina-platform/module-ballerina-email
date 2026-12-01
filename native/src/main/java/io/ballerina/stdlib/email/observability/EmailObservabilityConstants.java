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

/**
 * Metric names, tags and tag values of the event-integration observability standard.
 *
 * @since 2.15.0
 */
public final class EmailObservabilityConstants {

    static final String[] METRIC_EVENTS = {"event_total", "Events finishing each stage of their lifecycle"};
    static final String[] METRIC_EVENT_BYTES_TRANSFERRED = {
            "event_bytes_transferred_total", "Total payload bytes moved"};
    static final String[] METRIC_INTERNAL_OPERATION_DURATION = {
            "event_internal_operation_duration_seconds", "Time taken by calls the connector makes on its own"};
    static final String[] METRIC_INPROGRESS = {
            "event_inprogress", "Events taken from the source but not yet finished"};
    static final String[] METRIC_INPROGRESS_SECONDS = {
            "event_inprogress_seconds", "How old the oldest event not yet finished is"};
    static final String[] METRIC_LINKS_ACTIVE = {
            "event_links_active", "Links to the mail server that are currently up"};

    static final String TAG_ERROR_TYPE = "error.type";
    static final String TAG_SERVER_ADDRESS = "server.address";
    static final String TAG_SERVER_PORT = "server.port";

    static final String TAG_MODULE = "module";
    static final String TAG_PROTOCOL = "protocol";
    static final String TAG_TYPE = "type";
    static final String TAG_DIRECTION = "direction";
    static final String TAG_INSTANCE_URL = "host";

    static final String TAG_DESTINATION_TEMPLATE = "destination.template";
    static final String TAG_DESTINATION_KIND = "destination.kind";
    static final String TAG_DESTINATION_NAME = "destination.name";
    static final String TAG_CONSUMER_GROUP = "consumer.group";
    static final String TAG_DESTINATION_PARTITION = "destination.partition";

    static final String TAG_EVENT_STAGE = "event.stage";
    static final String TAG_EVENT_OUTCOME = "event.outcome";
    static final String TAG_EVENT_OUTCOME_REASON = "event.outcome_reason";
    static final String TAG_HANDLER_NAME = "handler.name";
    static final String TAG_EVENT_TYPE = "event.type";
    static final String TAG_INPROGRESS_KIND = "inprogress.kind";
    static final String TAG_LINK_KIND = "link.kind";
    static final String TAG_OPERATION_TYPE = "operation.type";
    static final String TAG_EVENT_BACKFILL = "event.backfill";

    // Span-only tags
    static final String TAG_EVENT_SIZE = "event.size";
    static final String TAG_EVENT_POSITION = "event.position";
    static final String TAG_EVENT_CREATED = "event.created";

    static final String NONE = "none";
    static final String OTHER_ERROR = "_OTHER";

    static final String MODULE_EMAIL = "email";
    public static final String PROTOCOL_IMAP = "imap";
    public static final String PROTOCOL_POP3 = "pop3";
    public static final String PROTOCOL_SMTP = "smtp";
    public static final String TYPE_CLIENT = "client";
    public static final String TYPE_LISTENER = "listener";
    // A mailbox folder is read like a queue: each message is taken once and settled by flagging it
    static final String DESTINATION_KIND_FOLDER = "queue";
    static final String EVENT_TYPE_MESSAGE = "message";
    static final String HANDLER_ON_MESSAGE = "onMessage";

    static final String DIRECTION_INBOUND = "inbound";
    static final String DIRECTION_OUTBOUND = "outbound";

    static final String STAGE_RECEIVED = "received";
    static final String STAGE_PUBLISHED = "published";
    static final String STAGE_SETTLED = "settled";

    static final String OUTCOME_SUCCESS = "success";
    static final String OUTCOME_FAILURE = "failure";
    static final String OUTCOME_SKIPPED = "skipped";
    // Flagging a message seen (IMAP) or deleted (POP3) is accepted; leaving it unseen for the next poll is released
    static final String OUTCOME_ACCEPTED = "accepted";
    static final String OUTCOME_RELEASED = "released";

    static final String REASON_ACK_FAILED = "ack_failed";
    static final String REASON_NO_HANDLER_MATCHED = "no_handler_matched";

    static final String INPROGRESS_BACKLOG = "backlog";
    static final String LINK_CONNECTION = "connection";
    static final String OPERATION_POLL = "poll";

    static final String TRACEPARENT = "traceparent";
    static final int MAX_TRACKED_FOLDERS = 100;

    private EmailObservabilityConstants() {
    }
}
