// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import java.util.function.BinaryOperator;

/** Shares the factory's option merger with tests that construct the internal client directly. */
public final class TestOperationOptions {
    public static final BinaryOperator<OperationOptions> MERGE_OPTIONS = OperationOptions::withDefaults;

    private TestOperationOptions() {
    }
}
