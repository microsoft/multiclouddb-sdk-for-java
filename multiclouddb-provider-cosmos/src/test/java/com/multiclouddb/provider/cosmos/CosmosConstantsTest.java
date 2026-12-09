// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.cosmos;

import com.azure.cosmos.ConsistencyLevel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link CosmosConstants}.
 * <p>
 * Verifies that every constant has the expected value so a future refactor
 * cannot silently change a key or default that providers, properties files,
 * and diagnostic log lines depend on.
 */
class CosmosConstantsTest {

    // ── Config keys ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("CONFIG_ENDPOINT key value")
    void configEndpointKey() {
        assertEquals("endpoint", CosmosConstants.CONFIG_ENDPOINT);
    }

    @Test
    @DisplayName("CONFIG_KEY key value")
    void configKeyKey() {
        assertEquals("key", CosmosConstants.CONFIG_KEY);
    }

    @Test
    @DisplayName("CONFIG_TENANT_ID key value")
    void configTenantIdKey() {
        assertEquals("tenantId", CosmosConstants.CONFIG_TENANT_ID);
    }

    @ParameterizedTest
    @CsvSource({
            "REMOVED_CONNECTION_MODE_CONFIG, connectionMode",
            "REMOVED_GATEWAY_HTTP2_CONFIG, gatewayHttp2Enabled",
            "REMOVED_GATEWAY_V2_CONFIG, gatewayV2Enable",
            "REMOVED_THIN_CLIENT_CONFIG, thinClientEnabled"
    })
    @DisplayName("Rejected legacy keys retain their values and package-private visibility")
    void removedConfigKeysRemainPackagePrivate(String fieldName, String expectedValue)
            throws ReflectiveOperationException {
        Field field = CosmosConstants.class.getDeclaredField(fieldName);
        assertEquals(expectedValue, field.get(null));
        assertEquals(0, field.getModifiers() & (Modifier.PUBLIC | Modifier.PROTECTED | Modifier.PRIVATE));
    }

    // ── Consistency ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("CONFIG_CONSISTENCY_LEVEL key value")
    void configConsistencyLevelKey() {
        assertEquals("consistencyLevel", CosmosConstants.CONFIG_CONSISTENCY_LEVEL);
    }

    @Test
    @DisplayName("parseConsistencyLevel: EVENTUAL (lower-case)")
    void parseConsistencyLevelEventualLowerCase() {
        assertEquals(ConsistencyLevel.EVENTUAL, CosmosConstants.parseConsistencyLevel("eventual"));
    }

