// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.azure.cosmos.implementation.http.HttpClient;
import com.azure.cosmos.implementation.http.HttpHeaders;
import com.azure.cosmos.implementation.http.HttpRequest;
import com.azure.cosmos.implementation.http.HttpResponse;
import com.multiclouddb.api.*;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.mockito.Mockito.*;

/** Replace only the Azure SDK's HTTP transport, below discovery, paging and retry handling. */
class CosmosRequestTimeoutTest extends RequestTimeoutContract {
    private static final String ENDPOINT = "https://127.0.0.1:1/";
    private static final String ITEM = "{\"id\":\"id\",\"partitionKey\":\"tenant\",\"name\":\"value\"}";

    @Override
    MulticloudDbClient open(OperationOptions defaults) {
        HttpClient gateway = new HttpClient() {
            public Mono<HttpResponse> send(HttpRequest request) { return reply(request); }
            public Mono<HttpResponse> send(HttpRequest request, Duration timeout) { return reply(request); }
            public void shutdown() {}
        };
        try (var factory = mockStatic(HttpClient.class)) {
            factory.when(() -> HttpClient.createFixed(any())).thenReturn(gateway);
            factory.when(() -> HttpClient.create(any())).thenReturn(gateway);
            return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                    .connection("endpoint", ENDPOINT).connection("key", "dGVzdA==").defaultOptions(defaults).build());
        }
    }

    private Mono<HttpResponse> reply(HttpRequest req) {
        String path = req.uri().getPath().replaceAll("/+$", "");
        if (path.isEmpty()) {
            String regions = "[{\"name\":\"West US\",\"databaseAccountEndpoint\":\"" + ENDPOINT + "\"}]";
            return Mono.just(response(req, "{\"id\":\"local\",\"readableLocations\":" + regions
                    + ",\"writableLocations\":" + regions + ",\"userConsistencyPolicy\":{\"defaultConsistencyLevel\":\"Session\"}}"));
        }
        if (path.endsWith("/pkranges")) {
            return Mono.just(response(req, "{\"PartitionKeyRanges\":[{\"id\":\"0\",\"minInclusive\":\"\",\"maxExclusive\":\"FF\"}],\"_count\":1}"));
        }
        if (path.contains("/colls/") && !path.contains("/docs")) {
            return Mono.just(response(req, "{\"id\":\"items\",\"_rid\":\"8twPAIY1AQA=\",\"_self\":\"dbs/8twPAA==/colls/8twPAIY1AQA=/\","
                    + "\"partitionKey\":{\"paths\":[\"/partitionKey\"],\"kind\":\"Hash\",\"version\":2}}"));
        }
        if ("true".equalsIgnoreCase(req.headers().value("x-ms-cosmos-is-query-plan-request"))) {
            return Mono.just(response(req, "{\"queryInfo\":{},\"queryRanges\":[{\"min\":\"\",\"max\":\"FF\","
                    + "\"isMinInclusive\":true,\"isMaxInclusive\":false}]}"));
        }
        if (!path.contains("/docs")) return Mono.error(new AssertionError("Unexpected Cosmos route " + path));
        boolean query = "true".equalsIgnoreCase(req.headers().value("x-ms-documentdb-isquery"));
        String body = query ? "{\"Documents\":[" + ITEM + "],\"_count\":1}" : ITEM;
        return Mono.delay(Duration.ofMillis(delayMillis)).map(t -> response(req, body));
    }

    private static HttpResponse response(HttpRequest req, String body) {
        var headers = new HttpHeaders().set("content-type", "application/json")
                .set("x-ms-activity-id", UUID.randomUUID().toString()).set("lsn", "1");
        return new HttpResponse() {
            public int statusCode() { return 200; }
            public String headerValue(String name) { return headers.value(name); }
            public HttpHeaders headers() { return headers; }
            public Mono<ByteBuf> body() { return Mono.fromSupplier(() -> Unpooled.copiedBuffer(body, StandardCharsets.UTF_8)); }
            public Mono<String> bodyAsString() { return Mono.just(body); }
        }.withRequest(req);
    }
}
