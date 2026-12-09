// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.spi;

import com.multiclouddb.api.MulticloudDbClientConfig;

/** Names used by provider adapters to identify configuration sections. */
public final class ConfigSectionNames {
    private ConfigSectionNames() {}

    /** Name of the {@link MulticloudDbClientConfig#connection()} section. */
    public static final String CONNECTION = "connection";

    /** Name of the {@link MulticloudDbClientConfig#auth()} section. */
    public static final String AUTH = "auth";
}
