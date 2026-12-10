// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.multiclouddb.api.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

class DynamoRequestTimeoutTest extends RequestTimeoutContract {
    private HttpServer server;
    private final ExecutorService handlers = Executors.newCachedThreadPool();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::reply);
        server.setExecutor(handlers);
        server.start();
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            var reply = nextReply();
            try {
                Thread.sleep(reply.delayMillis());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            String target = exchange.getRequestHeaders().getFirst("X-Amz-Target");
            String body = reply.retry() ? "{\"__type\":\"InternalServerError\",\"message\":\"retry\"}"
                    : target.endsWith(".GetItem") ? "{\"Item\":{\"name\":{\"S\":\"value\"}}}"
                    : target.endsWith(".Query") && firstPage
                            ? "{\"Items\":[],\"LastEvaluatedKey\":{\"partitionKey\":{\"S\":\"tenant\"},\"sortKey\":{\"S\":\"id\"}}}" : "{}";
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/x-amz-json-1.0");
            exchange.sendResponseHeaders(reply.retry() ? 500 : 200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    @AfterEach
    void stop() {
        server.stop(0);
        handlers.shutdownNow();
    }

    @Override
    MulticloudDbClient open(OperationOptions defaults) {
        return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO)
                .connection("endpoint", "http://127.0.0.1:" + server.getAddress().getPort())
                .connection("region", "us-east-1").auth("accessKeyId", "test").auth("secretAccessKey", "test")
                .defaultOptions(defaults).build());
    }
}
