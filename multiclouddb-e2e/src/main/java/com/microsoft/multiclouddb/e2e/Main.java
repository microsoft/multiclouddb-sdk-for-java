// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.microsoft.multiclouddb.e2e;

import com.multiclouddb.api.Capability;
import com.multiclouddb.api.DocumentResult;
import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationDiagnostics;
import com.multiclouddb.api.OperationOutcome;
import com.multiclouddb.api.OperationResponse;
import com.multiclouddb.api.QueryPage;
import com.multiclouddb.api.QueryRequest;
import com.multiclouddb.api.ResourceAddress;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end portability test for the Multicloud DB SDK.
 *
 * <p>Runs the same CRUD + query calls against whichever provider is configured
 * in the active properties file. Switch providers without changing any code:
 * <pre>
 *   mvn -pl multiclouddb-e2e process-resources exec:java                                          # Cosmos DB (default)
 *   mvn -pl multiclouddb-e2e process-resources exec:java -Dmulticlouddb.config=dynamo.properties
 *   mvn -pl multiclouddb-e2e process-resources exec:java -Dmulticlouddb.config=spanner.properties
 * </pre>
 *
 * <p>Copy and fill in the appropriate {@code *.properties} file under
 * {@code src/main/resources/} before running. See the README for details.
 */
public class Main {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(Main.class);
    private final MulticloudDbClient client;
    private final ResourceAddress address;

    Main(MulticloudDbClient client, ResourceAddress address) {
        this.client  = client;
        this.address = address;
    }

    public static void main(String[] args) throws Exception {

        // ── Load config ───────────────────────────────────────────────────
        ConfigLoader.AppConfig cfg = ConfigLoader.load("cosmos.properties");
        String database   = cfg.get("multiclouddb.database",   "e2etest");
        String collection = cfg.get("multiclouddb.collection", "products");

        System.out.println();
        System.out.println("╔══════════════════════════════════════════════════════════════╗");
        System.out.println("║        Multicloud DB SDK — E2E Portability Test              ║");
        System.out.println("╚══════════════════════════════════════════════════════════════╝");
        System.out.printf(" Provider  : %s%n", cfg.sdk().provider().displayName());
        System.out.printf(" Database  : %s%n", database);
        System.out.printf(" Collection: %s%n", collection);
        System.out.println();

        try (MulticloudDbClient c = MulticloudDbClientFactory.create(cfg.sdk())) {
            new Main(c, new ResourceAddress(database, collection)).run(cfg);
        }
    }

