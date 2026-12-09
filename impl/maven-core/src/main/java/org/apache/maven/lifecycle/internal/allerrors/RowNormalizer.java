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

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The comparison key of a row message for {@code DiagnosticsCompare --per-module --normalize}. Two runs of one tree
 * then compare equal when their rows differ only in text that depends on the machine or the JVM rather than on the
 * sources. The reports are not changed: the raw text stays in them, only the key is normalised.
 *
 * <ul>
 *   <li>Each local repository directory given with {@code --repo=<dir>} becomes {@value #REPOSITORY}, with either
 *       separator, case ignored for a path with a drive letter. A message that names a dependency jar (for instance
 *       {@code compiler.err.preview.feature.disabled.classfile}) names it under the local repository of its run.
 *   <li>The checkout root of the report ({@code info.checkoutPath}) becomes {@value CheckoutRoot#TOKEN}, which a
 *       report written with {@code identity.checkoutRoot} has already done when it was written.
 *   <li>In a {@code compiler.crash} row, an exception part of the message keeps only its class:
 *       {@code caused by: java.lang.NullPointerException: Cannot load ...} becomes
 *       {@code caused by: java.lang.NullPointerException}. The other parts stay. An exception's detail text can
 *       come and go with the state of the JVM: HotSpot drops the helpful NullPointerException message at a throw site
 *       it has optimised ({@code -XX:+OmitStackTraceInFastThrow}).
 * </ul>
 */
final class RowNormalizer {
    static final String REPOSITORY = "${repo}";
    static final String PART_SEPARATOR = " | ";

    /** An exception part: optional {@code caused by: }, a package-qualified class name, optional {@code : detail}. */
    private static final Pattern EXCEPTION =
            Pattern.compile("((?:caused by: )?(?:[a-z_][\\w$]*\\.)+[A-Z][\\w$]*)(?:: .*)?", Pattern.DOTALL);

    private final List<CheckoutRoot> directories = new ArrayList<>();

    /**
     * @param repositories the local repository directories to replace, as given
     * @param checkoutPath the checkout root of the report with {@code /} separators, {@code null} or {@code unknown}
     *     for none
     */
    RowNormalizer(List<String> repositories, String checkoutPath) {
        for (String repository : repositories) {
            directories.add(directory(repository, REPOSITORY));
        }
        if (checkoutPath != null && !"unknown".equals(checkoutPath)) {
            directories.add(directory(checkoutPath, CheckoutRoot.TOKEN));
        }
    }

    private static CheckoutRoot directory(String path, String token) {
        boolean drive = path.length() > 1 && path.charAt(1) == ':';
        return new CheckoutRoot(Paths.get(path), drive, token);
    }

    /** {@return the key of a message cell: the escapes undone, the directories replaced, crash details dropped} */
    String message(String cell, boolean crash) {
        String text = DiagnosticsReport.uncell(cell);
        for (CheckoutRoot directory : directories) {
            text = directory.strip(text);
        }
        return crash ? crashKey(text) : text;
    }

    /** {@return a {@code compiler.crash} message with the detail text of each exception part dropped} */
    static String crashKey(String message) {
        return Arrays.stream(message.split(Pattern.quote(PART_SEPARATOR), -1))
                .map(RowNormalizer::exceptionClass)
                .collect(Collectors.joining(PART_SEPARATOR));
    }

    private static String exceptionClass(String part) {
        Matcher matcher = EXCEPTION.matcher(part);
        return matcher.matches() ? matcher.group(1) : part;
    }
}
