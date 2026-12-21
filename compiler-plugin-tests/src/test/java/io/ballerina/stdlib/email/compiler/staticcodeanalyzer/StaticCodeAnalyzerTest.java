/*
 * Copyright (c) 2025, WSO2 LLC. (http://www.wso2.org)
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

package io.ballerina.stdlib.email.compiler.staticcodeanalyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.ballerina.projects.Project;
import io.ballerina.projects.ProjectEnvironmentBuilder;
import io.ballerina.projects.directory.BuildProject;
import io.ballerina.projects.environment.Environment;
import io.ballerina.projects.environment.EnvironmentBuilder;
import io.ballerina.scan.Issue;
import io.ballerina.scan.Rule;
import io.ballerina.scan.Source;
import io.ballerina.scan.test.Assertions;
import io.ballerina.scan.test.TestOptions;
import io.ballerina.scan.test.TestRunner;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

import static io.ballerina.scan.RuleKind.VULNERABILITY;
import static java.nio.charset.StandardCharsets.UTF_8;

public class StaticCodeAnalyzerTest {
    private static final Path RESOURCE_PACKAGES_DIRECTORY = Paths
            .get("src", "test", "resources", "static_code_analyzer", "ballerina_packages").toAbsolutePath();
    private static final Path EXPECTED_OUTPUT_DIRECTORY = Paths
            .get("src", "test", "resources", "static_code_analyzer", "expected_output").toAbsolutePath();
    private static final Path JSON_RULES_FILE_PATH = Paths
            .get("../", "compiler-plugin", "src", "main", "resources", "rules.json").toAbsolutePath();
    private static final Path DISTRIBUTION_PATH = Paths.get("../", "target", "ballerina-runtime");
    private static final String MODULE_BALLERINA_EMAIL = "module-ballerina-email";

    @Test
    public void validateRulesJson() throws IOException {
        JsonNode rulesArray = new ObjectMapper().readTree(Files.readString(JSON_RULES_FILE_PATH));
        Assert.assertEquals(rulesArray.size(), EmailRule.values().length);
        for (EmailRule rule : EmailRule.values()) {
            JsonNode ruleNode = findRuleById(rulesArray, rule.getId());
            Assert.assertNotNull(ruleNode, "Rule with id " + rule.getId() + " not found in rules.json");
            Assert.assertEquals(ruleNode.get("kind").asText(), VULNERABILITY.toString());
            validateEnrichedRuleMetadata(ruleNode);
        }
    }

    private void validateEnrichedRuleMetadata(JsonNode ruleNode) {
        assertNonBlankText(ruleNode, "name");
        assertNonBlankText(ruleNode, "description");
        assertNonBlankText(ruleNode, "severity");
        assertNonBlankText(ruleNode, "fullDescription");
        assertNonBlankText(ruleNode, "message");
        assertNonBlankText(ruleNode, "hint");
        assertNonBlankText(ruleNode, "remediationEffort");

        JsonNode tags = ruleNode.get("tags");
        Assert.assertTrue(tags != null && tags.isArray() && !tags.isEmpty(), "tags should be a non-empty array");

        JsonNode standards = ruleNode.get("standards");
        Assert.assertTrue(standards != null && standards.isObject() && !standards.isEmpty(),
                "standards should be a non-empty object");
    }

    private void assertNonBlankText(JsonNode ruleNode, String field) {
        JsonNode fieldNode = ruleNode.get(field);
        Assert.assertTrue(fieldNode != null && fieldNode.isTextual() && !fieldNode.asText().isBlank(),
                field + " should be a non-blank string");
    }

    private JsonNode findRuleById(JsonNode rulesArray, int id) {
        for (JsonNode ruleNode : rulesArray) {
            if (ruleNode.get("id").asInt() == id) {
                return ruleNode;
            }
        }
        return null;
    }

    @Test
    public void testStaticCodeRulesWithAPI() throws IOException {
        ByteArrayOutputStream console = new ByteArrayOutputStream();
        PrintStream printStream = new PrintStream(console, true, UTF_8);

        for (EmailRule rule : EmailRule.values()) {
            testIndividualRule(rule, console, printStream);
        }
    }

    private void testIndividualRule(EmailRule rule, ByteArrayOutputStream console, PrintStream printStream)
            throws IOException {
        String targetPackageName = "rule" + rule.getId();
        Path targetPackagePath = RESOURCE_PACKAGES_DIRECTORY.resolve(targetPackageName);

        TestRunner testRunner = setupTestRunner(targetPackagePath, printStream);
        testRunner.performScan();

        validateRules(testRunner.getRules(), new ObjectMapper().readTree(Files.readString(JSON_RULES_FILE_PATH)));
        validateIssues(rule, testRunner.getIssues());
        validateOutput(console, targetPackageName);

        console.reset();
    }

    private TestRunner setupTestRunner(Path targetPackagePath, PrintStream printStream) throws IOException {
        lockDependencies(targetPackagePath);
        Project project = BuildProject.load(getEnvironmentBuilder(), targetPackagePath);
        TestOptions options = TestOptions.builder(project).setOutputStream(printStream).build();
        return new TestRunner(options);
    }

    // The scan tool refuses a package whose dependencies are not locked in Dependencies.toml
    private static void lockDependencies(Path packagePath) throws IOException {
        Files.deleteIfExists(packagePath.resolve("Dependencies.toml"));
        Project project = BuildProject.load(getEnvironmentBuilder(), packagePath);
        project.currentPackage().getResolution();
        project.save();
    }

    private void validateRules(List<Rule> rules, JsonNode rulesArray) {
        for (EmailRule rule : EmailRule.values()) {
            JsonNode ruleNode = findRuleById(rulesArray, rule.getId());
            Assert.assertNotNull(ruleNode, "Rule with id " + rule.getId() + " not found in rules.json");
            Assertions.assertRule(rules, "ballerina/email:" + rule.getId(), ruleNode.get("description").asText(),
                    VULNERABILITY);
        }
    }

    private void validateIssues(EmailRule rule, List<Issue> issues) {
        int index;
        switch (rule) {
            case AVOID_UNVERIFIED_SERVER_HOSTNAMES:
                // Every fixture also names TLSv1.1, which is what the weak protocol rule reports
                index = 0;
                Assert.assertEquals(issues.size(), 68);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_flattened_secure_socket_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_flattened_secure_socket_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_fun_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_fun_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_fun_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_fun_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_inline_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_inline_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_inline_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_inline_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_mod_inline_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_mod_inline_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_mod_inline_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_mod_inline_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_mod_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_mod_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_mod_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_mod_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_reordered_client_config_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_reordered_client_config_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "imap_returned_directly.bal",
                        29, 29, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "imap_returned_directly.bal",
                        26, 26, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_flattened_secure_socket_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_flattened_secure_socket_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_fun_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_fun_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_fun_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_fun_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_inline_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_inline_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_inline_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_inline_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_mod_inline_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_mod_inline_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_mod_inline_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_mod_inline_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_mod_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_mod_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_mod_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_mod_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_reordered_client_config_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_reordered_client_config_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "pop_returned_directly.bal",
                        29, 29, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "pop_returned_directly.bal",
                        26, 26, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_cast_verify_host_name.bal",
                        30, 30, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_cast_verify_host_name.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_flattened_secure_socket_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_flattened_secure_socket_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_fun_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_fun_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_fun_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_fun_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_inline_named_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_inline_named_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_inline_pos_arg.bal",
                        28, 28, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_inline_pos_arg.bal",
                        25, 25, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_mod_inline_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_mod_inline_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_mod_inline_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_mod_inline_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_mod_named_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_mod_named_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_mod_pos_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_mod_pos_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_reordered_client_config_arg.bal",
                        27, 27, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "smtp_reordered_client_config_arg.bal",
                        24, 24, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:1", "smtp_returned_directly.bal",
                        29, 29, Source.BUILT_IN);
                Assertions.assertIssue(issues, index, "ballerina/email:4", "smtp_returned_directly.bal",
                        26, 26, Source.BUILT_IN);
                break;
            case AVOID_CLEARTEXT_MAIL_TRANSPORT:
                index = 0;
                Assert.assertEquals(issues.size(), 5);
                Assertions.assertIssue(issues, index++, "ballerina/email:2", "cleartext.bal",
                        22, 22, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:2", "cleartext.bal",
                        29, 29, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:2", "cleartext.bal",
                        56, 56, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:2", "cleartext.bal",
                        61, 61, Source.BUILT_IN);
                Assertions.assertIssue(issues, index, "ballerina/email:2", "cleartext.bal",
                        70, 70, Source.BUILT_IN);
                break;
            case AVOID_OPPORTUNISTIC_MAIL_TRANSPORT:
                index = 0;
                Assert.assertEquals(issues.size(), 4);
                Assertions.assertIssue(issues, index++, "ballerina/email:3", "opportunistic.bal",
                        22, 22, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:3", "opportunistic.bal",
                        30, 30, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:3", "opportunistic.bal",
                        46, 46, Source.BUILT_IN);
                Assertions.assertIssue(issues, index, "ballerina/email:3", "opportunistic.bal",
                        52, 52, Source.BUILT_IN);
                break;
            case AVOID_WEAK_TLS_PROTOCOLS:
                index = 0;
                Assert.assertEquals(issues.size(), 5);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "weak_protocols.bal",
                        26, 26, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "weak_protocols.bal",
                        26, 26, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "weak_protocols.bal",
                        40, 40, Source.BUILT_IN);
                Assertions.assertIssue(issues, index++, "ballerina/email:4", "weak_protocols.bal",
                        69, 69, Source.BUILT_IN);
                Assertions.assertIssue(issues, index, "ballerina/email:4", "weak_protocols.bal",
                        101, 101, Source.BUILT_IN);
                break;
            default:
                Assert.fail("Unhandled rule in validateIssues: " + rule);
                break;
        }
    }

    private void validateOutput(ByteArrayOutputStream console, String targetPackageName) throws IOException {
        String output = console.toString(UTF_8);
        String jsonOutput = extractJson(output);
        String expectedOutput = Files.readString(EXPECTED_OUTPUT_DIRECTORY.resolve(targetPackageName + ".json"));
        assertJsonEqual(jsonOutput, expectedOutput);
    }

    private static ProjectEnvironmentBuilder getEnvironmentBuilder() {
        Environment environment = EnvironmentBuilder.getBuilder().setBallerinaHome(DISTRIBUTION_PATH).build();
        return ProjectEnvironmentBuilder.getBuilder(environment);
    }

    private String extractJson(String consoleOutput) {
        int startIndex = consoleOutput.indexOf("[");
        int endIndex = consoleOutput.lastIndexOf("]");
        if (startIndex == -1 || endIndex == -1) {
            return "";
        }
        return consoleOutput.substring(startIndex, endIndex + 1);
    }

    private void assertJsonEqual(String actual, String expected) {
        Assert.assertEquals(normalizeString(actual), normalizeString(expected));
    }

    private static String normalizeString(String json) {
        String normalizedJson = json.replaceAll("\\s*\"\\s*", "\"")
                .replaceAll("\\s*:\\s*", ":")
                .replaceAll("\\s*,\\s*", ",")
                .replaceAll("\\s*\\{\\s*", "{")
                .replaceAll("\\s*}\\s*", "}")
                .replaceAll("\\s*\\[\\s*", "[")
                .replaceAll("\\s*]\\s*", "]")
                .replaceAll("\n", "")
                .replaceAll(":\"[^\"]*" + MODULE_BALLERINA_EMAIL, ":\"" + MODULE_BALLERINA_EMAIL);
        return isWindows() ? normalizedJson.replaceAll("/", "\\\\\\\\") : normalizedJson;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(Locale.ENGLISH).startsWith("windows");
    }
}
