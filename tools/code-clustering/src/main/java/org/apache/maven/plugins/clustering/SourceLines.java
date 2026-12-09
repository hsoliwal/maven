/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project (M3)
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
package org.apache.maven.plugins.clustering;

/** UTF-16 source offsets and logical line breaks shared by the lexical and LSP front ends. */
public final class SourceLines {
    private SourceLines() { }

    /** Width of the line ending at an existing character offset, or zero. CRLF is one ending. */
    static int breakWidth(String text, int offset) {
        char c = text.charAt(offset);
        if (c == '\n') return 1;
        if (c != '\r') return 0;
        return offset + 1 < text.length() && text.charAt(offset + 1) == '\n' ? 2 : 1;
    }

    /** Number of complete line endings in the given half-open interval. */
    static int count(String text, int from, int to) {
        int count = 0;
        for (int i = from; i < to;) {
            int width = breakWidth(text, i);
            if (width == 0) i++;
            else {
                if (width <= to - i) count++;
                i += width;
            }
        }
        return count;
    }

    /** Start of each logical line, including a trailing empty line and the empty document. */
    public static int[] starts(String text) {
        int[] starts = new int[count(text, 0, text.length()) + 1];
        for (int i = 0, line = 1; i < text.length();) {
            int width = breakWidth(text, i);
            if (width == 0) i++;
            else {
                i += width;
                starts[line++] = i;
            }
        }
        return starts;
    }

    /** Exclusive end of a logical line's content, without CR, LF or CRLF. */
    public static int contentEnd(String text, int[] starts, int line) {
        if (line + 1 == starts.length) return text.length();
        int end = starts[line + 1] - 1;
        if (text.charAt(end) == '\n' && end > starts[line] && text.charAt(end - 1) == '\r') end--;
        return end;
    }
}
