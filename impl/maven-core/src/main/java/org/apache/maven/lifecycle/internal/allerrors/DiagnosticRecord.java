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

import java.util.List;
import java.util.Objects;

/**
 * One diagnostic of an all-errors build. Absent text values are {@code "-"}, absent numbers {@code 0}.
 *
 * @param projectKey {@code groupId:artifactId:version} of the module (not reported; used for classification)
 * @param module the module name in the report
 * @param phase the lifecycle phase of the producing mojo, e.g. {@code compile}
 * @param tool {@code javac}, {@code surefire}, {@code failsafe} or {@code maven} or a plugin goal
 * @param file the source file relative to the top-level project directory, {@code /}-separated
 * @param line the 1-based line, or 0
 * @param column the 1-based column, or 0
 * @param severity {@code error}, {@code warning} or {@code note}
 * @param code the tool's key, e.g. {@code compiler.err.cant.resolve.location}, or an exception type
 * @param message the message without the code
 * @param cascade whether the record mentions a symbol of a failed upstream module
 * @param packageName the package declared by the source file, {@code (default)}, or {@code "-"}
 * @param patterns ids of pattern rules matching the source region of the record
 * @param isolated whether crash isolation found the record ({@link CrashIsolation}): a diagnostic of the sources
 *     javac did not crash on that the crashed compilation had not reported, or the crash of one file
 */
public record DiagnosticRecord(
        String projectKey,
        String module,
        String phase,
        String tool,
        String file,
        int line,
        int column,
        String severity,
        String code,
        String message,
        boolean cascade,
        String packageName,
        List<String> patterns,
        boolean isolated) {

    public static final String ERROR = "error";
    public static final String WARNING = "warning";
    public static final String NOTE = "note";
    static final String NONE = "-";

    public DiagnosticRecord {
        projectKey = Objects.requireNonNull(projectKey, "projectKey");
        module = text(module);
        phase = text(phase);
        tool = text(tool);
        file = text(file);
        severity = text(severity);
        code = text(code);
        message = text(message);
        packageName = text(packageName);
        patterns = patterns != null ? List.copyOf(patterns) : List.of();
    }

    /** A record that crash isolation did not find. */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public DiagnosticRecord(
            String projectKey,
            String module,
            String phase,
            String tool,
            String file,
            int line,
            int column,
            String severity,
            String code,
            String message,
            boolean cascade,
            String packageName,
            List<String> patterns) {
        this(
                projectKey,
                module,
                phase,
                tool,
                file,
                line,
                column,
                severity,
                code,
                message,
                cascade,
                packageName,
                patterns,
                false);
    }

    /** {@return whether this record is an error} */
    public boolean isError() {
        return ERROR.equals(severity);
    }

    /** {@return a copy with the given cascade flag} */
    DiagnosticRecord withCascade(boolean value) {
        return value == cascade
                ? this
                : new DiagnosticRecord(
                        projectKey,
                        module,
                        phase,
                        tool,
                        file,
                        line,
                        column,
                        severity,
                        code,
                        message,
                        value,
                        packageName,
                        patterns,
                        isolated);
    }

    /** {@return a copy with the given message, or this record when the message is unchanged} */
    DiagnosticRecord withMessage(String newMessage) {
        return Objects.equals(newMessage, message)
                ? this
                : new DiagnosticRecord(
                        projectKey,
                        module,
                        phase,
                        tool,
                        file,
                        line,
                        column,
                        severity,
                        code,
                        newMessage,
                        cascade,
                        packageName,
                        patterns,
                        isolated);
    }

    /** {@return a copy with the given code, package and pattern ids} */
    DiagnosticRecord withFacts(String newCode, String newPackage, List<String> newPatterns) {
        return new DiagnosticRecord(
                projectKey,
                module,
                phase,
                tool,
                file,
                line,
                column,
                severity,
                newCode,
                message,
                cascade,
                newPackage,
                newPatterns,
                isolated);
    }

    /** {@return a copy with the given isolation flag, or this record when it is unchanged} */
    DiagnosticRecord withIsolated(boolean value) {
        return value == isolated
                ? this
                : new DiagnosticRecord(
                        projectKey,
                        module,
                        phase,
                        tool,
                        file,
                        line,
                        column,
                        severity,
                        code,
                        message,
                        cascade,
                        packageName,
                        patterns,
                        value);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? NONE : value;
    }
}
