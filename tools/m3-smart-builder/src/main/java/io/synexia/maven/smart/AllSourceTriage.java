/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Non-mutating diagnostic views. The complete syntax report remains authoritative;
 * a policy merely groups referenced findings into bounded, review-only LLM batches.
 */
public final class AllSourceTriage {
    private static final int MAX_BATCHES = 8192;
    private static final int MAX_RULES = 64;
    private static final int MAX_RULE_CHARS = 128;
    private static final Set<String> ALLOWED_SEVERITIES = Set.of("ERROR", "WARNING", "MANDATORY_WARNING");

    private AllSourceTriage() { }

    public static final class Policy {
        private final List<String> codeGlobs;
        private final List<Pattern> codeMatchers;
        private final Set<String> severities;
        private final int maxPerBatch;
        private final AllSourceSelection focus;

        private Policy(List<String> codes, Set<String> severities, int maxPerBatch,
                       AllSourceSelection focus) {
            this.codeGlobs = List.copyOf(codes);
            this.codeMatchers = codes.stream().map(AllSourceTriage::glob).toList();
            this.severities = Set.copyOf(severities);
            this.maxPerBatch = maxPerBatch;
            this.focus = focus;
        }

        public static Policy of(String codeGlobs, String severities, int maxPerBatch) {
            return of(codeGlobs, severities, maxPerBatch, AllSourceSelection.of(null, null, null));
        }

        public static Policy of(String codeGlobs, String severities, int maxPerBatch,
                                AllSourceSelection focus) {
            if (focus == null) throw new IllegalArgumentException("explicit repair focus required");
            if (maxPerBatch < 1 || maxPerBatch > 256) {
                throw new IllegalArgumentException("lint batch size must be 1..256");
            }
            List<String> codes = values(codeGlobs);
            for (String code : codes) {
                if (!code.matches("[A-Za-z0-9_.?*\\-]+")) {
                    throw new IllegalArgumentException("diagnostic code selection accepts only compiler-code globs");
                }
            }
            Set<String> levels = new TreeSet<>();
            for (String level : values(severities)) {
                if (!ALLOWED_SEVERITIES.contains(level)) {
                    throw new IllegalArgumentException("invalid diagnostic severity: " + level);
                }
                levels.add(level);
            }
            if (levels.isEmpty()) levels.addAll(ALLOWED_SEVERITIES);
            return new Policy(codes, levels, maxPerBatch, focus);
        }

        private Disposition classify(AllSourceLint.Problem finding) {
            if (!severities.contains(finding.severity())) return Disposition.OUTSIDE;
            if (!codeMatchers.isEmpty()) {
                boolean codeMatched = false;
                for (Pattern matcher : codeMatchers) {
                    if (matcher.matcher(finding.code()).matches()) {
                        codeMatched = true;
                        break;
                    }
                }
                if (!codeMatched) return Disposition.OUTSIDE;
            }
            if (!focus.includesPath(finding.path())) return Disposition.OUTSIDE;
            // Javac may emit a synthetic <error> package identifier even when
            // the AST node's kind is IDENTIFIER. Expose this as unknown identity,
            // not as a known package outside the selected repair focus.
            if (focus.restrictsPackages() && !finding.packageIdentityKnown()) return Disposition.UNKNOWN;
            return focus.includesPackage(finding.packageName())
                    ? Disposition.SELECTED : Disposition.OUTSIDE;
        }

        boolean selects(AllSourceLint.Problem finding) {
            return classify(finding) == Disposition.SELECTED;
        }

        String json() {
            return "{\"codeGlobs\":" + array(codeGlobs)
                    + ",\"severities\":" + array(severities.stream().sorted().toList())
                    + ",\"maxPerBatch\":" + maxPerBatch
                    + ",\"repairFocus\":" + focus.json() + "}";
        }
    }

    private enum Disposition { SELECTED, OUTSIDE, UNKNOWN }

    private record Key(String packageName, String code, String severity) { }

    public record Batch(String packageName, String code, String severity,
                        int part, int fileCount, List<Integer> diagnosticIndices) {
        String json() {
            return "{\"package\":" + TinyJson.quote(packageName)
                    + ",\"code\":" + TinyJson.quote(code)
                    + ",\"severity\":" + TinyJson.quote(severity)
                    + ",\"part\":" + part
                    + ",\"files\":" + fileCount
                    + ",\"count\":" + diagnosticIndices.size()
                    + ",\"diagnosticIndices\":" + numbers(diagnosticIndices)
                    + "}";
        }
    }

