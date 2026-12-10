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
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Replace only the Azure SDK's HTTP transport, below discovery, paging and retry handling. */
class CosmosRequestTimeoutTest extends RequestTimeoutContract {
    private static final String ENDPOINT = "https://127.0.0.1:1/";
    private static final String ITEM = "{\"id\":\"id\",\"partitionKey\":\"tenant\",\"name\":\"value\"}";
    private final CountDownLatch cancelled = new CountDownLatch(1);
    private volatile boolean longBackoff;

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
            return Mono.just(response(req, 200, "{\"id\":\"local\",\"readableLocations\":" + regions
                    + ",\"writableLocations\":" + regions + ",\"userConsistencyPolicy\":{\"defaultConsistencyLevel\":\"Session\"}}"));
        }
        if (path.endsWith("/pkranges")) {
            return Mono.just(response(req, 200, "{\"PartitionKeyRanges\":[{\"id\":\"0\",\"minInclusive\":\"\",\"maxExclusive\":\"FF\"}],\"_count\":1}"));
        }
        if (path.contains("/colls/") && !path.contains("/docs")) {
            return Mono.just(response(req, 200, "{\"id\":\"items\",\"_rid\":\"8twPAIY1AQA=\",\"_self\":\"dbs/8twPAA==/colls/8twPAIY1AQA=/\","
                    + "\"partitionKey\":{\"paths\":[\"/partitionKey\"],\"kind\":\"Hash\",\"version\":2}}"));
        }
        if ("true".equalsIgnoreCase(req.headers().value("x-ms-cosmos-is-query-plan-request"))) {
            return Mono.just(response(req, 200, "{\"queryInfo\":{},\"queryRanges\":[{\"min\":\"\",\"max\":\"FF\","
                    + "\"isMinInclusive\":true,\"isMaxInclusive\":false}]}"));
        }
        if (!path.contains("/docs")) return Mono.error(new AssertionError("Unexpected Cosmos route " + path));
        return Mono.defer(() -> {
            Reply step = nextReply();
            boolean query = "true".equalsIgnoreCase(req.headers().value("x-ms-documentdb-isquery"));
            boolean throttled = step.retry() || longBackoff;
            String body = throttled ? "{\"code\":\"TooManyRequests\",\"message\":\"retry\"}"
                    : query ? "{\"Documents\":[" + ITEM + "],\"_count\":1}" : ITEM;
            return Mono.delay(Duration.ofMillis(step.delayMillis())).map(t -> response(req, throttled ? 429 : 200, body))
                    .doOnCancel(cancelled::countDown);
        });
    }

    private HttpResponse response(HttpRequest req, int status, String body) {
        var headers = new HttpHeaders().set("content-type", "application/json")
                .set("x-ms-activity-id", UUID.randomUUID().toString()).set("lsn", "1");
        if (status == 429) headers.set("x-ms-retry-after-ms", longBackoff ? "600" : "5");
        String continuation = req.headers().value("x-ms-continuation");
        if (firstPage && (continuation == null || continuation.isEmpty())
                && "true".equalsIgnoreCase(req.headers().value("x-ms-documentdb-isquery"))) {
            headers.set("x-ms-continuation", "more");
        }
        return new HttpResponse() {
            public int statusCode() { return status; }
            public String headerValue(String name) { return headers.value(name); }
            public HttpHeaders headers() { return headers; }
            public Mono<ByteBuf> body() { return Mono.fromSupplier(() -> Unpooled.copiedBuffer(body, StandardCharsets.UTF_8)); }
            public Mono<String> bodyAsString() { return Mono.just(body); }
        }.withRequest(req);
    }

    @Test
    void expiryCancelsTheInFlightGatewaySubscription() throws Exception {
        try (var client = open(OperationOptions.defaults())) {
            client.read(ADDRESS, KEY);
            delayMillis = 1500;
            timeout(client, "read", SHORT, () -> client.read(ADDRESS, KEY, OperationOptions.withTimeout(SHORT)));
            assertTrue(cancelled.await(400, TimeUnit.MILLISECONDS), "gateway request was left running");
        }
    }

    @Test
    void expiryDuringRetryAfterDoesNotSendAnotherRequest() throws Exception {
        try (var client = open(OperationOptions.defaults())) {
            client.read(ADDRESS, KEY, LONG);
            attempts.set(0);
            longBackoff = true;
            timeout(client, "read", SHORT, () -> client.read(ADDRESS, KEY, OperationOptions.withTimeout(SHORT)));
            Thread.sleep(700); // Past the server's 600 ms Retry-After.
            assertEquals(1, attempts.get());
        }
    }
}
