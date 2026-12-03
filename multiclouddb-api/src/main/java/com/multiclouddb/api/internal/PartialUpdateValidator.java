// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api.internal;

import com.multiclouddb.api.MulticloudDbError;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.OperationNames;
import com.multiclouddb.api.OperationOptions;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Validates update-specific rules without serializing or copying document values. */
final class PartialUpdateValidator {
    private static final int MAX_FIELDS = 10;
    private static final int MAX_FIELD_NAME_BYTES = 50_000;
    private static final Set<String> RESERVED_NAMES =
            Set.of("id", "partitionkey", "sortkey", "ttl", "ttlexpiry", "data");

    private PartialUpdateValidator() {
    }

    /** Called after the common neutral-value validator and before capability lookup. */
    static void validate(Map<String, Object> fields, OperationOptions options) {
        int count = fields.size();
        if (count == 0 || count > MAX_FIELDS) {
            throw invalid("Partial update requires between 1 and 10 top-level fields.",
                    Map.of("reason", "partial_update_field_count_limit",
                            "actualFields", String.valueOf(count),
                            "maximumFields", String.valueOf(MAX_FIELDS)));
        }
        for (String name : fields.keySet()) {
            if (name.isBlank() || name.startsWith("_")
                    || RESERVED_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                throw invalid("Partial update field names must be non-blank and must not be "
                        + "identity, TTL, data, or underscore-prefixed system names.",
                        Map.of("reason", "partial_update_field_name"));
            }
            int bytes = name.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_FIELD_NAME_BYTES) {
                throw invalid("Partial update field name exceeds 50000 UTF-8 bytes.",
                        Map.of("reason", "partial_update_field_name_size_limit",
                                "actualFieldNameBytes", String.valueOf(bytes),
                                "maximumFieldNameBytes", String.valueOf(MAX_FIELD_NAME_BYTES)));
            }
        }
        if (options != null && options.ttlSeconds() != null) {
            throw invalid("ttlSeconds is supported only by create() and upsert(), not update().",
                    Map.of("reason", "partial_update_ttl_option"));
        }
    }

    private static MulticloudDbException invalid(String message, Map<String, String> details) {
        return new MulticloudDbException(new MulticloudDbError(
                MulticloudDbErrorCategory.INVALID_REQUEST, message, null,
                OperationNames.UPDATE, false, details));
    }
}
