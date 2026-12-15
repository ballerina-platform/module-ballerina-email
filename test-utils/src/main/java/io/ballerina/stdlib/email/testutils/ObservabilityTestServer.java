/*
 * Copyright (c) 2026, WSO2 LLC. (http://www.wso2.com).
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

package io.ballerina.stdlib.email.testutils;

import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.stdlib.email.util.CommonUtil;
import io.ballerina.stdlib.email.util.EmailConstants;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;

/**
 * A plain SMTP, IMAP and POP3 server of the observability tests, with its own ports and users.
 *
 * @since 2.15.0
 */
public final class ObservabilityTestServer {

    private static final int SMTP_PORT = 3725;
    private static final int IMAP_PORT = 3743;
    private static final int POP3_PORT = 3710;
    private static final int SERVER_TIMEOUT = 10000;
    private static final String PASSWORD = "abcdef123";
    private static final String[] USERS = {"obsimap", "obspop", "obslistener", "obsidle"};
    private static final Map<String, GreenMailUser> MAILBOXES = new HashMap<>();
    private static GreenMail mailServer;

    private ObservabilityTestServer() {}

    public static Object startObservabilityServer() {
        ServerSetup[] setups = {
                new ServerSetup(SMTP_PORT, null, ServerSetup.PROTOCOL_SMTP),
                new ServerSetup(IMAP_PORT, null, ServerSetup.PROTOCOL_IMAP),
                new ServerSetup(POP3_PORT, null, ServerSetup.PROTOCOL_POP3)
        };
        for (ServerSetup setup : setups) {
            setup.setServerStartupTimeout(SERVER_TIMEOUT);
        }
        mailServer = new GreenMail(setups);
        mailServer.start();
        for (String user : USERS) {
            MAILBOXES.put(user, mailServer.setUser(user + "@localhost", user, PASSWORD));
        }
        return null;
    }

    public static Object stopObservabilityServer() {
        if (mailServer != null) {
            mailServer.stop();
            mailServer = null;
        }
        return null;
    }

    /**
     * Puts an email that carries the given trace context straight into the user's mailbox, as a traced sender in
     * another process would.
     */
    public static Object deliverTracedEmail(BString user, BString subject, BString traceparent) {
        try {
            MimeMessage message = new MimeMessage((Session) null);
            message.setFrom(new InternetAddress("sender@localhost"));
            message.addRecipient(Message.RecipientType.TO, new InternetAddress(user.getValue() + "@localhost"));
            message.setSubject(subject.getValue());
            message.setSentDate(new Date());
            message.setHeader("traceparent", traceparent.getValue());
            message.setHeader("tracestate", "vendor=email");
            message.setText("This is a traced e-mail.");
            MAILBOXES.get(user.getValue()).deliver(message);
        } catch (MessagingException e) {
            return CommonUtil.getBallerinaError(EmailConstants.ERROR, e.getMessage());
        }
        return null;
    }
}
