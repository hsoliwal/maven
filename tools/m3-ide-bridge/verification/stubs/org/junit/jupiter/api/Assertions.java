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
package org.junit.jupiter.api;

import java.util.Arrays;
import java.util.Objects;
import org.junit.jupiter.api.function.Executable;

public final class Assertions {
    private Assertions() {}
    public static void assertTrue(boolean result) { if (!result) throw new AssertionError("expected true"); }
    public static void assertFalse(boolean result) { if (result) throw new AssertionError("expected false"); }
    public static void assertEquals(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("expected=" + expected + " actual=" + actual);
    }
    public static void assertArrayEquals(byte[] expected, byte[] actual) {
        if (!Arrays.equals(expected, actual)) throw new AssertionError("byte arrays differ");
    }
    public static <T extends Throwable> T assertThrows(Class<T> clazz, Executable work) {
        try { work.execute(); }
        catch (Throwable error) {
            if (clazz.isInstance(error)) return clazz.cast(error);
            throw new AssertionError("wrong exception " + error, error);
        }
        throw new AssertionError("expected exception " + clazz.getName());
    }
}
