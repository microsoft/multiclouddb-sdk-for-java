// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
/**
 * MulticloudDB Spanner provider — implements the SPI contract using
 * Google Cloud Spanner as the backing store.
 */
module com.multiclouddb.provider.spanner {
    requires com.multiclouddb.api;
    requires google.cloud.spanner;
    requires google.cloud.core;
    requires io.grpc;
    requires org.threeten.bp;
    // The native Spanner signatures also reference GAX and API Common types.
    requires gax;
    requires com.google.api.apicommon;
    requires com.google.gson;
    requires org.slf4j;
    // ServiceLoader registration
    provides com.multiclouddb.spi.MulticloudDbProviderAdapter
        with com.multiclouddb.provider.spanner.SpannerProviderAdapter;
    // Nothing else exported — implementation stays internal
}
