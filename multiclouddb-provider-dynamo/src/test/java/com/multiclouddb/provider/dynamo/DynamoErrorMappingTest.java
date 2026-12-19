// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.dynamo;

import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbClientConfig;
import com.multiclouddb.api.MulticloudDbClientFactory;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.OperationNames;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.ResourceAddress;
import com.multiclouddb.api.StatusCodeDomain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.AbortedException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteResponse;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.sts.model.StsException;

import javax.net.ssl.SSLHandshakeException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link DynamoErrorMapper} verifying AWS error codes and
 * HTTP status codes map to the correct portable error categories.
 */
class DynamoErrorMappingTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "items");
    private static final MulticloudDbKey KEY = MulticloudDbKey.of("key");

    @ParameterizedTest
    @ValueSource(strings = {"ExpiredTokenException", "MissingAuthenticationTokenException",
            "IncompleteSignatureException", "InvalidSignatureException"})
    void authenticationCodeTakesPrecedenceOverBadRequest(String code) {
        var nativeError = DynamoDbException.builder().statusCode(400).requestId("request-id")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
        var failure = DynamoErrorMapper.map(nativeError, OperationNames.READ);
        assertEquals(MulticloudDbErrorCategory.AUTHENTICATION_FAILED, failure.error().category());
        assertFalse(failure.error().retryable());
        assertEquals(400, failure.error().statusCode());
        assertEquals(code, failure.error().providerDetails().get("errorCode"));
        assertEquals("request-id", failure.diagnostics().requestId());
        assertSame(nativeError, failure.getCause());
    }

    static Stream<Arguments> clientFailures() {
        var timeout = new SocketTimeoutException("timed out");
        var reset = new SocketException("connection reset");
        return Stream.of(
                Arguments.of(SdkClientException.create("transport", new IOException(reset)),
                        MulticloudDbErrorCategory.TRANSIENT_FAILURE, true),
                Arguments.of(SdkClientException.create("transport", timeout),
                        MulticloudDbErrorCategory.TRANSIENT_FAILURE, true),
                Arguments.of(SdkClientException.create("unrelated I/O", new IOException()),
                        MulticloudDbErrorCategory.PROVIDER_ERROR, false),
                Arguments.of(SdkClientException.create("TLS", new SSLHandshakeException("handshake").initCause(reset)),
                        MulticloudDbErrorCategory.PROVIDER_ERROR, false),
                Arguments.of(AbortedException.create("interrupted", timeout),
                        MulticloudDbErrorCategory.PROVIDER_ERROR, false),
                Arguments.of(ApiCallTimeoutException.create("deadline expired", timeout),
                        MulticloudDbErrorCategory.TIMEOUT, false),
                Arguments.of(StsException.builder().message("unmarked service error").statusCode(403).build(),
                        MulticloudDbErrorCategory.PROVIDER_ERROR, false),
                Arguments.of(SdkClientException.create("Unable to load credentials"),
                        MulticloudDbErrorCategory.PROVIDER_ERROR, false));
    }

    @ParameterizedTest
    @MethodSource("clientFailures")
    void publicReadClassifiesClientFailureWithoutInventingHttpStatus(
            SdkException nativeError, MulticloudDbErrorCategory expectedCategory, boolean retryable) throws Exception {
        var sdk = mock(DynamoDbClient.class);
        when(sdk.getItem(any(GetItemRequest.class))).thenThrow(nativeError);
        var builder = mock(DynamoDbClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(sdk);
        try (var client = openClient(builder)) {
            var failure = readFailure(client);
            assertEquals(expectedCategory, failure.error().category());
            assertEquals(retryable, failure.error().retryable());
            assertNull(failure.error().statusCode());
            assertNull(failure.diagnostics().statusCodeDomain());
            assertSame(nativeError, failure.getCause());
        }
    }

    static Stream<Arguments> credentialRefreshFailures() {
        return Stream.of(
                Arguments.of(SdkClientException.create("opaque failure"), MulticloudDbErrorCategory.AUTHENTICATION_FAILED),
                Arguments.of(StsException.builder().message("opaque failure").statusCode(403).requestId("sts-request").build(),
                        MulticloudDbErrorCategory.AUTHENTICATION_FAILED),
                Arguments.of(new IllegalStateException("opaque failure"), MulticloudDbErrorCategory.AUTHENTICATION_FAILED),
                Arguments.of(new IllegalStateException("interrupted", new InterruptedException()),
                        MulticloudDbErrorCategory.PROVIDER_ERROR));
    }

    @ParameterizedTest
    @MethodSource("credentialRefreshFailures")
    void publicReadIdentifiesFailuresRefreshingPreviouslySelectedCredentials(
            RuntimeException nativeError, MulticloudDbErrorCategory expectedCategory) throws Exception {
        var source = mock(AwsCredentialsProvider.class, CALLS_REAL_METHODS);
        when(source.resolveCredentials()).thenReturn(AwsBasicCredentials.create("example", "example"))
                .thenThrow(nativeError);
        var defaults = mock(DefaultCredentialsProvider.class);
        var chainBuilder = mock(DefaultCredentialsProvider.Builder.class, RETURNS_SELF);
        when(chainBuilder.build()).thenReturn(defaults);
        var request = mock(ExecutableHttpRequest.class);
        when(request.call()).thenReturn(HttpExecuteResponse.builder()
                .response(SdkHttpResponse.builder().statusCode(200).build())
                .responseBody(AbortableInputStream.create(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8))))
                .build());
        var http = mock(SdkHttpClient.class);
        when(http.prepareRequest(any())).thenReturn(request);
        var builder = DynamoDbClient.builder().httpClient(http);
        try (var chain = AwsCredentialsProviderChain.of(source); var factory = mockStatic(DefaultCredentialsProvider.class)) {
            when(defaults.resolveCredentials()).thenAnswer(ignored -> chain.resolveCredentials());
            factory.when(DefaultCredentialsProvider::builder).thenReturn(chainBuilder);
            try (var client = openClient(builder)) {
                assertNull(client.read(ADDRESS, KEY).result());
                var failure = readFailure(client);
                assertEquals(expectedCategory, failure.error().category());
                assertFalse(failure.error().retryable());
                assertNull(failure.error().statusCode());
                assertNull(failure.diagnostics().statusCode());
                assertNull(failure.diagnostics().requestId());
                if (nativeError instanceof StsException sts) {
                    var serviceError = assertInstanceOf(StsException.class, failure.getCause());
                    assertEquals(sts.statusCode(), serviceError.statusCode());
                    assertEquals(sts.requestId(), serviceError.requestId());
                }
                Throwable cause = failure.getCause();
                while (cause != null && cause != nativeError) {
                    cause = cause.getCause();
                }
                assertSame(nativeError, cause);
            }
        }
        verify(http).prepareRequest(any());
        verify(defaults, atLeastOnce()).close();
    }

    private static MulticloudDbClient openClient(DynamoDbClientBuilder builder) {
        try (var clients = mockStatic(DynamoDbClient.class)) {
            clients.when(DynamoDbClient::builder).thenReturn(builder);
            return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder()
                    .provider(ProviderId.DYNAMO).connection(Map.of("region", "us-east-1")).build());
        }
    }

    private static MulticloudDbException readFailure(MulticloudDbClient client) {
        return assertThrows(MulticloudDbException.class, () -> client.read(ADDRESS, KEY));
    }

    @ParameterizedTest(name = "ErrorCode {0} -> {1}")
    @CsvSource({
            "ConditionalCheckFailedException, CONFLICT",
            "ResourceNotFoundException, NOT_FOUND",
            "ValidationException, INVALID_REQUEST",
            "AccessDeniedException, AUTHORIZATION_FAILED",
            "UnrecognizedClientException, AUTHENTICATION_FAILED",
            "ProvisionedThroughputExceededException, THROTTLED",
            "ThrottlingException, THROTTLED",
            "RequestLimitExceeded, THROTTLED",
            "ItemCollectionSizeLimitExceededException, PERMANENT_FAILURE"
    })
    @DisplayName("Error code maps to correct category")
    void errorCodeMapsCorrectly(String errorCode, String expectedCategory) {
        DynamoDbException ex = mockDynamoException(400, errorCode);
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.READ);

        assertEquals(MulticloudDbErrorCategory.fromString(expectedCategory), result.error().category());
        assertEquals("dynamo", result.error().provider().id());
        assertEquals(OperationNames.READ, result.error().operation());
    }

    @ParameterizedTest(name = "HTTP {0} (no error code) -> {1}")
    @CsvSource({
            "400, INVALID_REQUEST",
            "401, AUTHENTICATION_FAILED",
            "403, AUTHENTICATION_FAILED",
            "404, NOT_FOUND",
            "500, TRANSIENT_FAILURE",
            "502, TRANSIENT_FAILURE",
            "503, TRANSIENT_FAILURE",
            "418, PROVIDER_ERROR"
    })
    @DisplayName("Fallback to status code when no error code match")
    void statusCodeFallbackMapsCorrectly(int statusCode, String expectedCategory) {
        DynamoDbException ex = mockDynamoException(statusCode, "UnknownError");
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.QUERY);

        assertEquals(MulticloudDbErrorCategory.fromString(expectedCategory), result.error().category());
    }

    @Test
    @DisplayName("statusCode() field carries the HTTP status code")
    void statusCodeFieldSet() {
        DynamoDbException ex = mockDynamoException(400, "ValidationException");
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.UPSERT);

        assertEquals(400, result.error().statusCode());
        assertFalse(result.error().providerDetails().containsKey("statusCode"),
                "statusCode must not be duplicated in providerDetails");
    }

    @Test
    @DisplayName("Provider details include error code and request id")
    void providerDetailsIncluded() {
        DynamoDbException ex = mockDynamoException(400, "ValidationException");
        when(ex.requestId()).thenReturn("req-abc-123");

        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.UPSERT);

        assertEquals("ValidationException", result.error().providerDetails().get("errorCode"));
        assertEquals("req-abc-123", result.error().providerDetails().get("requestId"));
        assertEquals("req-abc-123", result.diagnostics().requestId());
        assertEquals(400, result.diagnostics().statusCode());
        assertEquals(StatusCodeDomain.HTTP, result.diagnostics().statusCodeDomain());
        assertNull(result.diagnostics().consumption());
    }

    @Test
    void diagnosticsUseNativeHeaderWhenExceptionRequestIdIsUnknown() {
        DynamoDbException ex = mockDynamoException(503, "InternalServerError");
        when(ex.requestId()).thenReturn("UNKNOWN");
        when(ex.awsErrorDetails().sdkHttpResponse()).thenReturn(SdkHttpResponse.builder().statusCode(503)
                .putHeader(DynamoConstants.HEADER_REQUEST_ID, "header-error-id").build());
        var result = DynamoErrorMapper.map(ex, OperationNames.QUERY);
        assertEquals("header-error-id", result.diagnostics().requestId());
        assertSame(ex, result.getCause());
    }

    @Test
    @DisplayName("Throttling exception is retryable")
    void throttlingIsRetryable() {
        DynamoDbException ex = mockDynamoException(400, "ThrottlingException");
        when(ex.isThrottlingException()).thenReturn(true);

        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.READ);
        assertTrue(result.error().retryable());
    }

    @Test
    @DisplayName("Server errors are retryable")
    void serverErrorsRetryable() {
        DynamoDbException ex = mockDynamoException(500, "InternalServerError");
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.READ);
        assertTrue(result.error().retryable());
    }

    @Test
    @DisplayName("Client errors are not retryable")
    void clientErrorsNotRetryable() {
        DynamoDbException ex = mockDynamoException(400, "ValidationException");
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.UPSERT);
        assertFalse(result.error().retryable());
    }

    @Test
    @DisplayName("Original exception is preserved as cause")
    void originalExceptionPreserved() {
        DynamoDbException ex = mockDynamoException(500, "InternalServerError");
        MulticloudDbException result = DynamoErrorMapper.map(ex, OperationNames.DELETE);
        assertSame(ex, result.getCause());
    }

    private DynamoDbException mockDynamoException(int statusCode, String errorCode) {
        DynamoDbException ex = mock(DynamoDbException.class);
        when(ex.statusCode()).thenReturn(statusCode);
        when(ex.getMessage()).thenReturn("Mock DynamoDB error: " + errorCode);
        when(ex.requestId()).thenReturn(null);
        when(ex.isThrottlingException()).thenReturn(false);

        AwsErrorDetails details = mock(AwsErrorDetails.class);
        when(details.errorCode()).thenReturn(errorCode);
        when(details.serviceName()).thenReturn("DynamoDb");
        when(ex.awsErrorDetails()).thenReturn(details);

        return ex;
    }
}
