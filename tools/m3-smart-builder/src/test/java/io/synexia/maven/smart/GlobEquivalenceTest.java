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

import java.util.Random;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/** Compare the bounded DP glob postimage to the exact original regex matcher on 12,000 examples. */
public final class GlobEquivalenceTest {
    private GlobEquivalenceTest() { }

    private static Pattern oldMatcher(String glob) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    i++;
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                        regex.append("(?:.*/)?");
                        i++;
                    } else regex.append(".*");
                } else regex.append("[^/]*");
            } else if (c == '?') regex.append("[^/]");
            else {
                if (".[]()^$+|".indexOf(c) >= 0) regex.append('\\');
                regex.append(c);
            }
        }
        return Pattern.compile(regex.append('$').toString());
    }

    public static void main(String[] args) {
        String[] patterns = {"**/*.java", "src/main/java/**/*.java", "**/src/main/java/**/*.java",
                "**/legacy/**", "A*.java", "*.java", "src/*/java/*", "**/File.java",
                "**/**/X.java", "**/a/**/b.java", "**", "a/**/b.java", "**/*a*.java",
                "a/**/b/**/C.java", "module-?/src/**/*.java"};
        String[] segments = {"a", "b", "A.java", "File.java", "X.java", "ab.java",
                "module-a", "main", "src", "test", "java", "legacy", "b.java", "C.java", "Other.java"};
        Random random = new Random(12345L);
        int examples = 0;
        for (String pattern : patterns) {
            Pattern previous = oldMatcher(pattern);
            for (int i = 0; i < 800; i++) {
                int depth = 1 + random.nextInt(5);
                StringJoiner path = new StringJoiner("/");
                for (int j = 0; j < depth; j++) path.add(segments[random.nextInt(segments.length)]);
                String sample = path.toString();
                if (previous.matcher(sample).matches() != AllSourceSelection.globMatches(pattern, sample)) {
                    throw new AssertionError("glob drift: " + pattern + " " + sample);
                }
                examples++;
            }
        }
        if (examples != 12_000) throw new AssertionError("incomplete differential corpus");
        System.out.println("M3_GLOB_DIFFERENTIAL_PASS=" + examples);
    }
}