    @Test
    @DisplayName("parseConsistencyLevel: STRONG (mixed-case)")
    void parseConsistencyLevelStrongMixedCase() {
        assertEquals(ConsistencyLevel.STRONG, CosmosConstants.parseConsistencyLevel("Strong"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SESSION", "BOUNDED_STALENESS", "CONSISTENT_PREFIX",
            " session ", " bounded_staleness ", " consistent_prefix "
    })
    @DisplayName("Removed Cosmos-specific overrides fail with migration guidance")
    void parseRemovedConsistencyLevelThrows(String value) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> CosmosConstants.parseConsistencyLevel(value));
        assertTrue(ex.getMessage().contains(value.strip()));
        assertTrue(ex.getMessage().contains("no longer supported"));
        assertTrue(ex.getMessage().contains("inherit the account default (which may differ)"));
        assertTrue(ex.getMessage().contains("STRONG or EVENTUAL"));
    }

    @Test
    @DisplayName("parseConsistencyLevel: leading/trailing whitespace is stripped")
    void parseConsistencyLevelStripsWhitespace() {
        assertEquals(ConsistencyLevel.STRONG, CosmosConstants.parseConsistencyLevel("  STRONG  "));
    }

    @Test
    @DisplayName("parseConsistencyLevel: unknown value throws IllegalArgumentException with helpful message")
    void parseConsistencyLevelUnknownThrows() {
        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> CosmosConstants.parseConsistencyLevel("LINEARIZABLE"));
        assertTrue(ex.getMessage().contains("LINEARIZABLE"),
                "Error message should include the bad value");
        assertTrue(ex.getMessage().toLowerCase().contains("valid"),
                "Error message should mention valid values");
    }

    @Test
    @DisplayName("parseConsistencyLevel: blank string throws IllegalArgumentException with <blank> placeholder")
    void parseConsistencyLevelBlankThrows() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> CosmosConstants.parseConsistencyLevel("   "));
        assertTrue(ex.getMessage().contains("<blank>"),
                "Blank error message should use '<blank>' placeholder; got: " + ex.getMessage());
    }

    @Test
    @DisplayName("parseConsistencyLevel: null throws IllegalArgumentException with message that does not say 'null'")
    void parseConsistencyLevelNullThrows() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> CosmosConstants.parseConsistencyLevel(null));
        assertFalse(ex.getMessage().contains("'null'"),
                "Null error message should not interpolate null as a string; got: " + ex.getMessage());
        assertTrue(ex.getMessage().toLowerCase().contains("must not be null"),
                "Null error message should say 'must not be null'; got: " + ex.getMessage());
    }

    @Test
    @DisplayName("VALID_CONSISTENCY_VALUES_SUFFIX contains all switch arms (sync enforcement)")
    void validValuesSuffixContainsAllSwitchValues() {
        List.of("STRONG", "EVENTUAL")
                .forEach(v -> assertTrue(
                        CosmosConstants.VALID_CONSISTENCY_VALUES_SUFFIX.contains(v),
                        "VALID_CONSISTENCY_VALUES_SUFFIX should mention " + v
                                + "; got: " + CosmosConstants.VALID_CONSISTENCY_VALUES_SUFFIX));
    }

    // ── Document field names ──────────────────────────────────────────────────

    @Test
    @DisplayName("FIELD_ID value")
    void fieldIdValue() {
        assertEquals("id", CosmosConstants.FIELD_ID);
    }

    @Test
    @DisplayName("FIELD_PARTITION_KEY value")
    void fieldPartitionKeyValue() {
        assertEquals("partitionKey", CosmosConstants.FIELD_PARTITION_KEY);
    }

    @Test
    @DisplayName("PARTITION_KEY_PATH is /partitionKey")
    void partitionKeyPath() {
        assertEquals("/" + CosmosConstants.FIELD_PARTITION_KEY, CosmosConstants.PARTITION_KEY_PATH);
    }

    // ── Paging ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("PAGE_SIZE_DEFAULT is 100")
    void pageSizeDefault() {
        assertEquals(100, CosmosConstants.PAGE_SIZE_DEFAULT);
    }

    // ── Query ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("QUERY_SELECT_ALL is SELECT * FROM c")
    void querySelectAll() {
        assertEquals("SELECT * FROM c", CosmosConstants.QUERY_SELECT_ALL);
    }

    @Test
    @DisplayName("QUERY_PARAM_PREFIX is @")
    void queryParamPrefix() {
        assertEquals("@", CosmosConstants.QUERY_PARAM_PREFIX);
    }

    // ── Error messages ────────────────────────────────────────────────────────

    @Test
    @DisplayName("ERR_ENDPOINT_REQUIRED is non-blank and mentions endpoint")
    void errEndpointRequiredNonBlank() {
        assertNotNull(CosmosConstants.ERR_ENDPOINT_REQUIRED);
        assertTrue(CosmosConstants.ERR_ENDPOINT_REQUIRED.toLowerCase().contains("endpoint"),
                "Error message should mention 'endpoint' so callers understand what is missing");
    }

    // ── Diagnostic thresholds ─────────────────────────────────────────────────

    @Test
    @DisplayName("DIAG_THRESHOLD_POINT_MS is 100 ms")
    void diagThresholdPointMs() {
        assertEquals(100L, CosmosConstants.DIAG_THRESHOLD_POINT_MS);
    }

    @Test
    @DisplayName("DIAG_THRESHOLD_QUERY_MS is 500 ms")
    void diagThresholdQueryMs() {
        assertEquals(500L, CosmosConstants.DIAG_THRESHOLD_QUERY_MS);
    }

    @Test
    @DisplayName("DIAG_THRESHOLD_QUERY_ERROR_MS is 1000 ms")
    void diagThresholdQueryErrorMs() {
        assertEquals(1000L, CosmosConstants.DIAG_THRESHOLD_QUERY_ERROR_MS);
    }

    @Test
    @DisplayName("DIAG_THRESHOLD_POINT_RU is 30.0")
    void diagThresholdPointRu() {
        assertEquals(30.0, CosmosConstants.DIAG_THRESHOLD_POINT_RU);
    }

    @Test
    @DisplayName("DIAG_THRESHOLD_QUERY_RU is 100.0")
    void diagThresholdQueryRu() {
        assertEquals(100.0, CosmosConstants.DIAG_THRESHOLD_QUERY_RU);
    }
}
