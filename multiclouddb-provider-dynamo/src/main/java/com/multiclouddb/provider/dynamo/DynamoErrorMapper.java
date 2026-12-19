// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.dynamo;

import com.multiclouddb.api.MulticloudDbError;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.ProviderId;
import software.amazon.awssdk.core.exception.AbortedException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.NonRetryableException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;

import javax.net.ssl.SSLHandshakeException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Maps DynamoDB exceptions to portable {@link MulticloudDbException} instances.
 */
public final class DynamoErrorMapper {

    private DynamoErrorMapper() {
    }

    static MulticloudDbException map(SdkException e, String operation) {
        if (e instanceof DynamoDbException serviceError) {
            return map(serviceError, operation);
        }
        MulticloudDbErrorCategory category = clientErrorCategory(e);
        return new MulticloudDbException(new MulticloudDbError(category, e.getMessage(),
                ProviderId.DYNAMO, operation, category.equals(MulticloudDbErrorCategory.TRANSIENT_FAILURE),
                Map.of("exceptionType", e.getClass().getName())), e);
    }

    private static MulticloudDbErrorCategory clientErrorCategory(SdkException e) {
        boolean socketFailure = false;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = e; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof DynamoDefaultCredentialsProvider.ResolutionFailure) {
                return MulticloudDbErrorCategory.AUTHENTICATION_FAILED;
            }
            if (cause instanceof ApiCallTimeoutException) {
                return MulticloudDbErrorCategory.TIMEOUT;
            }
            if (cause instanceof SSLHandshakeException || cause instanceof InterruptedException
                    || cause instanceof AbortedException || cause instanceof NonRetryableException) {
                return MulticloudDbErrorCategory.PROVIDER_ERROR;
            }
            if (cause instanceof SocketTimeoutException || cause instanceof SocketException) {
                socketFailure = true;
            }
        }
        return socketFailure ? MulticloudDbErrorCategory.TRANSIENT_FAILURE : MulticloudDbErrorCategory.PROVIDER_ERROR;
    }

    public static MulticloudDbException map(DynamoDbException e, String operation) {
        int httpStatus = e.statusCode();
        var awsDetails = e.awsErrorDetails();
        String errorCode = awsDetails == null ? null : awsDetails.errorCode();
        Map<String, String> details = new LinkedHashMap<>();
        if (errorCode != null) {
            details.put("errorCode", errorCode);
        }
        if (awsDetails != null && awsDetails.serviceName() != null) {
            details.put("serviceName", awsDetails.serviceName());
        }
        if (e.requestId() != null) {
            details.put("requestId", e.requestId());
        }

        MulticloudDbError error = new MulticloudDbError(
                mapCategory(errorCode == null ? "" : errorCode, httpStatus),
                e.getMessage(),
                ProviderId.DYNAMO,
                operation,
                isRetryable(e),
                httpStatus,
                details);
        return new MulticloudDbException(error, e)
                .withDiagnostics(DynamoDiagnosticsMapper.from(e, operation));
    }

    private static MulticloudDbErrorCategory mapCategory(String errorCode, int statusCode) {
        // Map by error code first for precision
        return switch (errorCode) {
            // ConditionalCheckFailedException has two semantics depending on which operation raised it:
            //   CREATE  → attribute_not_exists() guard failed → item already exists → HTTP 409 equivalent → CONFLICT
            //   UPDATE  → condition expression on an existing item failed → HTTP 412 equivalent → CONFLICT
            // Both map to CONFLICT today because the portable API does not expose ETag-based conditional
            // updates; if/when that is added, the UPDATE path should return a dedicated PRECONDITION_FAILED
            // category. The operation parameter is preserved here to make that split straightforward.
            case "ConditionalCheckFailedException" -> MulticloudDbErrorCategory.CONFLICT;
            case "ResourceNotFoundException" -> MulticloudDbErrorCategory.NOT_FOUND;
            case "ValidationException" -> MulticloudDbErrorCategory.INVALID_REQUEST;
            case "AccessDeniedException" -> MulticloudDbErrorCategory.AUTHORIZATION_FAILED;
            case "UnrecognizedClientException", "ExpiredTokenException", "MissingAuthenticationTokenException",
                    "IncompleteSignatureException", "InvalidSignatureException" ->
                MulticloudDbErrorCategory.AUTHENTICATION_FAILED;
            case "ProvisionedThroughputExceededException",
                    "ThrottlingException",
                    "RequestLimitExceeded" ->
                MulticloudDbErrorCategory.THROTTLED;
            case "ItemCollectionSizeLimitExceededException" -> MulticloudDbErrorCategory.PERMANENT_FAILURE;
            default -> switch (statusCode) {
                case 400 -> MulticloudDbErrorCategory.INVALID_REQUEST;
                case 401, 403 -> MulticloudDbErrorCategory.AUTHENTICATION_FAILED;
                case 404 -> MulticloudDbErrorCategory.NOT_FOUND;
                case 500, 502, 503 -> MulticloudDbErrorCategory.TRANSIENT_FAILURE;
                default -> MulticloudDbErrorCategory.PROVIDER_ERROR;
            };
        };
    }

    private static boolean isRetryable(DynamoDbException e) {
        if (e.isThrottlingException()) {
            return true;
        }
        int statusCode = e.statusCode();
        return statusCode >= 500 && statusCode < 600;
    }
}
