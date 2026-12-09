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

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

/**
 * Opt-in ({@value AllErrorsMode#SUPERTYPE_CASCADE}): marks CASCADE a javac error that javac cannot establish while a
 * type it rests on is erroneous because of a failed upstream module. The message of such an error names no symbol,
 * so {@link CascadeClassifier} cannot mark it. A record is marked when a record of its module, phase and file that
 * {@link CascadeClassifier} marked CASCADE lies in a span the error rests on; it takes that record's cause:
 *
 * <ul>
 *   <li>{@value #OVERRIDE} (an {@code @Override} method) and {@value #ABSTRACT} (a class that does not implement an
 *       abstract method): the supertypes of the innermost class at the error, its {@code extends} and
 *       {@code implements} clauses (type arguments included), or the class instantiated by an anonymous class. With
 *       an erroneous supertype javac does not know the inherited methods, so neither error is established;
 *   <li>{@value #RECURSIVE} (a {@code this(...)} call javac resolved to its own constructor): the arguments of that
 *       call and the parameters of the constructors of its class that take that many arguments (by arity, varargs
 *       included). With an erroneous argument or parameter type the overload javac picks is not established; a
 *       constructor that cannot take that many arguments is never picked.
 * </ul>
 *
 * <p>The spans come from javac's own parser (parse only, no attribution), and positions are compared as javac reports
 * them: line, and column with tabs expanded to multiples of 8. Only the direct supertypes count: an error that follows
 * from an erroneous supertype of a supertype stays a root, as does one next to a root that is not CASCADE. A source
 * that cannot be read or parsed marks nothing. Without the option nothing changes.
 */
final class SupertypeCascade {
    static final String OVERRIDE = "compiler.err.method.does.not.override.superclass";
    static final String ABSTRACT = "compiler.err.does.not.override.abstract";
    static final String RECURSIVE = "compiler.err.recursive.ctor.invocation";
    static final Set<String> CODES = Set.of(OVERRIDE, ABSTRACT, RECURSIVE);
    private static final int TAB = 8;

    /** A parsed source: its text, its tree and the positions of its trees. */
    private record Unit(Path file, String text, CompilationUnitTree tree, SourcePositions positions) {
        /** {@return the position of a character offset, as {@link #position} encodes it} */
        long at(long offset) {
            LineMap lines = tree.getLineMap();
            long line = lines.getLineNumber(offset);
            int column = 0;
            for (long i = lines.getStartPosition(line); i < offset && i < text.length(); i++) {
                column = text.charAt((int) i) == '\t' ? (column / TAB + 1) * TAB : column + 1;
            }
            return position((int) line, column + 1);
        }

        /** {@return the span of a tree: start inclusive, end exclusive, empty when the tree has no position} */
        long[] span(Tree node) {
            long start = positions.getStartPosition(tree, node);
            long end = positions.getEndPosition(tree, node);
            return start < 0 || end < start ? new long[] {0, 0} : new long[] {at(start), at(end)};
        }

        /** {@return whether a constructor with these parameters takes that many arguments, by arity alone} */
        boolean accepts(List<? extends VariableTree> parameters, int arguments) {
            if (parameters.size() == arguments) {
                return true;
            }
            if (parameters.isEmpty()) {
                return false;
            }
            VariableTree last = parameters.get(parameters.size() - 1);
            long start = positions.getStartPosition(tree, last);
            long end = positions.getEndPosition(tree, last);
            boolean varargs = start >= 0
                    && end <= text.length()
                    && start <= end
                    && text.substring((int) start, (int) end).contains("...");
            return varargs && arguments >= parameters.size() - 1;
        }
    }

    private Unit last;

    /** {@return a line and column (both from 1) as one number that orders positions in a file} */
    static long position(int line, int column) {
        return ((long) line << 32) | (column & 0xffffffffL);
    }

    /**
     * {@return the records, each candidate marked CASCADE with the cause of the CASCADE record its error rests on}
     *
     * @param classified the records as {@link CascadeClassifier} classified them, in order
     * @param code the javac key of a record, {@code null} when not known
     * @param source the source file of a record, {@code null} when it has none
     */
    List<CascadeClassifier.Classified> apply(
            List<CascadeClassifier.Classified> classified,
            Function<DiagnosticRecord, String> code,
            Function<DiagnosticRecord, Path> source) {
        Map<List<String>, List<CascadeClassifier.Classified>> cascades = new HashMap<>();
        for (CascadeClassifier.Classified item : classified) {
            DiagnosticRecord record = item.record();
            if (record.cascade() && "javac".equals(record.tool()) && record.line() > 0) {
                cascades.computeIfAbsent(key(record), k -> new ArrayList<>()).add(item);
            }
        }
        List<CascadeClassifier.Classified> result = new ArrayList<>(classified.size());
        for (CascadeClassifier.Classified item : classified) {
            DiagnosticRecord record = item.record();
            List<CascadeClassifier.Classified> near = cascades.get(key(record));
            String key = near == null || record.cascade() || !record.isError() ? null : code.apply(record);
            Path file = key != null && CODES.contains(key) ? source.apply(record) : null;
            CascadeClassifier.Classified cause = file != null ? cause(file, key, record, near) : null;
            result.add(
                    cause == null
                            ? item
                            : new CascadeClassifier.Classified(
                                    record.withCascade(true), cause.suspect(), cause.token()));
        }
        last = null;
        return result;
    }

