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
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round 4: a report row must not carry the checkout path in its message (it differed per checkout directory). */
class CheckoutRootTest {
    @TempDir
    Path temp;

    @Test
    void replacesTheRootInEverySpelling() {
        Path root = temp.resolve("R2").toAbsolutePath();
        CheckoutRoot checkout = new CheckoutRoot(root);
        String nativePath = root + File.separator + "m" + File.separator + "pom.xml";
        String slashes = root.toString().replace('\\', '/') + "/m/pom.xml";

        String nativeOut = checkout.strip("failed: " + nativePath);
        assertEquals("failed: " + CheckoutRoot.TOKEN + File.separator + "m" + File.separator + "pom.xml", nativeOut);
        assertEquals("in " + CheckoutRoot.TOKEN + "/m/pom.xml", checkout.strip("in " + slashes));
        String uri = checkout.strip("syntax error @[192,1] in file:/" + slashes.replaceFirst("^/", ""));
        assertTrue(uri.contains(CheckoutRoot.TOKEN + "/m/pom.xml"), uri);
        assertFalse(uri.contains(root.getFileName() + "/m"), uri);
        assertEquals(CheckoutRoot.TOKEN, checkout.strip(root.toString()), "the root itself");
    }

    @Test
    void keepsSiblingsAndTextWithoutTheRoot() {
        Path root = temp.resolve("R2").toAbsolutePath();
        CheckoutRoot checkout = new CheckoutRoot(root);
        String sibling = root + "0" + File.separator + "pom.xml";
        assertEquals(sibling, checkout.strip(sibling), "R20 is not R2");
        assertEquals("cannot find symbol", checkout.strip("cannot find symbol"));
        String fileSystemRoot = root.getRoot().toString();
        assertEquals("x " + fileSystemRoot, new CheckoutRoot(root.getRoot()).strip("x " + fileSystemRoot));
    }

    @Test
    void ignoresCaseOnlyWhenAsked() {
        Path root = temp.resolve("Export").toAbsolutePath();
        String upper = root.toString().toUpperCase(Locale.ROOT) + "/a";
        assertEquals(CheckoutRoot.TOKEN + "/a", new CheckoutRoot(root, true).strip(upper));
        assertEquals(upper, new CheckoutRoot(root, false).strip(upper));
    }
}
