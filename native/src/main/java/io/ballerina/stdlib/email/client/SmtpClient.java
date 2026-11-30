/*
 * Copyright (c) 2020 WSO2 Inc. (http://www.wso2.org) All Rights Reserved.
 *
 * WSO2 Inc. licenses this file to you under the Apache License,
 * Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package io.ballerina.stdlib.email.client;

import io.ballerina.runtime.api.Environment;
import io.ballerina.runtime.api.values.BError;
import io.ballerina.runtime.api.values.BMap;
import io.ballerina.runtime.api.values.BObject;
import io.ballerina.runtime.api.values.BString;
import io.ballerina.runtime.observability.ObserverContext;
import io.ballerina.stdlib.email.observability.EmailEventObserver;
import io.ballerina.stdlib.email.observability.EmailObservabilityConstants;
import io.ballerina.stdlib.email.observability.EmailTracingUtil;
import io.ballerina.stdlib.email.util.CommonUtil;
import io.ballerina.stdlib.email.util.EmailConstants;
import io.ballerina.stdlib.email.util.SmtpUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Properties;
import java.util.stream.Collectors;

import javax.mail.Address;
import javax.mail.MessagingException;
import javax.mail.PasswordAuthentication;
import javax.mail.SendFailedException;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.MimeMessage;

/**
 * Contains functionality of SMTP Client.
 *
 * @since 1.2.0
 */
public class SmtpClient {

    private static final Logger log = LoggerFactory.getLogger(SmtpClient.class);
    private static final String SMTP_SEND_ERROR = "Error while sending the message to SMTP server : ";

    private SmtpClient() {
    }

