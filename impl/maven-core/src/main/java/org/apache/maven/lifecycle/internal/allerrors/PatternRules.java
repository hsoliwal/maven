/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.lifecycle.internal.allerrors;

// SPDX-FileCopyrightText: 2026 Hitesh Soliwal and Contributors to the Synexia Project
// SPDX-License-Identifier: Apache-2.0

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A census rule table: tab-separated {@code id, category, name, regex, canonical_candidate, caveat} with one header
 * line (the census {@code RULES.tsv} format; its regex column is PCRE2 and is compiled with
 * {@code java.util.regex}). A rule whose regex Java cannot compile is kept out and listed in {@link #rejected()}.
 */
final class PatternRules {
    /**
     * One rule.
     *
     * @param id the rule id, e.g. {@code B01}
     * @param category the category
     * @param name the name
     * @param pattern the compiled regex
     * @param candidate the canonical candidate
     * @param caveat the contract caveat
     */
    record Rule(String id, String category, String name, Pattern pattern, String candidate, String caveat) {}

    static final PatternRules NONE = new PatternRules(List.of(), List.of());

    private final List<Rule> rules;
    private final List<String> rejected;

    PatternRules(List<Rule> rules, List<String> rejected) {
        this.rules = List.copyOf(rules);
        this.rejected = List.copyOf(rejected);
    }

    /** Reads a rule table; the first line is the header. */
    static PatternRules read(Path table) throws IOException {
        List<Rule> rules = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        List<String> lines = Files.readAllLines(table, StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split("\t", -1);
            if (cells.length < 4 || cells[0].isBlank()) {
                rejected.add("line " + (i + 1) + ": fewer than 4 columns");
                continue;
            }
            try {
                rules.add(new Rule(
                        cells[0].trim(),
                        cells[1].trim(),
                        cells[2].trim(),
                        Pattern.compile(cells[3]),
                        cells.length > 4 ? cells[4].trim() : "",
                        cells.length > 5 ? cells[5].trim() : ""));
            } catch (PatternSyntaxException e) {
                rejected.add(cells[0].trim() + ": " + e.getDescription());
            }
        }
        return new PatternRules(rules, rejected);
    }

    List<Rule> rules() {
        return rules;
    }

    List<String> rejected() {
        return rejected;
    }

    boolean isEmpty() {
        return rules.isEmpty();
    }

    /** {@return the ids of the rules whose regex finds a match in the source region, in table order} */
    List<String> idsFor(String region) {
        if (region == null || region.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Rule rule : rules) {
            if (rule.pattern().matcher(region).find()) {
                ids.add(rule.id());
            }
        }
        return ids;
    }
}
