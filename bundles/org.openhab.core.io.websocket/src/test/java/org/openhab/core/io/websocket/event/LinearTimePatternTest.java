/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.io.websocket.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link LinearTimePattern}.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
public class LinearTimePatternTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final String TOPIC = "openhab/items/Kitchen_Light/statechanged";

    private static final List<String> INPUTS = List.of("", "a", "b", "ab", "ba", "aab", "abab", "a.b", "a-b", "a]", "^",
            "$", "\\", "A1_", " ", "!", "/", "é", "😀", "😁", "a\n", "a\r\n", "a\r", "a\u0085", "a\u2028", "\n", "\r\n",
            "a\nb", "a\n\n", "\ra\n", TOPIC, "openhab/items/Kitchen_Light/state", "openhab/items/Kitchen_Blind/command",
            "openhab/things/mqtt:topic:kitchen/status", "openhab/items/rexItem/state", "xopenhab/items/a/state");

    @ParameterizedTest
    @ValueSource(strings = { "", "a", "ab", "a|b", "a|", "|", "a?", "a*", "a+", "a??b", "a*?b", "a+?b", "(ab)*",
            "(a|b)+", "(?:a|b)?b", "((a)|(b))*", "(a*)*", "(a?|b*)+", "()", "()*", "(?:)", "(|a)+", ".", "..", ".*",
            "a.b", "a\\.b", "\\\\", "\\^", "\\$", "\\!", "\\w+", "\\W", "\\d", "\\D*", "\\s", "\\S+", "[ab]", "[^ab]",
            "[a-b]+", "[^a-b]+", "[a\\-b]+", "[-a]+", "[a-]+", "[!--]+", "[\\w-]+", "[\\]a]+", "[a^]", "[^^]", "[a&b]+",
            "[.*(|)+?$]+", "[A-Z\\d_]+", "[\\s\\S]*", "a]", "a}", "^a", "a$", "^a$|^b$", "a^b", "a$b", "^*a", "$*",
            "^^a$$", "(^|a)+b", "(a|$)+", "a$\n", "a$\r\n", "a$\\s", "a$[^x]+", "a$.", "a$\n$", ".*$", "\n", "[\n\r]",
            "é", "[é]", "[^é]", "^.$", "😀", "[😀]", "[😀-😂]", "[^😀]", "openhab/items/.*", "^openhab/items/.*/state$",
            "openhab/items/[^/]*/state(changed)?", "openhab/items/Kitchen_[^/]*/state", "openhab/items/rex[^/]*/state",
            "^openhab/items/Kitchen_(Light|Blind)/(state|command|statechanged)$", "openhab/(items|things)/.*",
            "openhab/.*/.*:.*/status", ".*/items/.*" })
    public void matchesLikePattern(String regex) {
        assertMatchesLikePattern(regex, INPUTS);
    }

    @Test
    public void matchesLikePatternForRandomExpressions() {
        String[] atoms = { "a", "b", ".", "\\.", "\\d", "\\S", "\\w", "\\W", "[ab]", "[^ab]", "[a-c]", "[\\s-]", "^",
                "$", "\n", "\r", "/", "é", "😀" };
        String[] quantifiers = { "", "", "", "?", "*", "+", "??", "*?", "+?" };
        String alphabet = "ab./-\n\r1 é_\u2028";
        Random random = new Random(4711);
        // Pattern can take practically forever for deeply nested quantifiers, hence the limited depth and the timeout
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            for (int i = 0; i < 2000; i++) {
                String regex = randomExpression(random, atoms, quantifiers, 0);
                List<String> inputs = new ArrayList<>();
                for (int j = 0; j < 20; j++) {
                    StringBuilder input = new StringBuilder();
                    for (int length = random.nextInt(7); length > 0; length--) {
                        input.append(alphabet.charAt(random.nextInt(alphabet.length())));
                    }
                    inputs.add(input.toString());
                }
                assertMatchesLikePattern(regex, inputs);
            }
        });
    }

    @Test
    public void branchesForQuantifiersAndAlternations() {
        for (String regex : List.of("a?", "a*", "a+", "a*?", "a|b", "(a|b)c", ".*", "(ab)+", "(|)")) {
            assertTrue(LinearTimePattern.compile(regex).branches(), regex);
        }
        for (String regex : List.of("", "abc", "a.c", "[a-z]\\d", "^a$", "(ab)", "(?:a)b", "\\*\\+\\?\\|", "[*+?|]")) {
            assertFalse(LinearTimePattern.compile(regex).branches(), regex);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "(", ")", "(a", "a)", "(?:a", "[", "[a", "[a-", "[b-a]", "[a-\\d]", "\\", "*", "+a", "?",
            "a**", "a|*", "(*a)", "{", "a{" })
    public void rejectsInvalidSyntax(String regex) {
        assertThrows(PatternSyntaxException.class, () -> Pattern.compile(regex));
        assertThrows(PatternSyntaxException.class, () -> LinearTimePattern.compile(regex));
    }

    @ParameterizedTest
    @ValueSource(strings = { "a{2}", "a{2,}", "(a|b){1,2}", "a*+", "a++", "a?+", "(a)\\1", "(?<n>a)\\k<n>", "(?=a)a",
            "(?!a)b", "(?<=a)b", "(?<!a)b", "(?>a)", "(?!)", "(?i)a", "(?i:a)", "\\ba", "\\Aa", "a\\z", "\\Ga",
            "\\Qa\\E", "\\p{L}", "\\x61", "\\u0061", "\\0141", "\\t", "\\n", "\\R", "\\é", "[a[b]]", "[a&&b]", "[]a]",
            "[^]a]", "[\\d-a]", "[\\p{L}]" })
    public void rejectsUnsupportedSyntax(String regex) {
        // all of them are valid for Pattern
        Pattern.compile(regex);
        assertThrows(PatternSyntaxException.class, () -> LinearTimePattern.compile(regex));
    }

    @Test
    public void rejectsLookaheadAfterManyEmptyAlternations() {
        // Pattern needs time doubling with every group to find out that this never matches
        assertThrows(PatternSyntaxException.class, () -> LinearTimePattern.compile("(|)".repeat(30) + "(?!)"));
    }

    @Test
    public void limitsNestingOfGroups() {
        assertTrue(LinearTimePattern.compile("(".repeat(100) + "a" + ")".repeat(100)).matches("a"));
        assertThrows(PatternSyntaxException.class,
                () -> LinearTimePattern.compile("(".repeat(101) + "a" + ")".repeat(101)));
        assertThrows(PatternSyntaxException.class,
                () -> LinearTimePattern.compile("(".repeat(20000) + "a" + ")".repeat(20000)));
    }

    @ParameterizedTest
    @ValueSource(strings = { ".*", ".*a?", "(a?)?", "(a?)*", "(a?|b?)", "(|)", "^?", "()*", "(.*)*", "(.*.*)*",
            "(\\w+/?)+", "(\\w|\\w|[a-z])*" })
    public void expensiveExpressionsDoNotBlock(String regex) {
        LinearTimePattern pattern = LinearTimePattern.compile(".*" + regex.repeat(32) + "-$");
        assertFalse(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches(TOPIC)));
    }

    @Test
    public void nestedQuantifiersDoNotBlockOnLongInputs() {
        LinearTimePattern pattern = LinearTimePattern.compile("^(\\w*\\*?/?)+$");
        assertFalse(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches("a".repeat(65000) + "!")));
        assertTrue(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches("a/".repeat(32500))));
    }

    @Test
    public void manyBoundaryMatchersDoNotOverflowTheStack() {
        LinearTimePattern pattern = LinearTimePattern.compile("^".repeat(60000) + ".*");
        assertTrue(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches(TOPIC)));
    }

    @ParameterizedTest
    @ValueSource(strings = { ".*", "a?", "(a|)", "()", "(.|a)*", "^", "$", "[^-]*" })
    public void longExpressionsDoNotOverflowTheStack(String regex) {
        LinearTimePattern pattern = LinearTimePattern.compile(regex.repeat(10000) + "-");
        assertFalse(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches(TOPIC)));
    }

    @Test
    public void longInputsDoNotOverflowTheStack() {
        LinearTimePattern pattern = LinearTimePattern.compile("(.|a)*-");
        assertFalse(assertTimeoutPreemptively(TIMEOUT, () -> pattern.matches("a".repeat(100000))));
    }

    private static void assertMatchesLikePattern(String regex, List<String> inputs) {
        Pattern pattern = Pattern.compile(regex);
        LinearTimePattern linearTimePattern = LinearTimePattern.compile(regex);
        for (String input : inputs) {
            assertEquals(pattern.matcher(input).matches(), linearTimePattern.matches(input),
                    () -> "'" + regex + "' on '" + input + "'");
        }
    }

    private static String randomExpression(Random random, String[] atoms, String[] quantifiers, int depth) {
        StringBuilder expression = new StringBuilder();
        int alternatives = random.nextInt(4) == 0 ? 2 : 1;
        for (int a = 0; a < alternatives; a++) {
            if (a > 0) {
                expression.append('|');
            }
            int length = random.nextInt(4);
            for (int i = 0; i < length; i++) {
                if (depth < 2 && random.nextInt(5) == 0) {
                    expression.append(random.nextBoolean() ? "(" : "(?:")
                            .append(randomExpression(random, atoms, quantifiers, depth + 1)).append(')');
                } else {
                    expression.append(atoms[random.nextInt(atoms.length)]);
                }
                expression.append(quantifiers[random.nextInt(quantifiers.length)]);
            }
        }
        return expression.toString();
    }
}
