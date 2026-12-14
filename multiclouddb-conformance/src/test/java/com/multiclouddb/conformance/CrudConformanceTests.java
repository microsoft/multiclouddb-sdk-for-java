// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.CapabilitySet;
import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationOptions;
import com.multiclouddb.api.OperationResponse;
import com.multiclouddb.api.QueryPage;
import com.multiclouddb.api.QueryRequest;
import com.multiclouddb.api.ResourceAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.opentest4j.AssertionFailedError;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static com.multiclouddb.conformance.ConformanceHarness.assertDiagnostics;
import static com.multiclouddb.conformance.ConformanceHarness.assertResponse;
import static com.multiclouddb.api.OperationOutcome.SUCCESS;
import static com.multiclouddb.api.OperationOutcome.NOT_FOUND;
import static com.multiclouddb.api.OperationOutcome.FAILURE;

/**
 * Provider-agnostic conformance tests exercising the portable CRUD + query
 * contract.
 * <p>
 * Subclass this and implement {@link #clientConfig()} plus
 * {@link #getAddress()} to run the full conformance suite against any provider.
 * <p>
 * These tests are the executable specification of the cross-provider portability
 * contract — every behaviour they assert MUST hold identically across all
 * supported providers (Cosmos DB, DynamoDB, Spanner). When a provider-specific
 * limitation prevents identical behaviour, the conforming response is to either
 * (a) advertise the limitation via {@link CapabilitySet} and reject the
 * unsupported operation with {@link MulticloudDbErrorCategory#UNSUPPORTED_CAPABILITY},
 * or (b) surface a {@link MulticloudDbException} with a portable error category;
 * silently producing different results is never acceptable.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public abstract class CrudConformanceTests {

    protected abstract MulticloudDbClientConfig.Builder clientConfig();
    protected abstract ResourceAddress getAddress();

    private MulticloudDbClient createClient() {
        return MulticloudDbClientFactory.create(clientConfig().build());
    }

    private MulticloudDbClient createClient(OperationOptions defaults) {
        return MulticloudDbClientFactory.create(clientConfig().defaultOptions(defaults).build());
    }

    /** TTL-capable fixtures inspect the stored duration or absolute expiry on read-back. */
    protected void assertStoredTtl(DocumentResult item, Integer seconds, long writeStart, long writeEnd) {
        fail("A fixture advertising ROW_LEVEL_TTL must verify the persisted TTL");
    }

    private MulticloudDbClient client;

    @BeforeEach void setUp() throws Exception {
        if (Boolean.getBoolean("packagedArtifacts")) ConformanceHarness.assertPackagedProviders();
        client = createClient();
    }
    @AfterEach  void tearDown() throws Exception { if (client != null) client.close(); }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static String str(Map<String, Object> item, String field) {
        Object v = item.get(field);
        return v != null ? v.toString() : "";
    }
    private static int num(Map<String, Object> item, String field) {
        Object v = item.get(field);
        if (v instanceof Number n) return n.intValue();
        return v != null ? Integer.parseInt(v.toString()) : 0;
    }
    private static boolean bool(Map<String, Object> item, String field) {
        Object v = item.get(field);
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(v != null ? v.toString() : "false");
    }

    /**
     * Cleanup helper that delegates to {@link com.multiclouddb.api.MulticloudDbClient#delete}.
     * Delete is idempotent across providers, so calling this on an already-deleted
     * (or never-created) key is a silent no-op. Real provider errors (auth,
     * network, invalid request) still propagate and may fail teardown — by design,
     * since masking those would hide environment-level problems.
     */
    private void safeDelete(MulticloudDbKey key) {
        client.delete(getAddress(), key);
    }

    // ── CRUD tests ────────────────────────────────────────────────────────────

    @Test
    void invalidNeutralInputsFailWithOperationSpecificErrors() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-neutral-invalid", UUID.randomUUID().toString());
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("self", cycle);
        Map<Object, Object> nullKey = new LinkedHashMap<>();
        nullKey.put(null, "value");
        List<Object> cyclicList = new java.util.ArrayList<>();
        cyclicList.add(cyclicList);
        List<Map<String, Object>> invalid = new java.util.ArrayList<>();
        invalid.add(null);
        invalid.add(cycle);
        for (Object value : List.of(Set.of("x"), new Object[]{"x"}, new Object(),
                Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                Map.of(1, "value"), nullKey, cyclicList, new java.util.concurrent.atomic.AtomicInteger(1))) {
            invalid.add(Map.of("nested", List.of(value)));
        }
        for (Number value : List.<Number>of((byte) 1, (short) 1, 0.1F,
                java.math.BigInteger.ONE, java.math.BigDecimal.ONE,
                new java.util.concurrent.atomic.AtomicLong(1),
                -9_007_199_254_740_992L, 9_007_199_254_740_992L,
                -Math.nextDown(1E-130), Math.nextDown(1E-130),
                -Math.nextUp(9_007_199_254_740_991D), Math.nextUp(9_007_199_254_740_991D))) {
            invalid.add(Map.of("n", value));
            invalid.add(Map.of("nestedObj", Map.of("n", value)));
            invalid.add(Map.of("arrayField", List.of(value)));
        }
        for (String operation : List.of("create", "update", "upsert")) {
            for (Map<String, Object> document : invalid) {
                MulticloudDbException failure = assertThrows(MulticloudDbException.class,
                        () -> write(operation, key, document));
                assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
                assertEquals(operation, failure.error().operation());
                assertDiagnostics(failure.diagnostics(), client.providerId(), operation, FAILURE);
                assertFalse(failure.error().retryable());
            }
        }
    }

    @Test
    void emptyMapsNestedNullsAndDetachedMutableResultsRemainSupported() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-neutral-ownership", UUID.randomUUID().toString());
        try {
            assertNull(assertResponse(client.create(getAddress(), key, Map.of()),
                    client.providerId(), "create", SUCCESS));
            assertNotNull(assertResponse(client.read(getAddress(), key), client.providerId(), "read", SUCCESS));
            var failure = assertThrows(MulticloudDbException.class, () -> client.update(getAddress(), key, Map.of()));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
            assertDiagnostics(failure.diagnostics(), client.providerId(), "update", FAILURE);
            assertNull(assertResponse(client.upsert(getAddress(), key, Map.of()),
                    client.providerId(), "upsert", SUCCESS));
            assertNotNull(assertResponse(client.read(getAddress(), key), client.providerId(), "read", SUCCESS));
            for (String operation : List.of("create", "update", "upsert")) {
                if (operation.equals("update") && !client.capabilities().isSupported(Capability.PARTIAL_UPDATE)) continue;
                if (operation.equals("create")) safeDelete(key);
                Map<String, Object> inner = new LinkedHashMap<>();
                inner.put("nullable", null);
                inner.put("text", "original");
                List<Object> nested = new java.util.ArrayList<>(List.of(inner));
                Map<String, Object> input = new LinkedHashMap<>(Map.of("arrayField", nested));
                write(operation, key, input);
                assertEquals("original", inner.get("text"));
                assertTrue(inner.containsKey("nullable"));
                inner.clear();
                nested.clear();
                input.clear();
                Map<String, Object> first = client.read(getAddress(), key).result().document();
                List<?> returned = org.junit.jupiter.api.Assertions.assertInstanceOf(List.class, first.get("arrayField"));
                Map<?, ?> returnedInner = org.junit.jupiter.api.Assertions.assertInstanceOf(Map.class, returned.get(0));
                assertEquals("original", returnedInner.get("text"));
                assertTrue(returnedInner.containsKey("nullable"));
                assertNull(returnedInner.get("nullable"));
                returnedInner.clear();
                returned.clear();
                first.clear();
                Map<String, Object> second = client.read(getAddress(), key).result().document();
                List<?> again = org.junit.jupiter.api.Assertions.assertInstanceOf(List.class, second.get("arrayField"));
                Map<?, ?> againInner = org.junit.jupiter.api.Assertions.assertInstanceOf(Map.class, again.get(0));
                assertTrue(againInner.containsKey("nullable"));
                assertNull(againInner.get("nullable"));
                assertEquals("original", againInner.get("text"));
                assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, assertThrows(MulticloudDbException.class,
                        () -> client.upsert(getAddress(), key, null)).error().category());
                assertEquals(second, client.read(getAddress(), key).result().document(),
                        "rejected null upsert must leave the stored document unchanged");
            }
        } finally {
            safeDelete(key);
        }
    }

    private void write(String operation, MulticloudDbKey key, Map<String, Object> document) {
        switch (operation) {
            case "create" -> client.create(getAddress(), key, document);
            case "update" -> client.update(getAddress(), key, document);
            case "upsert" -> client.upsert(getAddress(), key, document);
            default -> throw new AssertionError(operation);
        }
    }

    private Map<String, Object> awaitPartialUpdateState(MulticloudDbKey key,
                                                        Consumer<Map<String, Object>> assertState) {
        return awaitRead(key, () -> client.read(getAddress(), key), assertState).document();
    }

    private DocumentResult awaitRead(MulticloudDbKey key, Supplier<OperationResponse<DocumentResult>> read,
                                     Consumer<Map<String, Object>> assertState) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        String interrupted = "Interrupted while waiting for " + key;
        AssertionFailedError lastMismatch;
        do {
            assertFalse(Thread.currentThread().isInterrupted(), interrupted);
            var response = read.get();
            assertNotNull(response, "A missing read must still return a response");
            var result = response.result();
            assertDiagnostics(response.diagnostics(), client.providerId(), "read", result == null ? NOT_FOUND : SUCCESS);
            assertFalse(Thread.currentThread().isInterrupted(), interrupted);
            lastMismatch = null;
            if (result != null) {
                assertNotNull(result.document(), "A successful read must contain a document");
                try {
                    assertState.accept(result.document());
                    return result;
                } catch (AssertionFailedError mismatch) {
                    lastMismatch = mismatch;
                }
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted, e);
            }
        } while (deadline - System.nanoTime() > 0);
        throw new AssertionError("Timed out waiting for " + key + "; last read: "
                + (lastMismatch == null ? "NOT_FOUND" : lastMismatch.getMessage()), lastMismatch);
    }

    @Test
    void defaultOptionsReadMetadata() throws Exception {
        var defaults = OperationOptions.builder().includeMetadata(true).build();
        var timeoutOnly = OperationOptions.withTimeout(Duration.ofSeconds(5));
        var noMetadata = OperationOptions.builder().includeMetadata(false).build();
        var key = ConformanceHarness.uniqueKey("defaults-metadata");
        var address = getAddress();
        try (var configured = createClient(defaults)) {
            configured.create(address, key, Map.of("status", "ready"));
            Supplier<OperationResponse<DocumentResult>> ordinaryRead = () -> configured.read(address, key);
            Consumer<Map<String, Object>> ready = doc -> assertEquals("ready", doc.get("status"));
            assertNotNull(awaitRead(key, ordinaryRead, ready).metadata());
            assertNotNull(awaitRead(key, () -> configured.read(address, key, timeoutOnly), ready).metadata());
            assertNull(awaitRead(key, () -> configured.read(address, key, noMetadata), ready).metadata());
            assertNotNull(awaitRead(key, ordinaryRead, ready).metadata());
        } finally {
            safeDelete(key);
        }
    }

    @Test
    void defaultOptionsApplyItemTtlOnlyWhenTheWriteSpecifiesIt() throws Exception {
        assumeTrue(client.capabilities().isSupported(Capability.ROW_LEVEL_TTL));
        var key = ConformanceHarness.uniqueKey("defaults-write-ttl");
        var address = getAddress();
        try (var configured = createClient(OperationOptions.builder().includeMetadata(true).build())) {
            writeAndCheckTtl(key, "created", 3600,
                    () -> configured.create(address, key, Map.of("status", "created"),
                            OperationOptions.builder().ttlSeconds(3600).build()));
            writeAndCheckTtl(key, "shorter", 600,
                    () -> configured.upsert(address, key, Map.of("status", "shorter"),
                            OperationOptions.builder().ttlSeconds(600).build()));
            writeAndCheckTtl(key, "replaced", null,
                    () -> configured.upsert(address, key, Map.of("status", "replaced"),
                            OperationOptions.withTimeout(Duration.ofSeconds(5))));
        } finally {
            safeDelete(key);
        }
    }

    @Test
    void defaultOptionsDoNotAddItemTtlToAnOrdinaryCreateOrPartialUpdate() throws Exception {
        assumeTrue(client.capabilities().isSupported(Capability.PARTIAL_UPDATE));
        var key = ConformanceHarness.uniqueKey("defaults-update-ttl");
        var address = getAddress();
        try (var configured = createClient(OperationOptions.builder().includeMetadata(true).build())) {
            writeAndCheckTtl(key, "seed", null,
                    () -> configured.create(address, key, Map.of("status", "seed")));
            writeAndCheckTtl(key, "patched", null,
                    () -> configured.update(address, key, Map.of("status", "patched")));
        } finally {
            safeDelete(key);
        }
    }

    private void writeAndCheckTtl(MulticloudDbKey key, String status, Integer seconds, Runnable write) {
        long start = Instant.now().getEpochSecond();
        write.run();
        long end = Instant.now().getEpochSecond();
        var readOptions = OperationOptions.builder().includeMetadata(true).build();
        var stored = awaitRead(key, () -> client.read(getAddress(), key, readOptions),
                doc -> assertEquals(status, doc.get("status")));
        if (client.capabilities().isSupported(Capability.ROW_LEVEL_TTL)) {
            assertStoredTtl(stored, seconds, start, end);
        }
    }

    @Test
    void partialUpdatePreservesOmittedFieldsAndReplacesNestedValues() {
        org.junit.jupiter.api.Assumptions.assumeTrue(client.capabilities().isSupported(Capability.PARTIAL_UPDATE));
        MulticloudDbKey key = MulticloudDbKey.of("conf-partial", UUID.randomUUID().toString());
        try {
            client.create(getAddress(), key, Map.of("status", "NEW", "owner", "ana",
                    "nestedObj", Map.of("old", 1, "shared", 2), "arrayField", List.of(1, 2)));
            var fields = new LinkedHashMap<String, Object>();
            fields.put("status", "DONE");
            fields.put("nestedObj", Map.of("new", 3));
            fields.put("arrayField", List.of());
            fields.put("nullable", null);
            fields.put("emptyObj", Map.of());
            assertNull(assertResponse(client.update(getAddress(), key, fields), client.providerId(), "update", SUCCESS));
            awaitPartialUpdateState(key, stored -> {
                assertEquals("ana", stored.get("owner"));
                assertEquals("DONE", stored.get("status"));
                Map<?, ?> nested = assertInstanceOf(Map.class, stored.get("nestedObj"));
                assertEquals(Set.of("new"), nested.keySet());
                assertEquals(3.0, assertInstanceOf(Number.class, nested.get("new")).doubleValue());
                assertEquals(List.of(), stored.get("arrayField"));
                assertTrue(stored.containsKey("nullable"), "nullable must be present");
                assertNull(stored.get("nullable"));
                assertEquals(Map.of(), stored.get("emptyObj"));
            });
            assertEquals(5, fields.size());
        } finally {
            safeDelete(key);
        }
    }

    @Test
    void partialUpdateUsesLiteralNamesAndEnforcesFieldCountWithoutChangingStoredState() {
        org.junit.jupiter.api.Assumptions.assumeTrue(client.capabilities().isSupported(Capability.PARTIAL_UPDATE));
        MulticloudDbKey key = MulticloudDbKey.of("conf-partial-literal", UUID.randomUUID().toString());
        try {
            client.create(getAddress(), key, Map.of("owner", "ana", "a", Map.of("b", "untouched")));
            var fields = new LinkedHashMap<String, Object>();
            fields.put("a.b", 1);
            fields.put("a/b~c", 2);
            fields.put(".", 3);
            fields.put("/", 4);
            fields.put("~", 5);
            fields.put("size", 6);
            fields.put(" customer ", 7);
            for (int i = 7; i < 10; i++) fields.put("field" + i, i);
            assertNull(assertResponse(client.update(getAddress(), key, fields), client.providerId(), "update", SUCCESS));
            Map<String, Object> stored = awaitPartialUpdateState(key, document -> {
                assertEquals("ana", document.get("owner"));
                assertEquals(Map.of("b", "untouched"), document.get("a"));
                fields.forEach((name, value) -> assertEquals(((Number) value).doubleValue(),
                        assertInstanceOf(Number.class, document.get(name), name).doubleValue(), name));
            });
            fields.put("eleventh", 11);
            var error = assertThrows(MulticloudDbException.class,
                    () -> client.update(getAddress(), key, fields));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, error.error().category());
            assertEquals("partial_update_field_count_limit", error.error().providerDetails().get("reason"));
            assertDiagnostics(error.diagnostics(), client.providerId(), "update", FAILURE);
            awaitPartialUpdateState(key, document -> assertEquals(stored, document));
        } finally {
            safeDelete(key);
        }
    }

    @Test
    void partialUpdateRejectsInvalidNamesAndTtlBeforeCapabilityLookup() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-partial-invalid", UUID.randomUUID().toString());
        for (String name : List.of("", " \t", "id", "ID", "partitionKey", "PARTITIONKEY",
                "sortKey", "SORTKEY", "ttl", "TTL", "ttlExpiry", "TTLEXPIRY", "data", "DATA",
                "_custom", "x".repeat(50_001), "\u00e9".repeat(25_001))) {
            var failure = assertThrows(MulticloudDbException.class,
                    () -> client.update(getAddress(), key, Map.of(name, "value")));
            assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
            assertEquals("update", failure.error().operation());
            assertFalse(failure.error().retryable());
        }
        var failure = assertThrows(MulticloudDbException.class,
                () -> client.update(getAddress(), key, Map.of("status", "DONE"),
                        OperationOptions.builder().ttlSeconds(120).build()));
        assertEquals(MulticloudDbErrorCategory.INVALID_REQUEST, failure.error().category());
        assertEquals("partial_update_ttl_option", failure.error().providerDetails().get("reason"));
        assertEquals("update", failure.error().operation());
        assertFalse(failure.error().retryable());
    }

    @Test @Order(1)
    @DisplayName("upsert + read roundtrip")
    void upsertAndRead() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-test-1", "conf-test-1");
        assertNull(assertResponse(client.upsert(getAddress(), key,
                Map.of("title", "Conformance Test Item", "value", 42, "active", true)),
                client.providerId(), "upsert", SUCCESS));

        DocumentResult result = assertResponse(client.read(getAddress(), key), client.providerId(), "read", SUCCESS);
        assertNotNull(result, "Document should be returned after upsert");
        assertEquals("Conformance Test Item", result.document().get("title"));
        assertEquals(42, ((Number) result.document().get("value")).intValue());
        assertEquals(true, result.document().get("active"));
    }

    @Test @Order(2)
    @DisplayName("upsert overwrites existing document (full replacement, no partial merge)")
    void upsertOverwrites() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-test-upsert", "conf-test-upsert");
        client.upsert(getAddress(), key, Map.of("version", 1, "originalOnly", "should-disappear", "shared", "v1"));
        client.upsert(getAddress(), key, Map.of("version", 2, "extra", "field", "shared", "v2"));

        DocumentResult result = client.read(getAddress(), key).result();
        assertNotNull(result);
        Map<String, Object> doc = result.document();
        assertEquals(2, ((Number) doc.get("version")).intValue(), "version should be replaced");
        assertEquals("v2", doc.get("shared"), "shared field should be replaced");
        assertTrue(doc.containsKey("extra"), "new field should be present");
        // upsert is a full document replacement — fields from the previous version
        // that are not in the new payload must NOT survive (no partial merge).
        assertFalse(doc.containsKey("originalOnly"),
                "upsert must fully replace the document; stale fields must not survive");
        safeDelete(key);
    }

    @Test @Order(3)
    @DisplayName("read miss returns a non-null response with null result and NOT_FOUND")
    void readNonExistent() {
        assertNull(assertResponse(client.read(getAddress(),
                        MulticloudDbKey.of("does-not-exist-xyz", "does-not-exist-xyz")),
                client.providerId(), "read", NOT_FOUND), "Missing document must have a null result");
    }

    @Test @Order(4)
    @DisplayName("delete removes document")
    void deleteDocument() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-test-delete", "conf-test-delete");
        client.upsert(getAddress(), key, Map.of("title", "To be deleted"));
        assertNotNull(client.read(getAddress(), key).result());
        assertNull(assertResponse(client.delete(getAddress(), key), client.providerId(), "delete", SUCCESS));
        assertNull(assertResponse(client.read(getAddress(), key), client.providerId(), "read", NOT_FOUND));
    }

    @Test @Order(5)
    @DisplayName("delete of nonexistent key is a silent no-op (idempotent)")
    void deleteOfMissingKeyIsSilent() {
        // Use a per-invocation unique key so a previous failed run, a parallel runner,
        // or seeded state cannot accidentally make the key exist when this test runs.
        String unique = "never-existed-" + UUID.randomUUID();
        MulticloudDbKey key = MulticloudDbKey.of(unique, unique);
        // Delete is the LCD across Cosmos/Dynamo/Spanner: a missing key is a silent
        // no-op, never an exception. Callers that need NOT_FOUND on a missing key
        // must use update() instead.
        assertNull(assertResponse(assertDoesNotThrow(() -> client.delete(getAddress(), key),
                "Delete of a nonexistent key must be silent — providers must not throw on missing"),
                client.providerId(), "delete", SUCCESS));
    }

    @Test @Order(6)
    @DisplayName("query returns items")
    void queryAll() {
        for (int i = 1; i <= 3; i++) {
            client.upsert(getAddress(), MulticloudDbKey.of("conf-query-" + i, "conf-query-" + i), Map.of("title", "Query Item " + i, "batch", "conformance"));
        }
        var pageResponse = client.query(getAddress(),
                QueryRequest.builder().expression("SELECT * FROM c").maxPageSize(50).build());
        QueryPage page = pageResponse.result();
        assertNotNull(page);
        assertFalse(page.items().isEmpty(), "Query should return at least our inserted items");
        assertDiagnostics(pageResponse.diagnostics(), client.providerId(), "query", SUCCESS);
        assertEquals(page.items().size(), pageResponse.diagnostics().itemCount());
        for (int i = 1; i <= 3; i++) safeDelete(MulticloudDbKey.of("conf-query-" + i, "conf-query-" + i));
    }

    @Test @Order(7)
    @DisplayName("query with page size limits results")
    void queryPaging() {
        for (int i = 1; i <= 5; i++) {
            client.upsert(getAddress(), MulticloudDbKey.of("conf-page-" + i, "conf-page-" + i), Map.of("title", "Page Item " + i));
        }
        QueryPage page1 = client.query(getAddress(),
                QueryRequest.builder().expression("SELECT * FROM c").maxPageSize(2).build()).result();
        assertNotNull(page1);
        assertTrue(page1.items().size() <= 2, "Page should respect pageSize limit");
        for (int i = 1; i <= 5; i++) safeDelete(MulticloudDbKey.of("conf-page-" + i, "conf-page-" + i));
    }

    @Test @Order(8)
    @DisplayName("capabilities returns non-empty set")
    void capabilities() {
        CapabilitySet caps = client.capabilities();
        assertNotNull(caps);
        assertFalse(caps.all().isEmpty(), "Provider should declare at least one capability");
    }

    @Test @Order(9)
    @DisplayName("providerId matches expected provider")
    void providerId() {
        assertNotNull(client.providerId());
    }

    @Test @Order(10)
    @DisplayName("cleanup conformance test items")
    void cleanup() {
        safeDelete(MulticloudDbKey.of("conf-test-1", "conf-test-1"));
    }

    // ── Partition-key-scoped query tests ──────────────────────────────────────

    @Test @Order(11)
    @DisplayName("partitionKey scopes query to matching items only")
    void queryByPartitionKey() {
        for (int i = 1; i <= 3; i++)
            client.upsert(getAddress(), MulticloudDbKey.of("alpha", "pk-alpha-" + i), Map.of("title", "Alpha Item " + i, "group", "alpha"));
        for (int i = 1; i <= 2; i++)
            client.upsert(getAddress(), MulticloudDbKey.of("beta", "pk-beta-" + i), Map.of("title", "Beta Item " + i, "group", "beta"));

        QueryPage alphaPage = client.query(getAddress(),
                QueryRequest.builder().partitionKey("alpha").maxPageSize(100).build()).result();
        assertNotNull(alphaPage);
        assertEquals(3, alphaPage.items().size(), "Partition 'alpha' should contain exactly 3 items");
        for (Map<String, Object> item : alphaPage.items())
            assertEquals("alpha", str(item, "group"), "All items should belong to the alpha group");

        QueryPage betaPage = client.query(getAddress(),
                QueryRequest.builder().partitionKey("beta").maxPageSize(100).build()).result();
        assertNotNull(betaPage);
        assertEquals(2, betaPage.items().size(), "Partition 'beta' should contain exactly 2 items");

        for (int i = 1; i <= 3; i++) safeDelete(MulticloudDbKey.of("alpha", "pk-alpha-" + i));
        for (int i = 1; i <= 2; i++) safeDelete(MulticloudDbKey.of("beta", "pk-beta-" + i));
    }

    @Test @Order(12)
    @DisplayName("partitionKey null falls back to cross-partition query (returns items from multiple partitions)")
    void queryWithoutPartitionKey() {
        // Per-run unique marker so a long-lived emulator (or leftover items
        // from a previously failed run) cannot interfere with the assertion:
        // we only ever see items seeded by *this* invocation.
        String marker = "cross-conf-" + java.util.UUID.randomUUID();
        client.upsert(getAddress(), MulticloudDbKey.of("cross-a", "pk-cross-a"), Map.of("title", "Cross-A", "marker", marker));
        client.upsert(getAddress(), MulticloudDbKey.of("cross-b", "pk-cross-b"), Map.of("title", "Cross-B", "marker", marker));

        // Iterate continuation tokens so we evaluate the *full* result set
        // for this marker, not just the first page. With a fixed marker we
        // could otherwise be fooled by leftover rows pushing the seeded items
        // past page-1.
        Set<String> seenPartitions = new HashSet<>();
        String continuation = null;
        do {
            QueryRequest.Builder qb = QueryRequest.builder()
                    .expression("marker = @m")
                    .parameter("m", marker)
                    .maxPageSize(200);
            if (continuation != null) qb.continuationToken(continuation);
            QueryPage page = client.query(getAddress(), qb.build()).result();
            assertNotNull(page);
            for (Map<String, Object> item : page.items()) {
                String t = str(item, "title");
                if ("Cross-A".equals(t)) seenPartitions.add("cross-a");
                else if ("Cross-B".equals(t)) seenPartitions.add("cross-b");
            }
            continuation = page.continuationToken();
        } while (continuation != null);

        // Cross-partition query must return items from BOTH partitions, not just one.
        assertTrue(seenPartitions.size() >= 2,
                "Cross-partition query should surface items from at least 2 distinct partitions; saw: "
                        + seenPartitions);

        safeDelete(MulticloudDbKey.of("cross-a", "pk-cross-a"));
        safeDelete(MulticloudDbKey.of("cross-b", "pk-cross-b"));
    }

    @Test @Order(13)
    @DisplayName("partitionKey for nonexistent partition returns empty result")
    void queryNonexistentPartition() {
        QueryPage page = client.query(getAddress(),
                QueryRequest.builder().partitionKey("nonexistent-partition-xyz").maxPageSize(100).build()).result();
        assertNotNull(page);
        assertTrue(page.items().isEmpty(),
                "Query on nonexistent partition should return no items");
    }

    // ── Type fidelity / CRUD edge cases ───────────────────────────────────────

    @Test @Order(14)
    @DisplayName("upsert + read preserves all primitive types and structure")
    void typeFidelityRoundtrip() {
        MulticloudDbKey key = MulticloudDbKey.of("conf-types", "conf-types");
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("strField", "hello-world");
        doc.put("intField", 12345);
        doc.put("longField", 9_876_543_210L);
        doc.put("bigLongField", 9_007_199_254_740_991L);
        doc.put("doubleField", 3.14159);
        doc.put("boolTrue", true);
        doc.put("boolFalse", false);
        doc.put("nullField", null);
        doc.put("nestedObj", Map.of("inner", "value", "n", 7));
        doc.put("arrayField", List.of("a", "b", "c"));
        doc.put("emptyArray", List.of());

        try {
            client.upsert(getAddress(), key, doc);
            DocumentResult r = client.read(getAddress(), key).result();
            assertNotNull(r, "Document should be readable after upsert");
            Map<String, Object> d = r.document();

            assertEquals("hello-world", d.get("strField"), "string fidelity");
            // Mathematical equality alone would hide an integer-to-floating promotion.
            assertTrue(integral(d.get("intField")),
                    "int field must round-trip as an integral JSON number, not a double");
            assertEquals(12345, ((Number) d.get("intField")).intValue(), "int value fidelity");
            assertTrue(integral(d.get("longField")),
                    "long field must round-trip as an integral JSON number, not a double");
            assertEquals(9_876_543_210L, ((Number) d.get("longField")).longValue(),
                    "long value fidelity without losing precision");
            assertTrue(integral(d.get("bigLongField")),
                    "the LCD integer boundary must round-trip as an integral JSON number");
            assertEquals(9_007_199_254_740_991L, ((Number) d.get("bigLongField")).longValue(),
                    "LCD integer boundary value fidelity");
            assertEquals(3.14159, ((Number) d.get("doubleField")).doubleValue(), "double fidelity");
            assertEquals(true, d.get("boolTrue"), "boolean true fidelity");
            assertEquals(false, d.get("boolFalse"), "boolean false fidelity");
            assertTrue(d.containsKey("nullField"), "null field should round-trip as a present field");
            assertNull(d.get("nullField"), "null field should round-trip as explicit null");
            assertNotNull(d.get("nestedObj"), "nested object should be present");
            Map<?, ?> nested = (Map<?, ?>) d.get("nestedObj");
            assertEquals("value", nested.get("inner"), "nested object fidelity");
            assertEquals(7, ((Number) nested.get("n")).intValue(), "nested numeric fidelity");
            assertNotNull(d.get("arrayField"), "array should be present");
            assertTrue(d.get("arrayField") instanceof List<?>, "array kind fidelity");
            List<?> array = (List<?>) d.get("arrayField");
            assertEquals(3, array.size(), "array size fidelity");
            assertEquals("a", array.get(0), "array element fidelity");
            assertEquals(List.of(), d.get("emptyArray"), "empty array fidelity");
        } finally {
            safeDelete(key);
        }
    }

    @Test @Order(14)
    @DisplayName("LCD numeric boundaries survive scalar and nested read/query/rewrite round trips")
    void numericBoundaryRoundtrip() {
        String id = "conf-numeric-" + java.util.UUID.randomUUID();
        MulticloudDbKey key = MulticloudDbKey.of(id, id);
        try {
            for (Number value : List.<Number>of(Integer.MIN_VALUE, Integer.MAX_VALUE,
                    -9_007_199_254_740_991L, 9_007_199_254_740_991L,
                    0.0D, -0.0D, 0.1D, 1E-130, -1E-130,
                    Math.nextUp(1E-130), 9_007_199_254_740_991D, -9_007_199_254_740_991D)) {
                String field = value instanceof Double ? "doubleField"
                        : value instanceof Integer ? "intField" : "longField";
                Map<String, Object> input = Map.of(field, value,
                        "nestedObj", Map.of("n", value), "arrayField", List.of(value));
                client.upsert(getAddress(), key, input);
                Map<String, Object> read = client.read(getAddress(), key).result().document();
                QueryPage page = client.query(getAddress(), QueryRequest.builder().partitionKey(id).build()).result();
                assertEquals(1, page.items().size());
                for (Map<String, Object> result : List.of(read, page.items().get(0))) {
                    assertNumericBoundary(result, field, value);
                    client.upsert(getAddress(), key, Map.of(
                            field, result.get(field),
                            "nestedObj", result.get("nestedObj"),
                            "arrayField", result.get("arrayField")));
                    assertNumericBoundary(client.read(getAddress(), key).result().document(), field, value);
                }
            }
        } finally {
            safeDelete(key);
        }
    }

    private static void assertNumericBoundary(Map<String, Object> document, String field, Number expected) {
        Map<?, ?> nested = assertInstanceOf(Map.class, document.get("nestedObj"));
        List<?> array = assertInstanceOf(List.class, document.get("arrayField"));
        assertEquals(1, array.size());
        for (Object value : List.of(document.get(field), nested.get("n"), array.get(0))) {
            Number actual = assertInstanceOf(Number.class, value);
            if (expected instanceof Double) {
                assertTrue(expected.doubleValue() == actual.doubleValue(),
                        "preserve the input Double value; either zero sign is allowed");
            } else {
                assertTrue(integral(actual), "integer input must retain an integral representation");
                assertEquals(expected.longValue(), actual.longValue(), "preserve the input integer value");
            }
        }
    }

    private static boolean integral(Object value) {
        return value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long
                || value instanceof java.math.BigInteger;
    }

    @Test @Order(15)
    @DisplayName("create of duplicate key throws MulticloudDbException with CONFLICT")
    void createDuplicateKeyThrowsConflict() {
        // Per-run unique key. A fixed key would make this test flaky: a
        // previous failed run (or a long-lived emulator) could leave the row
        // behind, causing the *first* create() to spuriously throw CONFLICT
        // before the second call (the actual subject of the assertion) runs.
        String unique = "conf-dup-" + java.util.UUID.randomUUID();
        MulticloudDbKey key = MulticloudDbKey.of(unique, unique);
        try {
            client.create(getAddress(), key, Map.of("title", "first"));
            MulticloudDbException ex = assertThrows(MulticloudDbException.class,
                    () -> client.create(getAddress(), key, Map.of("title", "second")),
                    "create of duplicate key must throw");
            assertEquals(MulticloudDbErrorCategory.CONFLICT, ex.error().category(),
                    "Duplicate-create must normalize to CONFLICT across providers");
            assertDiagnostics(ex.diagnostics(), client.providerId(), "create", FAILURE);
        } finally {
            safeDelete(key);
        }
    }

    @Test @Order(16)
    @DisplayName("query with no matches returns empty page (not null, not exception)")
    void queryWithNoMatchesReturnsEmptyPage() {
        // Per-run unique sentinel — guarantees no document in long-lived emulator
        // state or shared test environments accidentally satisfies the predicate.
        String unmatchableTitle = "no-document-has-this-title-" + java.util.UUID.randomUUID();
        var pageResponse = client.query(getAddress(),
                QueryRequest.builder()
                        .expression("title = @t")
                        .parameter("t", unmatchableTitle)
                        .maxPageSize(50)
                        .build());
        QueryPage page = pageResponse.result();
        assertNotNull(page, "Query must return a non-null page even when no items match");
        assertNotNull(page.items(), "Page items() must never be null");
        assertTrue(page.items().isEmpty(), "Items list must be empty when no documents match");
        assertDiagnostics(pageResponse.diagnostics(), client.providerId(), "query", SUCCESS);
        assertEquals(0, pageResponse.diagnostics().itemCount());
    }

    @Test @Order(17)
    @DisplayName("page-size invariance: total items is the same for any page size")
    void pageSizeInvariantTotalCount() {
        // Seed a known set in a dedicated partition so we have a deterministic universe.
        String pk = "page-invariance";
        int seedCount = 7;
        String marker = "pi-" + UUID.randomUUID().toString().substring(0, 6);
        for (int i = 1; i <= seedCount; i++) {
            client.upsert(getAddress(), MulticloudDbKey.of(pk, "pi-" + i), Map.of("marker", marker, "n", i));
        }
        try {
            // Compare the actual *set* of returned items, not just counts.
            // A buggy provider that returns 7 items at pageSize=50 and a
            // different 7 items at pageSize=1 (e.g. one stale + one missing)
            // would yield identical counts but a set-equality failure here
            // — that's the regression this assertion guards against.
            Set<String> idsAtPage1 = exhaustiveCount(pk, marker, 1);
            Set<String> idsAtPage3 = exhaustiveCount(pk, marker, 3);
            Set<String> idsAtPage50 = exhaustiveCount(pk, marker, 50);

            assertEquals(seedCount, idsAtPage1.size(),
                    "Page size 1 must yield all " + seedCount + " items via continuation");
            assertEquals(idsAtPage1, idsAtPage3,
                    "Page sizes 1 and 3 must yield the identical *set* of items "
                            + "(same identities, no duplicates, no omissions)");
            assertEquals(idsAtPage1, idsAtPage50,
                    "Page sizes 1 and 50 must yield the identical *set* of items "
                            + "(same identities, no duplicates, no omissions)");
        } finally {
            for (int i = 1; i <= seedCount; i++) safeDelete(MulticloudDbKey.of(pk, "pi-" + i));
        }
    }

    private Set<String> exhaustiveCount(String partition, String marker, int pageSize) {
        Set<String> seenIds = new LinkedHashSet<>();
        String token = null;
        int safety = 0;
        do {
            QueryRequest.Builder b = QueryRequest.builder()
                    .partitionKey(partition)
                    .expression("marker = @m")
                    .parameter("m", marker)
                    .maxPageSize(pageSize);
            if (token != null) b.continuationToken(token);
            var pResponse = client.query(getAddress(), b.build());
            QueryPage p = pResponse.result();
            assertNotNull(p);
            assertDiagnostics(pResponse.diagnostics(), client.providerId(), "query", SUCCESS);
            assertEquals(p.items().size(), pResponse.diagnostics().itemCount());
            for (Map<String, Object> item : p.items()) {
                // The seed loop assigns the field "n" the values 1..seedCount, one
                // value per inserted document, so "n" is guaranteed unique within
                // this test's universe and works as a portable stable id across
                // all providers (Cosmos does not inject a "sortKey" field on
                // returned items, only "id" + "partitionKey", so a key-based
                // dedup would not be portable here).
                String stableId = str(item, "n");
                assertTrue(seenIds.add(stableId),
                        "Pagination at pageSize=" + pageSize
                                + " produced a duplicate item (n=" + stableId + ")");
            }
            token = p.continuationToken();
            safety++;
            if (safety > 1000) fail("Pagination did not terminate within 1000 pages");
        } while (token != null);
        return seenIds;
    }

    // ── Lifecycle / configuration tests ───────────────────────────────────────

    @Test @Order(18)
    @DisplayName("close() is idempotent — calling twice does not throw")
    void closeIsIdempotent() throws Exception {
        // Use a dedicated, throwaway client so the shared @BeforeEach/@AfterEach
        // lifecycle is not perturbed. The shared `client` field is left untouched,
        // so @AfterEach will close exactly one (still-open) client as designed.
        MulticloudDbClient throwaway = createClient();
        assertDoesNotThrow(throwaway::close, "first close() must not throw");
        assertDoesNotThrow(throwaway::close,
                "second close() on an already-closed client must be a no-op");
    }

    @Test @Order(21)
    @DisplayName("post-close operations throw MulticloudDbException(CLIENT_CLOSED, retryable=false)")
    void postCloseOperationsThrowClientClosed() throws Exception {
        // Use a dedicated throwaway client so the shared @BeforeEach/@AfterEach
        // lifecycle is not perturbed. The shared `client` field is left untouched,
        // so @AfterEach will close exactly one (still-open) client as designed.
        //
        // Provider-portability contract: after close(), every public CRUD/query
        // entry point must surface a typed CLIENT_CLOSED envelope
        // rather than leaking a raw IllegalStateException from the underlying
        // SDK (azure-cosmos, aws-sdk, google-cloud-spanner). Telemetry,
        // retry-policy, and circuit-breaker layers all branch on the typed
        // category, so a raw exception would silently bypass those layers and
        // be classified as a generic transport error.
        //
        // CLIENT_CLOSED must also be retryable()==false: closing is a terminal
        // lifecycle state, and a retrying caller would loop indefinitely.
        MulticloudDbClient throwaway = createClient();
        throwaway.close();

        ResourceAddress address = getAddress();
        String marker = "closed-" + UUID.randomUUID().toString().substring(0, 8);
        MulticloudDbKey key = MulticloudDbKey.of(marker, marker);
        QueryRequest q = QueryRequest.builder().build();

        // Mutating ops fail before any network call, so no cleanup is needed —
        // the closed client cannot have written anything.
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.create(address, key, Map.of("k", "v"), null)),
                "create");
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.read(address, key, null)),
                "read");
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.update(address, key, Map.of("k", "v"), null)),
                "update");
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.upsert(address, key, Map.of("k", "v"), null)),
                "upsert");
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.delete(address, key, null)),
                "delete");
        assertClientClosed(assertThrows(MulticloudDbException.class,
                () -> throwaway.query(address, q, null)),
                "query");
    }

    private static void assertClientClosed(MulticloudDbException ex, String operation) {
        assertDiagnostics(ex.diagnostics(), ex.error().provider(), operation, FAILURE);
        assertEquals(MulticloudDbErrorCategory.CLIENT_CLOSED, ex.error().category(),
                operation + ": post-close operation must surface CLIENT_CLOSED, not "
                        + ex.error().category());
        assertFalse(ex.error().retryable(),
                operation + ": CLIENT_CLOSED must be non-retryable (terminal lifecycle state)");
        // Telemetry / diagnostics / retry layers branch on the operation name to
        // attribute post-close failures; assert it matches the caller's op so a
        // future regression renaming the OperationNames constants or wiring the
        // wrong constant into a checkOpen() call fails loudly here.
        assertEquals(operation, ex.error().operation(),
                operation + ": post-close error must attribute operation to the caller's op, "
                        + "not '" + ex.error().operation() + "'");
    }

    // ── Portable expression runtime parity ────────────────────────────────────
    //
    // The us1b ExpressionTranslationTest already covers translation. These tests
    // verify that the *runtime* result sets match expectations across all
    // providers for operators and portable functions that historically were only
    // tested at translation time.

    @Test @Order(30)
    @DisplayName("comparison operators (=, !=, <, <=, >, >=) yield expected runtime result sets")
    void runtimeComparisonOperators() {
        String pk = "cmp-conf";
        String marker = "cmp-" + UUID.randomUUID().toString().substring(0, 6);
        // Seed 5 items with ages 10, 20, 30, 40, 50.
        int[] ages = { 10, 20, 30, 40, 50 };
        for (int a : ages) {
            client.upsert(getAddress(), MulticloudDbKey.of(pk, "cmp-" + a), Map.of("marker", marker, "age", a));
        }
        try {
            // Each pair: expression, expected count
            assertCount("age = @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 1, "=");
            assertCount("age != @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 4, "!=");
            assertCount("age < @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 2, "<");
            assertCount("age <= @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 3, "<=");
            assertCount("age > @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 2, ">");
            assertCount("age >= @v AND marker = @m", Map.of("v", 30, "m", marker), pk, 3, ">=");
        } finally {
            for (int a : ages) safeDelete(MulticloudDbKey.of(pk, "cmp-" + a));
        }
    }

    @Test @Order(31)
    @DisplayName("IN and BETWEEN yield expected runtime result sets")
    void runtimeInAndBetween() {
        // Use a unique partition key suffix so cleanup is precise even when
        // earlier runs of this test left rows behind in long-lived emulator state.
        String pk = "inbtw-" + UUID.randomUUID().toString().substring(0, 6);
        String marker = "ib-" + UUID.randomUUID().toString().substring(0, 6);
        int[] ages = { 10, 20, 30, 40, 50 };
        for (int a : ages) {
            client.upsert(getAddress(), MulticloudDbKey.of(pk, "ib-" + a), Map.of("marker", marker, "age", a));
        }
        try {
            assertCount("age IN (@a, @b, @c) AND marker = @m",
                    Map.of("a", 10, "b", 30, "c", 50, "m", marker), pk, 3, "IN");
            assertCount("age BETWEEN @lo AND @hi AND marker = @m",
                    Map.of("lo", 20, "hi", 40, "m", marker), pk, 3, "BETWEEN");
        } finally {
            for (int a : ages) safeDelete(MulticloudDbKey.of(pk, "ib-" + a));
        }
    }

    private void assertCount(String expr, Map<String, Object> params,
                             String partitionKey, int expected, String label) {
        QueryRequest.Builder b = QueryRequest.builder()
                .expression(expr)
                .partitionKey(partitionKey)
                .maxPageSize(100);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            b.parameter(e.getKey(), e.getValue());
        }
        QueryPage page = client.query(getAddress(), b.build()).result();
        assertNotNull(page, "page must not be null for " + label);
        assertEquals(expected, page.items().size(),
                "Operator '" + label + "' should match exactly " + expected + " items; expr=" + expr);
    }
}
