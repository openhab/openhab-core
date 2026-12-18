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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.PatternSyntaxException;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A regular expression that is matched in linear time, for the topic expressions of event WebSocket clients.
 * <p>
 * {@link java.util.regex.Pattern} matches by backtracking: depending on the expression, a single match can take
 * practically forever or overflow the stack, and it cannot be aborted. Topic expressions come from clients and are
 * matched against every event on the thread that serves all connections, so this class simulates a non-deterministic
 * finite automaton instead. Matching does not recurse and takes time proportional to
 * <code>length of the expression * length of the input</code>.
 * <p>
 * Only those constructs of {@link java.util.regex.Pattern} are supported that can be matched this way, with the same
 * meaning as there (without flags):
 * <ul>
 * <li>characters, characters other than letters and digits quoted by a backslash, and <code>.</code>
 * <li>the predefined character classes <code>\d</code>, <code>\D</code>, <code>\s</code>, <code>\S</code>,
 * <code>\w</code> and <code>\W</code>
 * <li>character classes like <code>[abc]</code>, <code>[^abc]</code> and <code>[a-z\d_]</code>
 * <li>the groups <code>(X)</code> and <code>(?:X)</code>, nested at most 100 levels deep, and the alternation
 * <code>X|Y</code>
 * <li>the greedy and reluctant quantifiers <code>X?</code>, <code>X*</code> and <code>X+</code>
 * <li>the boundary matchers <code>^</code> and <code>$</code>
 * </ul>
 * Any other construct, e.g. counted repetition, lookaround, back references, inline flags, possessive quantifiers or
 * escape sequences like <code>\t</code>, is rejected with a {@link PatternSyntaxException}.
 * <p>
 * Thread-safe.
 *
 * @author Kai Kreuzer - Initial contribution
 */
@NonNullByDefault
final class LinearTimePattern {

    private static final int MAX_GROUP_NESTING = 100;
    private static final int NONE = -1;

    private static final IntPredicate DIGIT = c -> c >= '0' && c <= '9';
    private static final IntPredicate NON_DIGIT = DIGIT.negate();
    private static final IntPredicate SPACE = c -> c == ' ' || (c >= '\t' && c <= '\r');
    private static final IntPredicate NON_SPACE = SPACE.negate();
    private static final IntPredicate WORD = c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_'
            || DIGIT.test(c);
    private static final IntPredicate NON_WORD = WORD.negate();
    private static final IntPredicate LINE_TERMINATOR = c -> c == '\n' || c == '\r' || c == 0x85 || c == 0x2028
            || c == 0x2029;
    private static final IntPredicate ANY_BUT_LINE_TERMINATOR = LINE_TERMINATOR.negate();
    private static final IntPredicate NOTHING = c -> false;

    private enum Type {
        /** Continues with <code>next</code> after consuming a character that <code>consumes</code> accepts */
        CONSUME,
        /** Continues with <code>next</code> and <code>alternative</code> without consuming a character */
        FORK,
        /** Continues with <code>next</code> at the beginning of the input */
        BEGIN,
        /** Continues with <code>next</code> at the end of the input or before a line terminator that ends it */
        END
    }

    /**
     * A state of the automaton. Its successors are only set while the automaton is built.
     */
    private static final class State {
        final Type type;
        final IntPredicate consumes;
        int next = NONE;
        int alternative = NONE;

        State(Type type, IntPredicate consumes) {
            this.type = type;
            this.consumes = consumes;
        }
    }

    /**
     * A part of the automaton: it is entered at the state <code>first</code>, and the <code>next</code> state of the
     * state <code>last</code> is still to be set.
     */
    private record Fragment(int first, int last) {
    }

    private final State[] states;
    private final int first;
    private final int accepting;
    private final boolean branches;

    private LinearTimePattern(String regex) throws PatternSyntaxException {
        Parser parser = new Parser(regex);
        Fragment automaton = parser.parse();
        this.states = parser.states.toArray(State[]::new);
        this.first = automaton.first;
        this.accepting = automaton.last;
        this.branches = Arrays.stream(states).anyMatch(state -> state.alternative != NONE);
    }

    /**
     * Compiles the given regular expression.
     *
     * @param regex the regular expression
     * @return the compiled regular expression
     * @throws PatternSyntaxException if the syntax of the regular expression is invalid or not supported
     */
    static LinearTimePattern compile(String regex) throws PatternSyntaxException {
        return new LinearTimePattern(regex);
    }