    void run(ConfigLoader.AppConfig cfg) {

        // ── Provider capabilities ─────────────────────────────────────
        System.out.println("── Provider capabilities ──────────────────────────────────────");
        for (Capability cap : client.capabilities().all()) {
            String tick  = cap.supported() ? "✓" : "✗";
            String notes = cap.notes() != null ? "  (" + cap.notes() + ")" : "";
            System.out.printf("  %s  %-30s%s%n", tick, cap.name(), notes);
        }
        System.out.println();

        // ── Schema provisioning ───────────────────────────────────────
        System.out.println("── Schema provisioning ────────────────────────────────────────");
        checkResponse(client.ensureDatabase(address.database()), "ensureDatabase", OperationOutcome.SUCCESS);
        checkResponse(client.ensureContainer(address), "ensureContainer", OperationOutcome.SUCCESS);
        System.out.println("  Database and collection are ready.");
        System.out.println();

        // ── SDK warm-up ───────────────────────────────────────────────
        // Prime both the read-path and write-path metadata caches before the
        // timed test operations begin. A query alone only warms the read path;
        // the first real upsert would still incur a write-path metadata lookup
        // (~20–80ms) and fire cosmos.slow WARN logs.
        System.out.println("── SDK warm-up ────────────────────────────────────────────────");
        client.query(address, QueryRequest.builder().maxPageSize(1).build());
        MulticloudDbKey warmupKey = MulticloudDbKey.of("__warmup__", "__warmup__");
        client.upsert(address, warmupKey, Map.of("id", "__warmup__"));
        client.delete(address, warmupKey);
        System.out.println("  Read and write metadata cached.");
        System.out.println();

        // ── CREATE ────────────────────────────────────────────────────
        System.out.println("── CREATE ─────────────────────────────────────────────────────");
        upsert("prod-001", "Laptop Pro 15",    "electronics", 1299.99, true);
        upsert("prod-002", "Wireless Mouse",   "electronics",   29.99, true);
        upsert("prod-003", "Desk Lamp",        "furniture",     49.99, false);
        upsert("prod-004", "Notebook (paper)", "stationery",     4.99, true);
        upsert("prod-005", "USB-C Hub",        "electronics",   59.99, false);
        System.out.println();

        // ── READ ──────────────────────────────────────────────────────
        System.out.println("── READ ───────────────────────────────────────────────────────");
        DocumentResult readResult = read("prod-001");
        if (readResult == null) {
            throw new AssertionError("Expected document for prod-001 but got null");
        }
        System.out.println();

        updateProductAndAwaitVisibility(Duration.ofSeconds(5));

        // ── LIST (full scan, paged) ───────────────────────────────────
        System.out.println("── LIST (pageSize=3) ──────────────────────────────────────────");
        query(QueryRequest.builder()
                .maxPageSize(3)
                .build());
        System.out.println();

        // ── QUERY: filter by category ─────────────────────────────────
        System.out.println("── QUERY  category = 'electronics' ────────────────────────────");
        query(QueryRequest.builder()
                .expression("category = @cat")
                .parameters(Map.of("cat", "electronics"))
                .maxPageSize(50)
                .build());
        System.out.println();

        // ── QUERY: compound filter ────────────────────────────────────
        System.out.println("── QUERY  inStock = true AND price < 100 ──────────────────────");
        query(QueryRequest.builder()
                .expression("inStock = @inStock AND price < @maxPrice")
                .parameters(Map.of("inStock", true, "maxPrice", 100.00))
                .maxPageSize(50)
                .build());
        System.out.println();

        // ── DELETE ────────────────────────────────────────────────────
        System.out.println("── DELETE (prod-003) ──────────────────────────────────────────");
        delete("prod-003");
        awaitDeletion("prod-003", Duration.ofSeconds(10));
        System.out.println();

        // ── LIST (confirm deletion, expect 4 items) ───────────────────
        System.out.println("── LIST (after delete, expect 4 items) ───────────────────────");
        int remaining = query(QueryRequest.builder()
                .maxPageSize(10)
                .build());
        if (remaining != 4) {
            throw new AssertionError("Expected 4 items after deleting prod-003 but got " + remaining);
        }
        System.out.println();

        // ── CLEANUP ───────────────────────────────────────────────────
        System.out.println("── CLEANUP ────────────────────────────────────────────────────");
        for (String id : new String[]{"prod-001", "prod-002", "prod-004", "prod-005"}) {
            delete(id);
        }
        System.out.println();

        System.out.println("╔══════════════════════════════════════════════════════════════╗");
        System.out.printf ("║  ✓  E2E test completed successfully on %-20s  ║%n",
                cfg.sdk().provider().displayName());
        System.out.println("╚══════════════════════════════════════════════════════════════╝");
    }

    // ── CRUD helpers — each one prints the raw SDK call it makes ─────────

    private void upsert(String id, String name, String category,
                        double price, boolean inStock) {
        MulticloudDbKey key = MulticloudDbKey.of(id, id);
        Map<String, Object> doc = Map.of(
                "id", id, "name", name, "category", category,
                "price", price, "inStock", inStock);

        System.out.printf("  client.upsert(address, key(%s), doc)%n", id);
        checkResponse(client.upsert(address, key, doc), "upsert", OperationOutcome.SUCCESS);
        System.out.printf("    → upserted: %s | %s | $%.2f | inStock=%b%n",
                id, name, price, inStock);
    }

    private DocumentResult read(String id) {
        MulticloudDbKey key = MulticloudDbKey.of(id, id);

        System.out.printf("  client.read(address, key(%s))%n", id);
        var response = client.read(address, key);
        if (response == null) {
            throw new AssertionError("read must return a response even when the document is absent");
        }
        DocumentResult result = response.result();
        checkDiagnostics(response.diagnostics(), "read",
                result == null ? OperationOutcome.NOT_FOUND : OperationOutcome.SUCCESS);
        if (result != null) {
            Map<String, Object> document = result.document();
            System.out.printf("    → name=%s, price=%s%n",
                    document.get("name"), document.get("price"));
        } else {
            System.out.println("    → not found");
        }
        return result;
    }

    private void delete(String id) {
        MulticloudDbKey key = MulticloudDbKey.of(id, id);

        System.out.printf("  client.delete(address, key(%s))%n", id);
        checkResponse(client.delete(address, key), "delete", OperationOutcome.SUCCESS);
        System.out.println("    → deleted");
    }

