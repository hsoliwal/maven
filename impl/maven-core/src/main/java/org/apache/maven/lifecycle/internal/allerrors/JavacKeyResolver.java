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

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recovers javac's diagnostic key (e.g. {@code compiler.err.cant.resolve.location}) from a message text.
 *
 * <p>maven-compiler-plugin 3.x passes javac's {@code javax.tools.Diagnostic} on as path, position, kind and
 * {@code getMessage()} only; {@code getCode()} is dropped, and {@code -XDrawDiagnostics} does not change
 * {@code getMessage()}. The running JDK's own message templates ({@code com.sun.tools.javac.resources.compiler}, read
 * as class bytes from {@code jdk.compiler} because the package is not exported) are turned into patterns, and a
 * message gets the key of the matching template with the most literal text, among {@code compiler.err.*},
 * {@code compiler.warn.*} or {@code compiler.note.*} by severity. A message no template matches has no key.
 * Messages in a non-English locale match only if the JDK has that language's bundle. Templates with fewer than
 * four literal characters (e.g. {@code {0}}) carry no evidence and are not used.
 */
final class JavacKeyResolver {
    private static final String BUNDLE = "com.sun.tools.javac.resources.compiler";
    private static final String DOCLINT_BUNDLE = "jdk.javadoc.internal.doclint.resources.doclint";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^{}]*}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LINT_PREFIX = Pattern.compile("^\\[[a-z][a-z0-9-]*] ");
    private static final int MIN_LITERAL = 4;
    private static final JavacKeyResolver JDK = new JavacKeyResolver(jdkTemplates("jdk.compiler", BUNDLE));
    private static final JavacKeyResolver DOCLINT = new JavacKeyResolver(
            jdkTemplates("jdk.javadoc", DOCLINT_BUNDLE), key -> key.startsWith("dc."), severity -> "dc.");

    /** One key's template as a pattern; {@code literal} counts its literal characters. */
    record Template(String key, Pattern pattern, String anchor, int literal) {}

    private final List<Template> templates;
    private final Function<String, String> prefixOf;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    /**
     * @param messages javac message keys and templates; one key may have several (one per language)
     */
    JavacKeyResolver(List<Map.Entry<String, String>> messages) {
        this(
                messages,
                key -> key.startsWith("compiler.err.")
                        || key.startsWith("compiler.warn.")
                        || key.startsWith("compiler.note."),
                JavacKeyResolver::javacPrefix);
    }

    /**
     * @param messages message keys and templates
     * @param keep which keys are candidates
     * @param prefixOf the key prefix a message of a severity must have
     */
    JavacKeyResolver(
            List<Map.Entry<String, String>> messages, Predicate<String> keep, Function<String, String> prefixOf) {
        this.prefixOf = prefixOf;
        List<Template> list = new ArrayList<>();
        for (Map.Entry<String, String> message : messages) {
            String key = message.getKey();
            if (keep.test(key)) {
                Template template = template(key, message.getValue());
                if (template.literal() >= MIN_LITERAL) {
                    list.add(template);
                }
            }
        }
        list.sort(Comparator.comparingInt(Template::literal).reversed().thenComparing(Template::key));
        this.templates = List.copyOf(list);
    }

    /** {@return the resolver over the running JDK's javac messages; empty when they cannot be read} */
    static JavacKeyResolver jdk() {
        return JDK;
    }

    /** {@return the resolver over the running JDK's DocLint messages (keys {@code dc.*})} */
    static JavacKeyResolver doclint() {
        return DOCLINT;
    }

    private static String javacPrefix(String severity) {
        return switch (severity) {
            case DiagnosticRecord.ERROR -> "compiler.err.";
            case DiagnosticRecord.WARNING -> "compiler.warn.";
            default -> "compiler.note.";
        };
    }

    int size() {
        return templates.size();
    }

    /**
     * Resolves a key.
     *
     * @param severity {@code error}, {@code warning} or {@code note}
     * @param message the message as javac's {@code Diagnostic.getMessage} gave it
     * @return the key of the most specific matching template
     */
    Optional<String> resolve(String severity, String message) {
        if (message == null || message.isBlank() || templates.isEmpty()) {
            return Optional.empty();
        }
        String prefix = prefixOf.apply(severity);
        String text = LINT_PREFIX.matcher(normalize(message)).replaceFirst("");
        String key = cache.computeIfAbsent(prefix + '\u0000' + text, k -> match(prefix, text));
        return key.isEmpty() ? Optional.empty() : Optional.of(key);
    }

    private String match(String prefix, String text) {
        for (Template template : templates) {
            if (template.key().startsWith(prefix)
                    && text.contains(template.anchor())
                    && template.pattern().matcher(text).matches()) {
                return template.key();
            }
        }
        return "";
    }

    static Template template(String key, String text) {
        String body = normalize(text.replace("''", "'"));
        StringBuilder regex = new StringBuilder();
        String anchor = "";
        int literal = 0;
        int last = 0;
        Matcher placeholder = PLACEHOLDER.matcher(body);
        while (placeholder.find()) {
            String part = body.substring(last, placeholder.start());
            regex.append(Pattern.quote(part)).append("(.*?)");
            anchor = part.strip().length() > anchor.length() ? part.strip() : anchor;
            literal += part.strip().length();
            last = placeholder.end();
        }
        String tail = body.substring(last);
        regex.append(Pattern.quote(tail));
        anchor = tail.strip().length() > anchor.length() ? tail.strip() : anchor;
        literal += tail.strip().length();
        return new Template(key, Pattern.compile(regex.toString(), Pattern.DOTALL), anchor, literal);
    }

    private static String normalize(String text) {
        return WHITESPACE.matcher(text.strip()).replaceAll(" ");
    }

    /** Reads the JDK's English and, if present, default-language messages of a bundle of a JDK module. */
    private static List<Map.Entry<String, String>> jdkTemplates(String module, String bundleName) {
        List<Map.Entry<String, String>> messages = new ArrayList<>();
        Optional<Module> compiler = ModuleLayer.boot().findModule(module);
        if (compiler.isEmpty()) {
            return messages;
        }
        for (String name :
                List.of(bundleName, bundleName + '_' + Locale.getDefault().getLanguage())) {
            ResourceBundle bundle = load(compiler.get(), name);
            if (bundle != null) {
                for (String key : Collections.list(bundle.getKeys())) {
                    if (bundle.getObject(key) instanceof String text) {
                        messages.add(Map.entry(key, text));
                    }
                }
            }
        }
        return messages;
    }

    private static ResourceBundle load(Module compiler, String name) {
        try (InputStream in = compiler.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                return null;
            }
            byte[] bytes = in.readAllBytes();
            // the copy is defined here first: parent-first delegation would return the module's own, unexported class
            ClassLoader loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
                @Override
                protected Class<?> loadClass(String className, boolean resolve) throws ClassNotFoundException {
                    if (!className.equals(name)) {
                        return super.loadClass(className, resolve);
                    }
                    synchronized (getClassLoadingLock(className)) {
                        Class<?> loaded = findLoadedClass(className);
                        return loaded != null ? loaded : defineClass(className, bytes, 0, bytes.length);
                    }
                }
            };
            Object bundle = loader.loadClass(name).getDeclaredConstructor().newInstance();
            return bundle instanceof ResourceBundle resourceBundle ? resourceBundle : null;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }
}