    public record Plan(String sourceReportSha256, int totalDiagnostics, int selectedDiagnostics,
                       Policy policy, List<Integer> outsideIndices, List<Integer> unknownIndices,
                       List<Batch> batches) {
        public Plan {
            outsideIndices = List.copyOf(outsideIndices);
            unknownIndices = List.copyOf(unknownIndices);
            batches = List.copyOf(batches);
            if (selectedDiagnostics + outsideIndices.size() + unknownIndices.size() != totalDiagnostics) {
                throw new IllegalArgumentException("repair view lost original diagnostics");
            }
        }
        public String json() {
            StringBuilder out = new StringBuilder("{\"schema\":\"m3.smart.lint-triage.v1\",")
                    .append("\"mode\":\"review-only\",")
                    .append("\"grouping\":\"package+diagnostic-code+severity\",")
                    .append("\"groupIsRootCauseProof\":false,")
                    .append("\"completeSemanticAnalysis\":false,")
                    .append("\"sourceReportSha256\":").append(TinyJson.quote(sourceReportSha256))
                    .append(",\"viewPolicy\":").append(policy.json())
                    .append(",\"totalDiagnostics\":").append(totalDiagnostics)
                    .append(",\"selectedDiagnostics\":").append(selectedDiagnostics)
                    .append(",\"notSelectedByView\":").append(totalDiagnostics - selectedDiagnostics)
                    .append(",\"outsideFocusDiagnostics\":").append(outsideIndices.size())
                    .append(",\"unknownFocusDiagnostics\":").append(unknownIndices.size())
                    .append(",\"outsideDiagnosticIndices\":").append(numbers(outsideIndices))
                    .append(",\"unknownDiagnosticIndices\":").append(numbers(unknownIndices))
                    .append(",\"batches\":[");
            for (int i = 0; i < batches.size(); i++) {
                if (i > 0) out.append(',');
                out.append(batches.get(i).json());
            }
            return out.append("]}\n").toString();
        }
    }

    public static Plan plan(AllSourceLint.Result report, Policy policy) {
        if (report == null || policy == null) throw new IllegalArgumentException("report and policy required");
        // Tree ordering is independent of HashMap iteration order and filesystem traversal.
        Comparator<Key> order = Comparator.comparing(Key::packageName)
                .thenComparing(Key::code).thenComparing(Key::severity);
        Map<Key, List<Integer>> groups = new TreeMap<>(order);
        List<AllSourceLint.Problem> findings = report.diagnostics();
        int selected = 0;
        List<Integer> outside = new ArrayList<>();
        List<Integer> unknown = new ArrayList<>();
        for (int i = 0; i < findings.size(); i++) {
            var finding = findings.get(i);
            Disposition state = policy.classify(finding);
            if (state == Disposition.OUTSIDE) {
                outside.add(i);
                continue;
            }
            if (state == Disposition.UNKNOWN) {
                unknown.add(i);
                continue;
            }
            groups.computeIfAbsent(new Key(finding.packageName(), finding.code(), finding.severity()),
                    unused -> new ArrayList<>()).add(i);
            selected++;
        }
        List<Batch> batches = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            Key key = entry.getKey();
            List<Integer> indexes = entry.getValue();
            for (int offset = 0, part = 1; offset < indexes.size(); offset += policy.maxPerBatch, part++) {
                if (batches.size() >= MAX_BATCHES) {
                    throw new IllegalArgumentException("lint repair batch limit exceeded; narrow selectors");
                }
                List<Integer> slice = List.copyOf(indexes.subList(offset,
                        Math.min(offset + policy.maxPerBatch, indexes.size())));
                Set<String> paths = new TreeSet<>();
                for (int index : slice) paths.add(findings.get(index).path());
                batches.add(new Batch(key.packageName(), key.code(), key.severity(), part,
                        paths.size(), slice));
            }
        }
        return new Plan(Hashes.sha256(report.json().getBytes(StandardCharsets.UTF_8)),
                findings.size(), selected, policy, outside, unknown, batches);
    }

    private static List<String> values(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        String[] split = csv.split(",", -1);
        if (split.length > MAX_RULES) throw new IllegalArgumentException("too many lint view rules");
        List<String> result = new ArrayList<>();
        for (String item : split) {
            String rule = item.trim();
            if (rule.isEmpty() || rule.length() > MAX_RULE_CHARS) {
                throw new IllegalArgumentException("invalid lint view rule");
            }
            result.add(rule);
        }
        return List.copyOf(result);
    }

    private static Pattern glob(String code) {
        StringBuilder pattern = new StringBuilder("^");
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '*') pattern.append(".*");
            else if (c == '?') pattern.append('.');
            else {
                if (c == '.') pattern.append("\\.");
                else pattern.append(c);
            }
        }
        return Pattern.compile(pattern.append('$').toString());
    }

    private static String array(List<String> strings) {
        StringBuilder out = new StringBuilder("[");
        for (String s : strings) {
            if (out.length() > 1) out.append(',');
            out.append(TinyJson.quote(s));
        }
        return out.append(']').toString();
    }

    private static String numbers(List<Integer> values) {
        StringBuilder out = new StringBuilder("[");
        for (Integer value : values) {
            if (out.length() > 1) out.append(',');
            out.append(value);
        }
        return out.append(']').toString();
    }
}
