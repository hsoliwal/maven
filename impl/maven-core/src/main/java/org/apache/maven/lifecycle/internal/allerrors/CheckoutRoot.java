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

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Replaces the absolute path of the checkout root in message text with {@value #TOKEN}, so that a report row does
 * not depend on where the tree is checked out (file columns are already relative to the root). Both separators
 * match, as does the {@code /} before a drive letter in {@code file:/D:/...}; on Windows case is ignored.
 * {@link RowNormalizer} uses it with another token for the local repository directories of a comparison.
 */
final class CheckoutRoot {
    static final String TOKEN = "${rootDirectory}";

    private final Pattern pattern;

    private final boolean ignoreCase;

    private final String token;

    /**
     * @param root the absolute checkout root; a file system root (no name element) replaces nothing
     */
    CheckoutRoot(Path root) {
        this(root, File.separatorChar == '\\');
    }

    CheckoutRoot(Path root, boolean ignoreCase) {
        this(root, ignoreCase, TOKEN);
    }

    /**
     * @param root the absolute directory to replace; a file system root (no name element) replaces nothing
     * @param ignoreCase whether case is ignored
     * @param token the replacement
     */
    CheckoutRoot(Path root, boolean ignoreCase, String token) {
        this.ignoreCase = ignoreCase;
        this.token = token;
        if (root == null || root.getNameCount() == 0) {
            this.pattern = null;
            return;
        }
        String text = root.toString();
        String body =
                Arrays.stream(text.split("[\\\\/]+", -1)).map(Pattern::quote).collect(Collectors.joining("[\\\\/]"));
        String drive = text.length() > 1 && text.charAt(1) == ':' ? "(?:/(?=[A-Za-z]:))?" : "";
        this.pattern = Pattern.compile(
                drive + body + "(?=[\\\\/]|$|[\\s\"'<>|;,)\\]])", ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
    }

    /**
     * {@return how messages are normalised, recorded in the report identity: {@value #TOKEN}, followed by
     * {@code ,ignoreCase} on Windows, or {@code none} for a file system root}
     */
    String describe() {
        return pattern == null ? "none" : ignoreCase ? token + ",ignoreCase" : token;
    }

    /** {@return the text with every occurrence of the root replaced, or the text itself} */
    String strip(String text) {
        if (pattern == null || text == null || text.isEmpty()) {
            return text;
        }
        return pattern.matcher(text).replaceAll(Matcher.quoteReplacement(token));
    }
}