    void updateProductAndAwaitVisibility(Duration timeout) {
        if (!client.capabilities().isSupported(Capability.PARTIAL_UPDATE)) {
            LOG.info("Skipping partial update: provider does not support {}", Capability.PARTIAL_UPDATE);
            return;
        }
        LOG.info("Partial update prod-005: mark in-stock and change price");
        checkResponse(client.update(address, MulticloudDbKey.of("prod-005", "prod-005"),
                Map.of("price", 54.99, "inStock", true)), "update", OperationOutcome.SUCCESS);
        long deadline = System.nanoTime() + timeout.toNanos();
        DocumentResult result;
        do {
            result = read("prod-005");
            if (result != null
                    && "USB-C Hub".equals(result.document().get("name"))
                    && "electronics".equals(result.document().get("category"))
                    && Boolean.TRUE.equals(result.document().get("inStock"))
                    && result.document().get("price") instanceof Number price
                    && Double.compare(price.doubleValue(), 54.99) == 0) {
                return;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(100), remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for partial update visibility", interrupted);
            }
        } while (deadline - System.nanoTime() > 0);
        throw new AssertionError("Partial update must change supplied fields and preserve omitted fields; "
                + "last read: " + result);
    }

    void awaitDeletion(String id, Duration timeout) {
        long start = System.nanoTime();
        long timeoutNanos = timeout.toNanos();
        do {
            if (read(id) == null) {
                return;
            }
            long remaining = timeoutNanos - (System.nanoTime() - start);
            if (remaining <= 0) {
                break;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(100), remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for deletion of " + id, e);
            }
        } while (System.nanoTime() - start < timeoutNanos);
        throw new AssertionError("Deleted " + id + " remained visible after " + timeout);
    }

    /** Executes a query (looping through all pages) and returns total items found. */
    private int query(QueryRequest request) {
        if (request.expression() != null) {
            System.out.printf("  client.query(address, expression=\"%s\", params=%s)%n",
                    request.expression(), request.parameters());
        } else {
            System.out.printf("  client.query(address, maxPageSize=%s)%n",
                    request.maxPageSize() != null ? request.maxPageSize() : "(default)");
        }

        QueryRequest currentRequest = request;
        int pageNumber = 1;
        int totalItems = 0;

        while (true) {
            var pageResponse = client.query(address, currentRequest);
            QueryPage page = pageResponse.result();
            checkDiagnostics(pageResponse.diagnostics(), "query", OperationOutcome.SUCCESS);
            if (pageResponse.diagnostics().itemCount() != page.items().size()) {
                throw new AssertionError("query diagnostics must describe this page's item count");
            }
            totalItems += page.items().size();

            System.out.printf("    → page %d: %d item(s) returned%s%n",
                    pageNumber,
                    page.items().size(),
                    page.continuationToken() != null ? "  [more pages available]" : "");
            for (var item : page.items()) {
                System.out.println("      • " + item);
            }

            if (page.continuationToken() == null) {
                break;
            }

            currentRequest = QueryRequest.builder()
                    .continuationToken(page.continuationToken())
                    .build();
            pageNumber++;
        }

        System.out.printf("    → total: %d item(s) across %d page(s)%n", totalItems, pageNumber);
        return totalItems;
    }

    private void checkResponse(OperationResponse<Void> response, String operation, OperationOutcome outcome) {
        if (response == null || response.result() != null) {
            throw new AssertionError(operation + " must return a non-null response with no body");
        }
        checkDiagnostics(response.diagnostics(), operation, outcome);
    }

    private void checkDiagnostics(OperationDiagnostics diagnostics, String operation, OperationOutcome outcome) {
        if (diagnostics == null || !client.providerId().equals(diagnostics.provider())
                || !operation.equals(diagnostics.operation()) || diagnostics.outcome() != outcome
                || diagnostics.startTime() == null || diagnostics.endTime() == null
                || diagnostics.duration() == null || diagnostics.duration().isNegative()) {
            throw new AssertionError(operation + " must provide completed common diagnostics");
        }
        if (diagnostics.statusCode() != null && diagnostics.statusCodeDomain() == null) {
            throw new AssertionError("Native status requires a status domain");
        }
        var consumption = diagnostics.consumption();
        if (consumption != null && (!Double.isFinite(consumption.amount()) || consumption.amount() < 0
                || consumption.unit() == null || consumption.coverage() == null)) {
            throw new AssertionError("Observed consumption requires a valid amount, unit and coverage");
        }
    }
}
