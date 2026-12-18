// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.multiclouddb.api.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DynamoRequestTimeoutTest extends RequestTimeoutContract {
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::reply);
        server.start();
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            String target = exchange.getRequestHeaders().getFirst("X-Amz-Target");
            String body = target.endsWith(".GetItem") ? "{\"Item\":{\"name\":{\"S\":\"value\"}}}" : "{}";
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/x-amz-json-1.0");
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void positiveSubMillisecondOverrideUsesAwsTimerPrecision() throws Exception {
        try (var client = open(SHORT)) {
            client.read(ADDRESS, KEY, LONG);
            delayMillis = 250;
            // AWS truncates this override to zero: its API-call timer is off, not the client default.
            assertNotNull(client.read(ADDRESS, KEY, OperationOptions.withTimeout(Duration.ofNanos(999_999))).result());
            var oneMillisecond = OperationOptions.withTimeout(Duration.ofMillis(1));
            var failure = nativeTimeout(() -> client.read(ADDRESS, KEY, oneMillisecond));
            assertInstanceOf(ApiCallTimeoutException.class, failure.getCause());
            nativeTimeout(() -> client.read(ADDRESS, KEY));
        }
    }

    @Test
    void scanAndNativePartiQlAlsoForwardTheOverride() throws Exception {
        var routes = List.of(QueryRequest.builder().build(),
                QueryRequest.builder().expression("name = :n").parameter("n", "value").build(),
                QueryRequest.builder().nativeExpression("SELECT * FROM \"db__items\"").build());
        try (var client = open(LONG)) {
            for (var route : routes) client.query(ADDRESS, route);
            delayMillis = 250;
            for (var route : routes) {
                var failure = nativeTimeout(() -> client.query(ADDRESS, route, SHORT));
                assertInstanceOf(ApiCallTimeoutException.class, failure.getCause());
            }
        }
    }

    @Override
    MulticloudDbClient open(OperationOptions defaults) {
        return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO)
                .connection("endpoint", "http://127.0.0.1:" + server.getAddress().getPort())
                .connection("region", "us-east-1").auth("accessKeyId", "test").auth("secretAccessKey", "test")
                .defaultOptions(defaults).build());
    }
}