    /**
     * Checks whether matching can follow several paths through the input at once, which is the case if the regular
     * expression uses a quantifier or an alternation. Without them, there is a single path, so at most one state of
     * the automaton consumes each character of the input, whatever the length of the expression is.
     *
     * @return <code>true</code> if the regular expression uses a quantifier or an alternation
     */
    boolean branches() {
        return branches;
    }

    /**
     * Checks whether the regular expression matches the entire input, like {@link java.util.regex.Matcher#matches()}.
     *
     * @param input the input to match
     * @return <code>true</code> if the regular expression matches the entire input
     */
    boolean matches(String input) {
        int[] chars = input.codePoints().toArray();
        int[] pending = new int[states.length + 1];
        BitSet current = new BitSet(states.length);
        BitSet following = new BitSet(states.length);
        enter(first, current, pending, chars, 0);
        for (int position = 0; position < chars.length; position++) {
            for (int s = current.nextSetBit(0); s >= 0; s = current.nextSetBit(s + 1)) {
                State state = states[s];
                if (state.type == Type.CONSUME && state.consumes.test(chars[position])) {
                    enter(state.next, following, pending, chars, position + 1);
                }
            }
            if (following.isEmpty()) {
                return false;
            }
            BitSet swap = current;
            current = following;
            following = swap;
            following.clear();
        }
        return current.get(accepting);
    }

    /**
     * Adds a state and all states that can be reached from it at the given position without consuming a character to
     * the entered states.
     */
    private void enter(int state, BitSet entered, int[] pending, int[] input, int position) {
        // Every state is expanded at most once and adds at most two states, so pending cannot overflow.
        int size = 0;
        pending[size++] = state;
        while (size > 0) {
            int s = pending[--size];
            if (s == NONE || entered.get(s)) {
                continue;
            }
            entered.set(s);
            State current = states[s];
            boolean passes = switch (current.type) {
                case CONSUME -> false;
                case FORK -> true;
                case BEGIN -> position == 0;
                case END -> isEnd(input, position);
            };
            if (passes) {
                pending[size++] = current.alternative;
                pending[size++] = current.next;
            }
        }
    }

    /**
     * Checks whether <code>$</code> matches at the given position, which is the case at the end of the input and,
     * as in {@link java.util.regex.Pattern}, before a line terminator at the end of the input.
     */
    private static boolean isEnd(int[] input, int position) {
        int remaining = input.length - position;
        if (remaining == 0) {
            return true;
        } else if (remaining == 1) {
            // a line feed preceded by a carriage return is a part of the line terminator "\r\n"
            return LINE_TERMINATOR.test(input[position])
                    && !(input[position] == '\n' && position > 0 && input[position - 1] == '\r');
        } else {
            return remaining == 2 && input[position] == '\r' && input[position + 1] == '\n';
        }
    }

    /**
     * A recursive descent parser that creates the states of the automaton. The recursion is limited by the maximum
     * nesting of groups.
     */
    private static final class Parser {
        final List<State> states = new ArrayList<>();

        private final String regex;
        private final int[] chars;
        private int index;
        private int nesting;

        Parser(String regex) {
            this.regex = regex;
            this.chars = regex.codePoints().toArray();
        }

        /**
         * Parses the regular expression.
         *
         * @return the automaton, whose last state is the accepting state
         */
        Fragment parse() {
            Fragment expression = parseAlternation();
            if (index < chars.length) {
                throw error("Unmatched closing ')'");
            }
            return append(expression, state(Type.FORK, NOTHING));
        }

        private Fragment parseAlternation() {
            Fragment alternation = parseSequence();
            if (peek() != '|') {
                return alternation;
            }
            Fragment join = state(Type.FORK, NOTHING);
            alternation = append(alternation, join);
            while (accept('|')) {
                Fragment fork = state(Type.FORK, NOTHING);
                states.get(fork.first).alternative = append(parseSequence(), join).first;
                alternation = append(fork, alternation);
            }
            return alternation;
        }

        private Fragment parseSequence() {
            Fragment sequence = state(Type.FORK, NOTHING);
            while (peek() != NONE && peek() != '|' && peek() != ')') {
                sequence = append(sequence, parseQuantified());
            }
            return sequence;
        }

