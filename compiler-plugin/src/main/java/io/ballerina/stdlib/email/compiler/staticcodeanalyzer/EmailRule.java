/*
 *  Copyright (c) 2025 WSO2 LLC. (http://www.wso2.com).
 *
 *  WSO2 LLC. licenses this file to you under the Apache License,
 *  Version 2.0 (the "License"); you may not use this file except
 *  in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS
 *  OF ANY KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */

package io.ballerina.stdlib.email.compiler.staticcodeanalyzer;

/**
 * Identifies the static code rules of the Ballerina email package, which are defined in {@code rules.json}.
 */
public enum EmailRule {
    AVOID_UNVERIFIED_SERVER_HOSTNAMES(1),
    AVOID_CLEARTEXT_MAIL_TRANSPORT(2),
    AVOID_OPPORTUNISTIC_MAIL_TRANSPORT(3),
    AVOID_WEAK_TLS_PROTOCOLS(4);

    private final int id;

    EmailRule(int id) {
        this.id = id;
    }

    public int getId() {
        return this.id;
    }
}
