// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.multiclouddb.api.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The built-in clients run unchanged; only the transport behind each service is local. */
abstract class RequestTimeoutContract {
    static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    static final MulticloudDbKey KEY = MulticloudDbKey.of("tenant", "id");
    static final Map<String, Object> DOC = Map.of("name", "value");
    static final QueryRequest PAGE = QueryRequest.builder().partitionKey("tenant").maxPageSize(1).build();
    static final Duration SHORT = Duration.ofMillis(120);
    static final OperationOptions LONG = OperationOptions.withTimeout(Duration.ofSeconds(8));

    final AtomicInteger attempts = new AtomicInteger();
    volatile int delayMillis;
    volatile boolean retryFirst;
    volatile boolean firstPage;

    record Reply(int delayMillis, boolean retry) {}

    final Reply nextReply() {
        int attempt = attempts.incrementAndGet();
        return retryFirst ? new Reply(attempt == 1 ? 300 : 650, attempt == 1) : new Reply(delayMillis, false);
    }

    abstract MulticloudDbClient open(OperationOptions defaults) throws Exception;

    @Test
    void nativeAndTranslatedQueryRoutesRespectTheOverride() throws Exception {
        var routes = List.of(QueryRequest.builder().nativeExpression("SELECT * FROM items").partitionKey("tenant").build(),
                QueryRequest.builder().expression("name = @p").parameter("p", "value").partitionKey("tenant").build());
        try (var client = open(LONG)) {
            for (var route : routes) client.query(ADDRESS, route);
            delayMillis = 1500;
            for (var route : routes) {
                timeout(client, "query", SHORT, () -> client.query(ADDRESS, route, OperationOptions.withTimeout(SHORT)));
            }
        }
    }

    @Test
    void defaultCoversEachSupportedOperationAndDoesNotReturnALateResult() throws Exception {
        try (var client = open(OperationOptions.withTimeout(SHORT))) {
            client.read(ADDRESS, KEY, LONG);
            client.query(ADDRESS, PAGE, LONG);
            client.create(ADDRESS, KEY, DOC, LONG);
            client.upsert(ADDRESS, KEY, DOC, LONG);
            client.delete(ADDRESS, KEY, LONG);
            boolean update = client.capabilities().isSupported(Capability.PARTIAL_UPDATE);
            if (update) client.update(ADDRESS, KEY, DOC, LONG);

            delayMillis = 250;
            assertNotNull(client.read(ADDRESS, KEY, LONG).result(), "a longer override must outlive the default");
            delayMillis = 1500;
            timeout(client, "read", SHORT, () -> client.read(ADDRESS, KEY));
            timeout(client, "query", SHORT, () -> client.query(ADDRESS, PAGE));
            timeout(client, "create", SHORT, () -> client.create(ADDRESS, KEY, DOC));
            timeout(client, "upsert", SHORT, () -> client.upsert(ADDRESS, KEY, DOC));
            timeout(client, "delete", SHORT, () -> client.delete(ADDRESS, KEY));
            if (update) {
                timeout(client, "update", SHORT, () -> client.update(ADDRESS, KEY, DOC));
            } else {
                int before = attempts.get();
                var ex = assertThrows(MulticloudDbException.class, () -> client.update(ADDRESS, KEY, DOC));
                assertEquals(MulticloudDbErrorCategory.UNSUPPORTED_CAPABILITY, ex.error().category());
                assertEquals(before, attempts.get());
            }
        }
    }

    @Test
    void continuationCallStartsAFreshBudget() throws Exception {
        var budget = Duration.ofMillis(350);
        try (var client = open(OperationOptions.withTimeout(budget))) {
            client.query(ADDRESS, PAGE, LONG);
            firstPage = true;
            delayMillis = 100;
            var first = client.query(ADDRESS, PAGE).result();
            assertNotNull(first.continuationToken());
            Thread.sleep(budget.toMillis());
            firstPage = false;
            var next = QueryRequest.builder().partitionKey("tenant").maxPageSize(1)
                    .continuationToken(first.continuationToken()).build();
            assertFalse(client.query(ADDRESS, next).result().hasMore());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"read", "query"})
    void overrideAffectsOnlyThisCallAndAnUnsetClientKeepsNativeDefaults(String operation) throws Exception {
        var shortOverride = Duration.ofMillis(25);
        try (var client = open(LONG)) {
            invoke(client, operation, OperationOptions.defaults());
            delayMillis = 250;
            timeout(client, operation, shortOverride, () -> invoke(client, operation, OperationOptions.withTimeout(shortOverride)));
            assertNotNull(invoke(client, operation, OperationOptions.defaults()).result());
        }
        try (var client = open(OperationOptions.defaults())) {
            assertNotNull(invoke(client, operation, OperationOptions.defaults()).result());
        }
    }

    private static OperationResponse<?> invoke(MulticloudDbClient client, String operation, OperationOptions options) {
        return operation.equals("read") ? client.read(ADDRESS, KEY, options) : client.query(ADDRESS, PAGE, options);
    }

    void retriedCall(MulticloudDbClient client, OperationOptions options) {
        client.read(ADDRESS, KEY, options);
    }

    String retriedOperation() { return OperationNames.READ; }

    @Test
    void nativeRetryUsesWhatRemainsOfTheOriginalBudget() throws Exception {
        try (var client = open(OperationOptions.defaults())) {
            retriedCall(client, LONG);
            attempts.set(0);
            retryFirst = true;
            // Both native responses individually fit; the two together do not.
            var budget = Duration.ofMillis(850);
            timeout(client, retriedOperation(), budget, () -> retriedCall(client, OperationOptions.withTimeout(budget)));
            assertEquals(2, attempts.get(), "the native retry must actually have reached the transport");
        }
    }

    static MulticloudDbException timeout(MulticloudDbClient client, String operation, Duration budget, Executable action) {
        long start = System.nanoTime();
        var ex = assertThrows(MulticloudDbException.class, action);
        var elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertEquals("TIMEOUT", ex.error().category().getValue(), ex::toString);
        assertFalse(ex.error().retryable());
        assertEquals(operation, ex.error().operation());
        assertEquals(client.providerId(), ex.diagnostics().provider());
        assertEquals(operation, ex.diagnostics().operation());
        assertEquals(OperationOutcome.FAILURE, ex.diagnostics().outcome());
        assertNotNull(ex.diagnostics().duration());
        assertTrue(elapsed.compareTo(budget.minusMillis(15)) >= 0, "premature timeout: " + elapsed);
        long tolerance = budget.toMillis() == 25 ? 175 : 350;
        assertTrue(elapsed.compareTo(budget.plusMillis(tolerance)) < 0, "late timeout: " + elapsed);
        return ex;
    }
}
