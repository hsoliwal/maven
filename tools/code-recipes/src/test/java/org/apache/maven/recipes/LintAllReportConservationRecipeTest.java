/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.recipes;

import static org.openrewrite.test.SourceSpecs.text;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;

/** Executes the 28 ordered text atoms against the exact merged Maven source preimage. */
class LintAllReportConservationRecipeTest implements RewriteTest {
    private static final String PATH =
            "impl/maven-cli/src/main/java/org/apache/maven/cling/invoker/mvn/LintAllReport.java";
    private static final String RESOURCE = "/org/apache/maven/recipes/lintall/";

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipeFromResources("org.apache.maven.recipes.RepairLintAllReportConservation20261207");
    }

    @Test
    void producesExactSourceBoundReportReaderPostimage() {
        rewriteRun(text(source("original.java.txt"), source("expected.java.txt"), spec -> spec.path(PATH).noTrim()));
    }

    @Test
    void postimageIsAnIdempotentFixedPoint() {
        rewriteRun(text(source("expected.java.txt"), spec -> spec.path(PATH).noTrim()));
    }

    @Test
    void unrelatedPathsAreNotModified() {
        rewriteRun(text("class LintAllReport { boolean broken = true; }\n",
                spec -> spec.path("src/test/java/org/example/LintAllReport.java").noTrim()));
    }

    private static String source(String name) {
        try (InputStream in = LintAllReportConservationRecipeTest.class.getResourceAsStream(RESOURCE + name)) {
            if (in == null) throw new IllegalArgumentException("Missing source-sealed fixture: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
