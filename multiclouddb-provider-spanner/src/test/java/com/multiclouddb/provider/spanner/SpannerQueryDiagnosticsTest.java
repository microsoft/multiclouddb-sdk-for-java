// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.spanner;

import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.ReadContext;
import com.google.cloud.spanner.ResultSets;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerOptions;
import com.google.cloud.spanner.Statement;
import com.google.cloud.spanner.Struct;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.OperationOptions;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.QueryRequest;
import com.multiclouddb.api.ResourceAddress;
import com.multiclouddb.api.query.TranslatedQuery;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpannerQueryDiagnosticsTest {
    @ParameterizedTest(name = "translated={0}, rows={1}, returned={2}")
    @CsvSource({
            "false, 0, 0",
            "false, 1, 1",
            "false, 3, 2",
            "true,  0, 0",
            "true,  1, 1",
            "true,  3, 2"
    })
    void providerCountsReturnedItemsExcludingLookahead(boolean translated, int rows, int expectedCount) {
        var address = new ResourceAddress("db", "items");
        int pageSize = 2;
        int offset = 3;
        var query = QueryRequest.builder().maxPageSize(pageSize)
                .continuationToken(SpannerContinuationToken.encode(offset)).build();

        // The public client recomputes itemCount, so exercise the provider directly.
        try (var client = providerWithRows(rows)) {
            var response = translated
                    ? client.queryWithTranslation(address,
                            TranslatedQuery.withNamedParameters("SELECT * FROM items", "", Map.of()),
                            query, OperationOptions.defaults())
                    : client.query(address, query, OperationOptions.defaults());

            var page = response.result();
            assertEquals(expectedCount, page.items().size());
            assertEquals(rows > pageSize ? SpannerContinuationToken.encode(offset + pageSize) : null,
                    page.continuationToken());
            var diagnostics = response.diagnostics();
            assertEquals(page.items().size(), diagnostics.itemCount());
            assertNull(diagnostics.statusCode());
            assertNull(diagnostics.statusCodeDomain());
            assertNull(diagnostics.requestId());
            assertNull(diagnostics.consumption());
        }
    }

    private static SpannerProviderClient providerWithRows(int rows) {
        var sdk = mock(Spanner.class);
        var database = mock(DatabaseClient.class);
        var context = mock(ReadContext.class);
        var builder = mock(SpannerOptions.Builder.class, RETURNS_SELF);
        var options = mock(SpannerOptions.class);
        when(builder.build()).thenReturn(options);
        when(options.getService()).thenReturn(sdk);
        when(sdk.getDatabaseClient(any(DatabaseId.class))).thenReturn(database);
        when(database.singleUse()).thenReturn(context);
        var row = Struct.newBuilder().set("name").to("Ada").build();
        when(context.executeQuery(any(Statement.class)))
                .thenReturn(ResultSets.forRows(row.getType(), Collections.nCopies(rows, row)));

        var config = MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection(Map.of("projectId", "test", "instanceId", "instance", "databaseId", "db")).build();
        try (var nativeOptions = mockStatic(SpannerOptions.class)) {
            nativeOptions.when(SpannerOptions::newBuilder).thenReturn(builder);
            return new SpannerProviderClient(config);
        }
    }
}
