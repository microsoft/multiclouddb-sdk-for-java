// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.cosmos;

import com.azure.cosmos.CosmosClientBuilder;
import com.azure.cosmos.GatewayConnectionConfig;
import com.azure.cosmos.Http2ConnectionConfig;
import com.azure.cosmos.models.CosmosQueryRequestOptions;
import com.azure.cosmos.models.PartitionKey;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.multiclouddb.api.*;
import com.multiclouddb.api.query.TranslatedQuery;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Real native query pipeline over loopback HTTPS; no Cosmos service or credentials. */
@Isolated
@Timeout(45)
class CosmosQueryGatewayTest {
    private static final String CERT_PROPERTY = "COSMOS.EMULATOR_SERVER_CERTIFICATE_VALIDATION_DISABLED";
    private static final String KEY = "dGVzdC1rZXk=";
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    @TempDir
    static Path directory;
    private static SSLContext tls;

    @BeforeAll
    static void createLoopbackCertificate() throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path store = directory.resolve("loopback.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", "loopback", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", "local-test",
                "-keypass", "local-test", "-dname", "CN=localhost", "-validity", "1",
                "-ext", "SAN=ip:127.0.0.1").redirectErrorStream(true)
                .redirectOutput(directory.resolve("keytool.log").toFile()).start();
        try {
            assertTrue(keytool.waitFor(20, TimeUnit.SECONDS), "Test certificate generation timed out");
            assertEquals(0, keytool.exitValue(), Files.readString(directory.resolve("keytool.log")));
        } finally {
            if (keytool.isAlive()) keytool.destroyForcibly();
        }
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(store)) {
            keys.load(input, "local-test".toCharArray());
        }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, "local-test".toCharArray());
        tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 7})
    void boundedConsumptionReducesReadAheadForLongResults(int configuredPageSize) throws Exception {
        withLoopbackTrust(() -> {
            int original;
            try (Gateway gateway = new Gateway(false, 128);
                 var nativeClient = new CosmosClientBuilder().endpoint(gateway.endpoint()).key(KEY)
                         .gatewayMode(new GatewayConnectionConfig()
                                 .setHttp2ConnectionConfig(new Http2ConnectionConfig().setEnabled(true)))
                         .endpointDiscoveryEnabled(false).buildClient()) {
                var options = new CosmosQueryRequestOptions().setPartitionKey(new PartitionKey("tenant"));
                if (configuredPageSize != 0) options.setMaxBufferedItemCount(configuredPageSize);
                var iterator = nativeClient.getDatabase("db").getContainer("items")
                        .queryItems("SELECT * FROM c", options, Map.class)
                        .iterableByPage(configuredPageSize == 0 ? 100 : configuredPageSize).iterator();
                assertEquals("item-1", iterator.next().getResults().get(0).get("id"));
                original = gateway.drainQueries();
                gateway.assertHealthy();
            }
            for (boolean translated : List.of(false, true)) {
                try (Gateway gateway = new Gateway(false, 128);
                     var client = new CosmosProviderClient(MulticloudDbClientConfig.builder()
                             .provider(ProviderId.COSMOS)
                             .connection(Map.of("endpoint", gateway.endpoint(), "key", KEY)).build())) {
                    var builder = QueryRequest.builder().partitionKey("tenant")
                            .nativeExpression(translated ? null : "SELECT * FROM c");
                    if (configuredPageSize != 0) builder.maxPageSize(configuredPageSize);
                    var request = builder.build();
                    OperationResponse<QueryPage> response = translated
                            ? client.queryWithTranslation(ADDRESS, TranslatedQuery.withNamedParameters(
                                    "SELECT * FROM c", "1=1", Map.of()), request, null)
                            : client.query(ADDRESS, request, null);
                    QueryPage page = response.result();
                        assertEquals("item-1", page.items().get(0).get("id"));
                    assertNotNull(page.continuationToken());
                    int bounded = gateway.drainQueries();
                    System.out.printf("Long-result Gateway query configuredPageSize=%d translated=%s original=%d bounded=%d%n",
                            configuredPageSize, translated, original, bounded);
                    assertTrue(bounded < original,
                            "Cancelling the bounded query must reduce speculative sends versus the original iterator");
                    gateway.assertHealthy();
                }
            }
        });
    }

    @ParameterizedTest
    @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void cancellingOneQueryDoesNotCancelAnotherInFlightQuery(boolean sharedClient, boolean translated)
            throws Exception {
        withLoopbackTrust(() -> {
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try (Gateway gateway = new Gateway(false, 128);
                 var firstClient = new CosmosProviderClient(MulticloudDbClientConfig.builder()
                         .provider(ProviderId.COSMOS)
                         .connection(Map.of("endpoint", gateway.endpoint(), "key", KEY)).build());
                 var otherClient = sharedClient ? firstClient
                         : new CosmosProviderClient(MulticloudDbClientConfig.builder()
                                 .provider(ProviderId.COSMOS)
                                 .connection(Map.of("endpoint", gateway.endpoint(), "key", KEY)).build())) {
                try {
                    Future<OperationResponse<QueryPage>> pending = worker.submit(() -> {
                        var request = QueryRequest.builder().partitionKey("tenant").maxPageSize(1)
                                .nativeExpression(translated ? null : "SELECT * FROM c /* blocked-query */").build();
                        return translated
                                ? otherClient.queryWithTranslation(ADDRESS, TranslatedQuery.withNamedParameters(
                                        "SELECT * FROM c /* blocked-query */", "1=1", Map.of()), request, null)
                                : otherClient.query(ADDRESS, request, null);
                    });
                    assertTrue(gateway.blockedQueryStarted.await(10, TimeUnit.SECONDS),
                            "The other query must be in flight before the first query is cancelled");
                    var first = firstClient.query(ADDRESS, QueryRequest.builder().partitionKey("tenant")
                            .nativeExpression("SELECT * FROM c").maxPageSize(1).build(), null);
                    assertEquals("item-1", first.result().items().get(0).get("id"));
                    assertNotNull(first.result().continuationToken());
                    assertFalse(pending.isDone(), "The other query must remain pending until its response is released");

                    gateway.releaseBlockedQuery.countDown();
                    var other = pending.get(10, TimeUnit.SECONDS);
                    assertEquals("item-1", other.result().items().get(0).get("id"));
                    assertEquals(1d, other.diagnostics().requestCharge());
                    assertNotNull(other.result().continuationToken());
                    var resume = QueryRequest.builder().partitionKey("tenant").maxPageSize(1)
                            .nativeExpression(translated ? null : "SELECT * FROM c")
                            .continuationToken(other.result().continuationToken()).build();
                    var next = translated
                            ? otherClient.queryWithTranslation(ADDRESS, TranslatedQuery.withNamedParameters(
                                    "SELECT * FROM c", "1=1", Map.of()), resume, null)
                            : otherClient.query(ADDRESS, resume, null);
                    assertEquals("item-2", next.result().items().get(0).get("id"));
                    gateway.assertHealthy();
                } finally {
                    gateway.releaseBlockedQuery.countDown();
                }
            } finally {
                worker.shutdownNow();
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            }
        });
    }

    @Test
    void nativeIteratorControlFetchesAnUnconsumedPage() throws Exception {
        withLoopbackTrust(() -> {
            try (Gateway gateway = new Gateway(false);
                 var nativeClient = new CosmosClientBuilder().endpoint(gateway.endpoint()).key(KEY)
                         .gatewayMode(new GatewayConnectionConfig()
                                 .setHttp2ConnectionConfig(new Http2ConnectionConfig().setEnabled(true)))
                         .endpointDiscoveryEnabled(false).buildClient()) {
                var options = new CosmosQueryRequestOptions().setPartitionKey(new PartitionKey("tenant"))
                        .setMaxBufferedItemCount(1);
                var iterator = nativeClient.getDatabase("db").getContainer("items")
                        .queryItems("SELECT * FROM c", options, Map.class).iterableByPage(1).iterator();
                assertEquals("item-1", iterator.next().getResults().get(0).get("id"));
                assertEquals("first", gateway.queries.poll(5, TimeUnit.SECONDS));
                assertEquals("token-1", gateway.queries.poll(5, TimeUnit.SECONDS),
                        "Control must expose an unwanted second document-query request");
                gateway.assertHealthy();
            }
        });
    }

    @Test
    void boundedConsumerStillExposesNativePrefetch() throws Exception {
        withLoopbackTrust(() -> {
            try (Gateway gateway = new Gateway(false);
                 var client = new CosmosProviderClient(MulticloudDbClientConfig.builder()
                         .provider(ProviderId.COSMOS)
                         .connection(Map.of("endpoint", gateway.endpoint(), "key", KEY)).build())) {
                var request = QueryRequest.builder().partitionKey("tenant")
                        .nativeExpression("SELECT * FROM c").maxPageSize(1).build();
                var page = client.query(ADDRESS, request, null);
                assertEquals("item-1", page.result().items().get(0).get("id"));
                assertEquals("first", gateway.queries.poll(5, TimeUnit.SECONDS));
                // This is a pinned-SDK limitation, not the desired no-prefetch contract.
                assertEquals("token-1", gateway.queries.poll(5, TimeUnit.SECONDS),
                        "Revisit the native-prefetch limitation if a dependency update removes it");
                gateway.assertHealthy();
            }
        });
    }

    @Test
    void resumesAcrossNativeEmptyPagesWhileMeasuringRequests() throws Exception {
        withLoopbackTrust(() -> {
            for (boolean translated : List.of(false, true)) {
                try (Gateway gateway = new Gateway(true);
                     var client = new CosmosProviderClient(MulticloudDbClientConfig.builder()
                             .provider(ProviderId.COSMOS)
                             .connection(Map.of("endpoint", gateway.endpoint(), "key", KEY)).build())) {
                    List<String> ids = new ArrayList<>();
                    String token = null;
                    for (int index = 1; index <= 2; index++) {
                        var request = QueryRequest.builder().partitionKey("tenant")
                                .nativeExpression(translated ? null : "SELECT * FROM c")
                                .maxPageSize(1).continuationToken(token).build();
                        OperationResponse<QueryPage> response = translated
                                ? client.queryWithTranslation(ADDRESS, TranslatedQuery.withNamedParameters(
                                        "SELECT * FROM c", "1=1", Map.of()), request, null)
                                : client.query(ADDRESS, request, null);
                        QueryPage page = response.result();
                        List<String> sent = new ArrayList<>();
                        sent.add(gateway.queries.poll(5, TimeUnit.SECONDS));
                        String extra;
                        while ((extra = gateway.queries.poll(500, TimeUnit.MILLISECONDS)) != null) sent.add(extra);
                        assertEquals(index == 1 ? "first" : "token-" + (index - 1), sent.get(0));
                        assertTrue(sent.size() <= 4 - index);
                        System.out.printf("Gateway query translated=%s page=%d sends=%s%n", translated, index, sent);
                        if (index == 2) assertNull(page.continuationToken());
                        else assertNotNull(page.continuationToken());
                        assertEquals(index == 1 ? 1d : 2d, response.diagnostics().requestCharge());
                        page.items().forEach(item -> ids.add((String) item.get("id")));
                        token = page.continuationToken();
                    }
                    assertEquals(List.of("item-1", "item-3"), ids,
                            "Native empty-page processing must not lose or duplicate documents");
                    assertTrue(gateway.pageSizes.stream().allMatch("1"::equals));
                    gateway.assertHealthy();
                }
            }
        });
    }

    private static void withLoopbackTrust(CheckedRunnable action) throws Exception {
        String previous = System.getProperty(CERT_PROPERTY);
        System.setProperty(CERT_PROPERTY, "true");
        try {
            action.run();
        } finally {
            if (previous == null) System.clearProperty(CERT_PROPERTY);
            else System.setProperty(CERT_PROPERTY, previous);
        }
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class Gateway implements AutoCloseable {
        private final HttpsServer server;
        private final ExecutorService executor = Executors.newFixedThreadPool(2);
        private final BlockingQueue<String> queries = new LinkedBlockingQueue<>();
        private final List<String> pageSizes = new CopyOnWriteArrayList<>();
        private final List<String> unexpected = new CopyOnWriteArrayList<>();
        private final boolean emptyMiddle;
        private final int totalPages;
        private final ObjectMapper json = new ObjectMapper();
        private final CountDownLatch blockedQueryStarted = new CountDownLatch(1);
        private final CountDownLatch releaseBlockedQuery = new CountDownLatch(1);

        Gateway(boolean emptyMiddle) throws IOException {
            this(emptyMiddle, 3);
        }

        Gateway(boolean emptyMiddle, int totalPages) throws IOException {
            this.emptyMiddle = emptyMiddle;
            this.totalPages = totalPages;
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                try {
                    respond(exchange);
                } catch (RuntimeException failure) {
                    unexpected.add(failure.toString());
                    failure.printStackTrace();
                    throw failure;
                }
            });
            server.start();
        }

        String endpoint() {
            return "https://127.0.0.1:" + server.getAddress().getPort();
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                byte[] requestBody = exchange.getRequestBody().readAllBytes();
                String path = exchange.getRequestURI().getPath();
                Object body;
                if (path.equals("/")) {
                    var location = Map.of("name", "West US", "databaseAccountEndpoint", endpoint());
                    body = Map.of("id", "local-test", "_rid", "local-test",
                            "writableLocations", List.of(location), "readableLocations", List.of(location),
                            "userConsistencyPolicy", Map.of("defaultConsistencyLevel", "Session"),
                            "enableMultipleWriteLocations", false);
                } else if (path.endsWith("/colls/items")) {
                    body = Map.of("id", "items", "_rid", "IXYFAOHEBPM=",
                            "_self", "dbs/IXYFAA==/colls/IXYFAOHEBPM=/",
                            "partitionKey", Map.of("paths", List.of("/partitionKey"), "kind", "Hash", "version", 2));
                } else if (path.endsWith("/pkranges")) {
                    body = Map.of("_rid", "IXYFAOHEBPM=", "_count", 1,
                            "PartitionKeyRanges", List.of(Map.of("id", "0", "minInclusive", "", "maxExclusive", "FF")));
                } else if (path.endsWith("/docs") && "True".equalsIgnoreCase(
                        exchange.getRequestHeaders().getFirst("x-ms-cosmos-is-query-plan-request"))) {
                    body = Map.of("partitionedQueryExecutionInfoVersion", 2,
                            "queryInfo", Map.of("distinctType", "None", "orderBy", List.of(),
                                    "orderByExpressions", List.of(), "groupByExpressions", List.of(),
                                    "aggregates", List.of()),
                            "queryRanges", List.of(Map.of("min", "", "max", "FF",
                                    "isMinInclusive", true, "isMaxInclusive", false)));
                } else if (path.endsWith("/docs") && exchange.getRequestMethod().equals("POST")
                        && !"True".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("x-ms-cosmos-is-query-plan-request"))) {
                    if (json.readTree(requestBody).path("query").asText().contains("blocked-query")) {
                        blockedQueryStarted.countDown();
                        try {
                            if (!releaseBlockedQuery.await(20, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Timed out waiting to release the other query response");
                            }
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new IOException("Interrupted while holding the other query response", failure);
                        }
                    }
                    String continuation = exchange.getRequestHeaders().getFirst("x-ms-continuation");
                    if (continuation != null && continuation.isEmpty()) continuation = null;
                    int index = continuation == null ? 1 : Integer.parseInt(continuation.substring("token-".length())) + 1;
                    queries.add(continuation == null ? "first" : continuation);
                    pageSizes.add(exchange.getRequestHeaders().getFirst("x-ms-max-item-count"));
                    if (index < totalPages) exchange.getResponseHeaders().set("x-ms-continuation", "token-" + index);
                    exchange.getResponseHeaders().set("x-ms-request-charge", "1");
                    body = Map.of("_rid", "IXYFAOHEBPM=", "_count", emptyMiddle && index == 2 ? 0 : 1,
                            "Documents", emptyMiddle && index == 2 ? List.of()
                                    : List.of(Map.of("id", "item-" + index, "partitionKey", "tenant")));
                } else {
                    unexpected.add(exchange.getRequestMethod() + " " + path + " " + exchange.getRequestHeaders());
                    byte[] message = "{\"code\":\"BadRequest\",\"message\":\"Unexpected local test request\"}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(400, message.length);
                    exchange.getResponseBody().write(message);
                    return;
                }
                byte[] bytes = json.writeValueAsBytes(body);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("x-ms-activity-id", UUID.randomUUID().toString());
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }

        void assertHealthy() {
            assertEquals(List.of(), unexpected, "Only known loopback Gateway routes may be used");
        }

        int drainQueries() throws InterruptedException {
            int count = 0;
            while (queries.poll(500, TimeUnit.MILLISECONDS) != null) count++;
            return count;
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
