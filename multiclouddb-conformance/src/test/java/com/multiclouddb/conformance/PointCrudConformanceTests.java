// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.ResourceAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.multiclouddb.api.OperationOutcome.FAILURE;
import static com.multiclouddb.api.OperationOutcome.NOT_FOUND;
import static com.multiclouddb.api.OperationOutcome.SUCCESS;
import static com.multiclouddb.conformance.ConformanceHarness.assertDiagnostics;
import static com.multiclouddb.conformance.ConformanceHarness.assertResponse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Point-operation contracts that require only create, read, and delete access. */
abstract class PointCrudConformanceTests {
    protected abstract MulticloudDbClient createClient();
    protected abstract ResourceAddress getAddress();
    protected abstract DocumentResult roundTripDocument(MulticloudDbKey key, Map<String, Object> document);

    protected MulticloudDbClient client;

    @BeforeEach
    void setUp() throws Exception {
        if (Boolean.getBoolean("packagedArtifacts")) ConformanceHarness.assertPackagedProviders();
        client = createClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) client.close();
    }

    /** Delete is idempotent; genuine cleanup failures are not suppressed. */
    protected void safeDelete(MulticloudDbKey key) {
        client.delete(getAddress(), key);
    }

    @Test @Order(3)
    @DisplayName("read miss returns a non-null response with null result and NOT_FOUND")
    void readNonExistent() {
        assertNull(assertResponse(client.read(getAddress(), uniqueKey()),
                client.providerId(), "read", NOT_FOUND), "Missing document must have a null result");
    }

    @Test @Order(4)
    @DisplayName("delete removes document")
    void deleteDocument() throws Exception {
        MulticloudDbKey key = uniqueKey();
        try (AutoCloseable cleanup = () -> safeDelete(key)) {
            client.create(getAddress(), key, Map.of("title", "To be deleted"));
            assertNotNull(client.read(getAddress(), key).result());
            assertNull(assertResponse(client.delete(getAddress(), key), client.providerId(), "delete", SUCCESS));
            assertNull(assertResponse(client.read(getAddress(), key), client.providerId(), "read", NOT_FOUND));
        }
    }

    @Test @Order(5)
    @DisplayName("delete of nonexistent key is a silent no-op (idempotent)")
    void deleteOfMissingKeyIsSilent() {
        MulticloudDbKey key = uniqueKey();
        assertNull(assertResponse(assertDoesNotThrow(() -> client.delete(getAddress(), key),
                "Delete of a nonexistent key must be silent — providers must not throw on missing"),
                client.providerId(), "delete", SUCCESS));
    }

    @Test @Order(14)
    @DisplayName("point read preserves primitive types and document structure")
    void typeFidelityRoundtrip() throws Exception {
        MulticloudDbKey key = uniqueKey();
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

        try (AutoCloseable cleanup = () -> safeDelete(key)) {
            DocumentResult result = roundTripDocument(key, doc);
            assertNotNull(result, "Document should be readable after writing");
            Map<String, Object> d = result.document();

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
        }
    }

    @Test @Order(15)
    @DisplayName("create of duplicate key throws MulticloudDbException with CONFLICT")
    void createDuplicateKeyThrowsConflict() throws Exception {
        MulticloudDbKey key = uniqueKey();
        try (AutoCloseable cleanup = () -> safeDelete(key)) {
            client.create(getAddress(), key, Map.of("title", "first"));
            MulticloudDbException ex = assertThrows(MulticloudDbException.class,
                    () -> client.create(getAddress(), key, Map.of("title", "second")),
                    "create of duplicate key must throw");
            assertEquals(MulticloudDbErrorCategory.CONFLICT, ex.error().category(),
                    "Duplicate-create must normalize to CONFLICT across providers");
            assertDiagnostics(ex.diagnostics(), client.providerId(), "create", FAILURE);
        }
    }

    protected static boolean integral(Object value) {
        return value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long
                || value instanceof java.math.BigInteger;
    }

    private static MulticloudDbKey uniqueKey() {
        String id = "conf-point-" + UUID.randomUUID();
        return MulticloudDbKey.of(id, id);
    }
}
