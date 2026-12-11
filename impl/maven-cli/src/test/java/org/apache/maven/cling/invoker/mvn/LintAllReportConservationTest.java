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
package org.apache.maven.cling.invoker.mvn;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.junit.jupiter.api.Test;

/** Runs the source-bound report-reconciliation fixture under Maven's JUnit runner. */
class LintAllReportConservationTest {
    @Test
    void catchesLossyFilteredOrStaleDiagnosticReceipts() throws Exception {
        var result = ReportConservationRegressionTest.runCases();
        // Dedicated CI evidence survives loss of both Surefire console channels.
        String path = System.getenv("M3_LINT_JUNIT_ASSERTION_RECEIPT");
        if (path != null) {
            Files.writeString(
                    Path.of(path),
                    String.join(
                            "\n",
                            "schema\tm3-lint-junit-assertions-v1",
                            "class\t" + LintAllReportConservationTest.class.getName(),
                            "method\tcatchesLossyFilteredOrStaleDiagnosticReceipts",
                            "assertions\t" + result.passed(),
                            "skipped_groups\t" + result.skippedGroups(),
                            ""),
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
        }
    }
}
