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

import org.apache.maven.plugin.MojoExecutionException;

/**
 * A module failure that all-errors mode deferred (compiler errors with {@code failOnError=false}; failed gate, lint
 * and test mojos) and realises before the first mojo after {@code test-compile} (compiler errors) or before
 * {@code install}/{@code deploy}, else at the module's end. The diagnostics themselves are in the report.
 */
public class AllErrorsDeferredException extends MojoExecutionException {
    private static final long serialVersionUID = 1L;

    public AllErrorsDeferredException(String message) {
        super(message);
    }
}