        private Fragment parseQuantified() {
            Fragment atom = parseAtom();
            int quantifier = peek();
            if (quantifier == '{') {
                throw error("Unsupported quantifier");
            } else if (quantifier != '?' && quantifier != '*' && quantifier != '+') {
                return atom;
            }
            index++;
            if (peek() == '+') {
                throw error("Unsupported possessive quantifier");
            }
            // whether a quantifier is greedy or reluctant makes no difference for matching the entire input
            accept('?');
            Fragment fork = state(Type.FORK, NOTHING);
            states.get(fork.first).alternative = atom.first;
            if (quantifier == '?') {
                Fragment join = state(Type.FORK, NOTHING);
                append(atom, join);
                return append(fork, join);
            }
            append(atom, fork);
            return quantifier == '*' ? fork : new Fragment(atom.first, fork.last);
        }

        private Fragment parseAtom() {
            int c = next("Unexpected end");
            switch (c) {
                case '(':
                    if (accept('?') && !accept(':')) {
                        throw error("Unsupported group construct");
                    } else if (++nesting > MAX_GROUP_NESTING) {
                        throw error("Groups are nested too deeply");
                    }
                    Fragment group = parseAlternation();
                    if (!accept(')')) {
                        throw error("Unclosed group");
                    }
                    nesting--;
                    return group;
                case '[':
                    return state(Type.CONSUME, parseCharacterClass());
                case '\\':
                    return state(Type.CONSUME, parseEscape());
                case '.':
                    return state(Type.CONSUME, ANY_BUT_LINE_TERMINATOR);
                case '^':
                    return state(Type.BEGIN, NOTHING);
                case '$':
                    return state(Type.END, NOTHING);
                case '?':
                case '*':
                case '+':
                case '{':
                    throw error("Dangling meta character '" + Character.toString(c) + "'");
                default:
                    return state(Type.CONSUME, i -> i == c);
            }
        }

        private IntPredicate parseCharacterClass() {
            boolean negated = accept('^');
            List<IntPredicate> members = new ArrayList<>();
            do {
                int from = next("Unclosed character class");
                // a leading ']' would be a literal in Pattern, nested classes and intersections are not supported
                if (from == '[' || from == ']' || (from == '&' && peek() == '&')) {
                    throw error("Unsupported character class construct");
                }
                IntPredicate member = from == '\\' ? parseEscape() : c -> c == from;
                if (peek() == '-' && index + 1 < chars.length && chars[index + 1] != ']') {
                    index++;
                    int to = next("Unclosed character class");
                    if (from == '\\' || to == '\\' || to == '[') {
                        throw error("Unsupported character class construct");
                    } else if (to < from) {
                        throw error("Illegal character range");
                    }
                    member = c -> c >= from && c <= to;
                }
                members.add(member);
            } while (!accept(']'));
            return c -> {
                for (IntPredicate member : members) {
                    if (member.test(c)) {
                        return !negated;
                    }
                }
                return negated;
            };
        }

        private IntPredicate parseEscape() {
            int c = next("Unexpected end");
            switch (c) {
                case 'd':
                    return DIGIT;
                case 'D':
                    return NON_DIGIT;
                case 's':
                    return SPACE;
                case 'S':
                    return NON_SPACE;
                case 'w':
                    return WORD;
                case 'W':
                    return NON_WORD;
                default:
                    // Pattern gives a meaning to many letters and digits after a backslash, but none to other
                    // characters
                    if (Character.isLetterOrDigit(c)) {
                        throw error("Unsupported escape sequence");
                    }
                    return i -> i == c;
            }
        }

        private Fragment state(Type type, IntPredicate consumes) {
            states.add(new State(type, consumes));
            return new Fragment(states.size() - 1, states.size() - 1);
        }

        private Fragment append(Fragment fragment, Fragment following) {
            states.get(fragment.last).next = following.first;
            return new Fragment(fragment.first, following.last);
        }

        private int peek() {
            return index < chars.length ? chars[index] : NONE;
        }

        private boolean accept(int c) {
            if (peek() != c) {
                return false;
            }
            index++;
            return true;
        }

        private int next(String errorAtEnd) {
            if (index == chars.length) {
                throw error(errorAtEnd);
            }
            return chars[index++];
        }

        private PatternSyntaxException error(String description) {
            return new PatternSyntaxException(description, regex, regex.offsetByCodePoints(0, index) - 1);
        }
    }
}
