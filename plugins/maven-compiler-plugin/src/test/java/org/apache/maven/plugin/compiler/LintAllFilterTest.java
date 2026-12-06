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
package org.apache.maven.plugin.compiler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LintAllFilterTest {

    private static final String A = "src/main/java/com/acme/foo/A.java";
    private static final String B = "src/main/java/com/acme/foo/bar/BRecipe.java";
    private static final String C = "src/main/java/com/other/C.java";

    @Test
    void noFilterRecordsEverything() {
        LintAllFilter filter = LintAllFilter.NONE;
        assertFalse(filter.restrictsSources());
        assertTrue(filter.matchesSource(A, "com.acme.foo"));
        assertTrue(filter.matchesSource(C, null));
        assertTrue(filter.matchesCode("compiler.err.cant.resolve.location"));
        assertTrue(filter.matchesCode(null));
    }

    @Test
    void packageSelectsThatPackageOnly() {
        LintAllFilter filter = new LintAllFilter("com.acme.foo", null, null, null);
        assertTrue(filter.restrictsSources());
        assertTrue(filter.matchesSource(A, "com.acme.foo"));
        assertFalse(filter.matchesSource(B, "com.acme.foo.bar"));
        assertFalse(filter.matchesSource(C, "com.other"));
        assertFalse(filter.matchesSource(A, null), "a source outside every source root has no package");
    }

    @Test
    void packageWildcardSelectsSubpackages() {
        LintAllFilter filter = new LintAllFilter(" com.acme.foo.** , com.other ", null, null, null);
        assertTrue(filter.matchesSource(A, "com.acme.foo"));
        assertTrue(filter.matchesSource(B, "com.acme.foo.bar"));
        assertTrue(filter.matchesSource(C, "com.other"));
        assertFalse(filter.matchesSource("x", "com.acme.foobar"), "a sibling with a common prefix is not a subpackage");
        assertTrue(new LintAllFilter("**", null, null, null).matchesPackage(""));
        assertTrue(new LintAllFilter(" ", null, null, null).matchesSource("x", "any"), "blank means no filter");
    }

    @Test
    void includesAndExcludesAreAntGlobsRelativeToTheModule() {
        LintAllFilter includes = new LintAllFilter(null, "**/*Recipe*.java", null, null);
        assertTrue(includes.matchesSource(B, "com.acme.foo.bar"));
        assertFalse(includes.matchesSource(A, "com.acme.foo"));

        LintAllFilter excludes = new LintAllFilter(null, null, "src/main/java/com/acme/**", null);
        assertFalse(excludes.matchesSource(A, "com.acme.foo"));
        assertFalse(excludes.matchesSource(B, "com.acme.foo.bar"));
        assertTrue(excludes.matchesSource(C, "com.other"));

        LintAllFilter singleStar = new LintAllFilter(null, "src/main/java/com/*/C.java", null, null);
        assertTrue(singleStar.matchesSource(C, "com.other"));
        assertFalse(singleStar.matchesSource(A, "com.acme.foo"), "* does not cross directories");

        LintAllFilter directory = new LintAllFilter(null, "src/main/java/com/other/", null, null);
        assertTrue(directory.matchesSource(C, "com.other"), "a trailing / means everything below");
        assertTrue(new LintAllFilter(null, "**/?.java", null, null).matchesSource(A, "com.acme.foo"));
    }

    @Test
    void codesAreGlobsOnTheDiagnosticCode() {
        LintAllFilter filter =
                new LintAllFilter(null, null, null, "compiler.err.cant.resolve*,compiler.err.prob.found.req");
        assertFalse(filter.restrictsSources());
        assertTrue(filter.matchesCode("compiler.err.cant.resolve.location"));
        assertTrue(filter.matchesCode("compiler.err.cant.resolve"));
        assertTrue(filter.matchesCode("compiler.err.prob.found.req"));
        assertFalse(filter.matchesCode("compiler.err.prob.found.req.extra"));
        assertFalse(filter.matchesCode("compiler.warn.option.obsolete.source"));
        assertFalse(filter.matchesCode(null), "an unknown code does not pass an explicit code filter");
        assertFalse(filter.matchesCode("compiler.errXcant.resolve"), "dots are literal");
    }

    @Test
    void combinedFiltersMustAllMatch() {
        LintAllFilter filter = new LintAllFilter("com.acme.**", "**/*.java", "**/bar/**", "compiler.err.*");
        assertTrue(filter.matchesSource(A, "com.acme.foo"));
        assertFalse(filter.matchesSource(B, "com.acme.foo.bar"), "excluded although its package matches");
        assertFalse(filter.matchesSource(C, "com.other"), "included by glob but outside the packages");
        assertTrue(filter.matchesCode("compiler.err.illegal.start.of.expr"));
        assertFalse(filter.matchesCode("compiler.warn.removal"));
    }
}