    private static List<String> key(DiagnosticRecord record) {
        return List.of(record.projectKey(), record.phase(), record.tool(), record.file());
    }

    /** {@return the first CASCADE record (in report order) in a span the error rests on, else {@code null}} */
    private CascadeClassifier.Classified cause(
            Path file, String code, DiagnosticRecord record, List<CascadeClassifier.Classified> near) {
        List<long[]> spans = spans(file, code, position(record.line(), Math.max(record.column(), 1)));
        for (CascadeClassifier.Classified candidate : near) {
            long at = position(
                    candidate.record().line(), Math.max(candidate.record().column(), 1));
            if (spans.stream().anyMatch(span -> span[0] <= at && at < span[1])) {
                return candidate;
            }
        }
        return null;
    }

    /** {@return the spans the error of a code at a position of a source rests on, empty when none is found} */
    List<long[]> spans(Path file, String code, long at) {
        Unit unit = parse(file);
        if (unit == null) {
            return List.of();
        }
        Finder finder = new Finder(unit, at);
        finder.scan(unit.tree(), null);
        List<long[]> spans = new ArrayList<>();
        if (RECURSIVE.equals(code)) {
            if (finder.call != null && finder.type != null) {
                int arguments = finder.call.getArguments().size();
                finder.call.getArguments().forEach(argument -> spans.add(unit.span(argument)));
                finder.type.getMembers().stream()
                        .filter(MethodTree.class::isInstance)
                        .map(MethodTree.class::cast)
                        .filter(method -> method.getName().contentEquals("<init>"))
                        .filter(constructor -> unit.accepts(constructor.getParameters(), arguments))
                        .forEach(constructor -> constructor.getParameters().forEach(p -> spans.add(unit.span(p))));
            }
        } else if (finder.type != null) {
            if (finder.anonymous != null) {
                spans.add(unit.span(finder.anonymous.getIdentifier()));
            }
            if (finder.type.getExtendsClause() != null) {
                spans.add(unit.span(finder.type.getExtendsClause()));
            }
            finder.type.getImplementsClause().forEach(type -> spans.add(unit.span(type)));
        }
        return spans;
    }

    /** {@return the parsed source, the last one again for the same file, {@code null} when it cannot be parsed} */
    private Unit parse(Path file) {
        if (last != null && last.file().equals(file)) {
            return last;
        }
        last = null;
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JavaFileObject object = new SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return text;
                }
            };
            JavacTask task = (JavacTask)
                    javac.getTask(Writer.nullWriter(), null, d -> {}, List.of("-proc:none"), null, List.of(object));
            CompilationUnitTree tree = task.parse().iterator().next();
            last = new Unit(file, text, tree, Trees.instance(task).getSourcePositions());
            return last;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Finds the innermost class and the innermost {@code this(...)} call that contain a position. */
    private static final class Finder extends TreePathScanner<Void, Void> {
        private final Unit unit;
        private final long at;
        private long typeStart = Long.MIN_VALUE;
        private long callStart = Long.MIN_VALUE;
        ClassTree type;
        NewClassTree anonymous;
        MethodInvocationTree call;

        Finder(Unit unit, long at) {
            this.unit = unit;
            this.at = at;
        }

        @Override
        public Void visitClass(ClassTree node, Void unused) {
            long[] span = unit.span(node);
            if (span[0] <= at && at < span[1] && span[0] >= typeStart) {
                typeStart = span[0];
                type = node;
                Tree parent = getCurrentPath().getParentPath().getLeaf();
                anonymous = parent instanceof NewClassTree created && created.getClassBody() == node ? created : null;
            }
            return super.visitClass(node, unused);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
            long[] span = unit.span(node);
            if (node.getMethodSelect() instanceof IdentifierTree name
                    && name.getName().contentEquals("this")
                    && span[0] <= at
                    && at < span[1]
                    && span[0] >= callStart) {
                callStart = span[0];
                call = node;
            }
            return super.visitMethodInvocation(node, unused);
        }
    }
}