    /**
     * Initializes the BObject object with the SMTP Properties.
     *
     * @param clientEndpoint Represents the SMTP Client class
     * @param host           Represents the host address of the SMTP server
     * @param username       Represents the username of the SMTP server
     * @param password       Represents the password of the SMTP server
     * @param config         Properties required to configure the SMTP Session
     * @return If an error occurs in the SMTP client, error
     */
    public static Object initClientEndpoint(BObject clientEndpoint, BString host, BString username, BString password,
                                            BMap<BString, Object> config) {
        Properties properties = getPropertiesFromConfig(host.getValue(), config, true);
        Session session = Session.getInstance(properties,
                new javax.mail.Authenticator() {
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(username.getValue(), password.getValue());
                    }
                });
        clientEndpoint.addNativeData(EmailConstants.PROPS_SESSION, session);
        clientEndpoint.addNativeData(EmailConstants.PROPS_USERNAME.getValue(), username.getValue());
        attachObserver(clientEndpoint, host, config);
        return null;
    }

    public static Object initNoAuthSmtpClientEndpoint(BObject clientEndpoint, BString host,
                                                      BMap<BString, Object> config) {
        Properties properties = getPropertiesFromConfig(host.getValue(), config, false);
        Session session = Session.getInstance(properties);
        clientEndpoint.addNativeData(EmailConstants.PROPS_SESSION, session);
        attachObserver(clientEndpoint, host, config);
        return null;
    }

    private static void attachObserver(BObject clientEndpoint, BString host, BMap<BString, Object> config) {
        EmailEventObserver.attach(clientEndpoint, EmailObservabilityConstants.PROTOCOL_SMTP,
                EmailObservabilityConstants.TYPE_CLIENT, host.getValue(), config.get(EmailConstants.PROPS_PORT));
    }

    public static Object initOAuth2SmtpClientEndpoint(BObject clientEndpoint, BString host, BString username,
                                                      BMap<BString, Object> config) {
        Properties properties = getPropertiesFromConfig(host.getValue(), config, true);
        setXoauth2Properties(properties);
        Session session = Session.getInstance(properties);
        clientEndpoint.addNativeData(EmailConstants.PROPS_SESSION, session);
        clientEndpoint.addNativeData(EmailConstants.PROPS_USERNAME.getValue(), username.getValue());
        attachObserver(clientEndpoint, host, config);
        return null;
    }

    private static void setXoauth2Properties(Properties properties) {
        properties.put(EmailConstants.PROPS_SMTP_SASL_ENABLE, "true");
        properties.put(EmailConstants.PROPS_SMTP_SASL_MECHANISMS, "XOAUTH2");
        properties.put(EmailConstants.PROPS_SMTP_AUTH_MECHANISMS, "XOAUTH2");
        properties.put(EmailConstants.PROPS_SMTP_AUTH_LOGIN_DISABLE, "true");
        properties.put(EmailConstants.PROPS_SMTP_AUTH_PLAIN_DISABLE, "true");
    }

    /**
     * Sends an email to an SMTP server.
     *
     * @param env             Environment of the call
     * @param clientConnector Represents the SMTP Client class
     * @param message         Fields of an email
     * @return If an error occurs in the SMTP client, error
     */
    public static Object sendMessage(Environment env, BObject clientConnector, BMap<BString, Object> message) {
        EmailEventObserver observer = EmailEventObserver.of(clientConnector);
        ObserverContext observerContext = EmailTracingUtil.startCall(env, observer, null);
        MimeMessage mimeMessage = null;
        try {
            Session session = (Session) clientConnector.getNativeData(EmailConstants.PROPS_SESSION);
            String username = (String) clientConnector.getNativeData(EmailConstants.PROPS_USERNAME.getValue());
            mimeMessage = SmtpUtil.generateMessage(session, username, message);
            EmailTracingUtil.injectTraceContext(observerContext, mimeMessage);
            Transport.send(mimeMessage);
            published(observer, observerContext, mimeMessage);
            return null;
        } catch (BError e) {
            publishFailed(observer, mimeMessage);
            return e;
        } catch (SendFailedException e) {
            publishFailed(observer, mimeMessage);
            Address[] invalid = e.getInvalidAddresses();
            String invalidAddresses = invalid == null ? "" : Arrays.stream(invalid)
                    .map(Address::toString)
                    .collect(Collectors.joining(","));
            return CommonUtil.getBallerinaError(EmailConstants.ERROR,
                    SMTP_SEND_ERROR + e.getMessage() + " " + invalidAddresses);
        } catch (MessagingException | IOException e) {
            publishFailed(observer, mimeMessage);
            log.debug(SMTP_SEND_ERROR, e);
            return CommonUtil.getBallerinaError(EmailConstants.ERROR, e.getMessage());
        }
    }

    private static void published(EmailEventObserver observer, ObserverContext observerContext,
                                  MimeMessage mimeMessage) {
        long size = EmailTracingUtil.sizeOf(mimeMessage);
        observer.published(true, size);
        EmailTracingUtil.tracePublish(observerContext, size);
    }

    // A send that failed before the email was built had no event to count
    private static void publishFailed(EmailEventObserver observer, MimeMessage mimeMessage) {
        if (mimeMessage != null) {
            observer.published(false, 0);
        }
    }

    public static Object sendMessageWithOAuth2(Environment env, BObject clientConnector,
                                               BMap<BString, Object> message, BString accessToken) {
        EmailEventObserver observer = EmailEventObserver.of(clientConnector);
        ObserverContext observerContext = EmailTracingUtil.startCall(env, observer, null);
        MimeMessage mimeMessage = null;
        // Closing the transport can still fail after the send was counted
        boolean reported = false;
        try {
            Session session = (Session) clientConnector.getNativeData(EmailConstants.PROPS_SESSION);
            String username = (String) clientConnector.getNativeData(EmailConstants.PROPS_USERNAME.getValue());
            mimeMessage = SmtpUtil.generateMessage(session, username, message);
            EmailTracingUtil.injectTraceContext(observerContext, mimeMessage);
            Transport transport = session.getTransport();
            try {
                transport.connect(null, username, accessToken.getValue());
                transport.sendMessage(mimeMessage, mimeMessage.getAllRecipients());
                published(observer, observerContext, mimeMessage);
                reported = true;
            } catch (SendFailedException e) {
                publishFailed(observer, mimeMessage);
                reported = true;
                Address[] invalid = e.getInvalidAddresses();
                String invalidAddresses = invalid == null ? "" : Arrays.stream(invalid)
                        .map(Address::toString)
                        .collect(Collectors.joining(","));
                return CommonUtil.getBallerinaError(EmailConstants.ERROR,
                        SMTP_SEND_ERROR + e.getMessage() + " " + invalidAddresses);
            } finally {
                transport.close();
            }
            return null;
        } catch (BError e) {
            if (!reported) {
                publishFailed(observer, mimeMessage);
            }
            return e;
        } catch (MessagingException | IOException e) {
            if (!reported) {
                publishFailed(observer, mimeMessage);
            }
            log.debug("Error while sending the message to SMTP server via OAuth2 : ", e);
            return CommonUtil.getBallerinaError(EmailConstants.ERROR, e.getMessage());
        }
    }

    private static Properties getPropertiesFromConfig(String host, BMap<BString, Object> config, boolean requireAuth) {
        if (config.isEmpty()) {
            throw CommonUtil.getBallerinaError(EmailConstants.ERROR, "SmtpConfiguration should not be empty.");
        }
        try {
            return SmtpUtil.getProperties(config, host, requireAuth);
        } catch (IOException | GeneralSecurityException e) {
            log.debug("Error while initializing SMTP properties : ", e);
            throw CommonUtil.getBallerinaError(EmailConstants.ERROR, e.getMessage());
        }
    }
}
