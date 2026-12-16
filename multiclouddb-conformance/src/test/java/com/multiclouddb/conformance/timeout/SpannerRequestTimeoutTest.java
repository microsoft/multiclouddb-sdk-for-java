// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.google.api.gax.rpc.ApiCallContext;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.OAuth2Credentials;
import com.google.cloud.spanner.ErrorCode;
import com.google.cloud.spanner.SpannerException;
import com.google.cloud.spanner.SpannerOptions;
import com.google.protobuf.ByteString;
import com.google.protobuf.Empty;
import com.google.protobuf.Timestamp;
import com.google.protobuf.Value;
import com.google.spanner.v1.*;
import com.multiclouddb.api.*;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.multiclouddb.conformance.timeout.RequestTimeoutContract.*;
import static org.junit.jupiter.api.Assertions.*;

class SpannerRequestTimeoutTest {
    private static final Duration RPC_TIMEOUT = Duration.ofMillis(300);
    private static final String TEST_TOKEN = "loopback-test-only";
    private static final Metadata.Key<String> CALLER_HEADER =
            Metadata.Key.of("x-test-caller", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final Map<String, Boolean> receivedCallerSettings = new ConcurrentHashMap<>();
    private final AtomicInteger sessionIds = new AtomicInteger();
    private final ScheduledExecutorService replies = Executors.newSingleThreadScheduledExecutor();
    private volatile long rpcTimeoutMillis;
    private volatile boolean delayCompletion;
    private volatile boolean sentPartialRow;
    private Server server;

    @BeforeEach
    void start() throws Exception {
        server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                .intercept(new ServerInterceptor() {
                    @Override public <Q, R> ServerCall.Listener<Q> interceptCall(
                            ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
                        String method = call.getMethodDescriptor().getBareMethodName();
                        receivedCallerSettings.put(method, method.equals(headers.get(CALLER_HEADER))
                                && ("Bearer " + TEST_TOKEN).equals(headers.get(AUTHORIZATION)));
                        return next.startCall(call, headers);
                    }
                })
                .addService(new SpannerGrpc.SpannerImplBase() {
                    @Override public void batchCreateSessions(BatchCreateSessionsRequest req, StreamObserver<BatchCreateSessionsResponse> out) {
                        var result = BatchCreateSessionsResponse.newBuilder();
                        for (int i = 0; i < req.getSessionCount(); i++) result.addSession(session(req.getDatabase()));
                        finish(out, result.build());
                    }
                    @Override public void createSession(CreateSessionRequest req, StreamObserver<Session> out) {
                        finish(out, session(req.getDatabase()));
                    }
                    @Override public void deleteSession(DeleteSessionRequest req, StreamObserver<Empty> out) {
                        finish(out, Empty.getDefaultInstance());
                    }
                    @Override public void beginTransaction(BeginTransactionRequest req, StreamObserver<Transaction> out) {
                        finish(out, Transaction.newBuilder().setId(ByteString.copyFromUtf8("tx")).build());
                    }
                    @Override public void executeStreamingSql(ExecuteSqlRequest req, StreamObserver<PartialResultSet> out) {
                        recordTimeout();
                        var row = StructType.newBuilder().addFields(StructType.Field.newBuilder().setName("name")
                                .setType(Type.newBuilder().setCode(TypeCode.STRING)));
                        out.onNext(PartialResultSet.newBuilder().setMetadata(ResultSetMetadata.newBuilder().setRowType(row))
                                .addValues(Value.newBuilder().setStringValue("value"))
                                .setResumeToken(ByteString.copyFromUtf8("after-first-row")).build());
                        sentPartialRow = true;
                        completeDataRpc(out::onCompleted);
                    }
                    @Override public void commit(CommitRequest req, StreamObserver<CommitResponse> out) {
                        recordTimeout();
                        completeDataRpc(() -> finish(out, CommitResponse.newBuilder()
                                .setCommitTimestamp(Timestamp.getDefaultInstance()).build()));
                    }
                }).build().start();
    }

    private void recordTimeout() {
        var deadline = Context.current().getDeadline();
        rpcTimeoutMillis = deadline == null ? Long.MAX_VALUE : deadline.timeRemaining(TimeUnit.MILLISECONDS);
    }

    private void completeDataRpc(Runnable success) {
        if (!delayCompletion) {
            success.run();
            return;
        }
        Context rpc = Context.current();
        replies.schedule(() -> {
            if (!rpc.isCancelled()) success.run();
        }, 1200, TimeUnit.MILLISECONDS);
    }

    private Session session(String db) {
        return Session.newBuilder().setName(db + "/sessions/" + sessionIds.incrementAndGet()).build();
    }

    private static <T> void finish(StreamObserver<T> out, T result) {
        out.onNext(result);
        out.onCompleted();
    }

    @Test
    void passesTheSelectedTimeoutToQueryAndCommitRpcs() throws Exception {
        var override = Duration.ofSeconds(2);
        Context caller = Context.current();
        try (var client = open(LONG)) {
            client.read(ADDRESS, KEY);
            assertRpcTimeout(LONG.timeout());
            client.create(ADDRESS, KEY, DOC, OperationOptions.withTimeout(override));
            assertRpcTimeout(override);
            client.upsert(ADDRESS, KEY, DOC);
            assertRpcTimeout(LONG.timeout());
            client.delete(ADDRESS, KEY, OperationOptions.withTimeout(override));
            assertRpcTimeout(override);
            client.query(ADDRESS, PAGE);
            assertRpcTimeout(LONG.timeout());
            assertSame(caller, Context.current());
        }
    }

    @Test
    void nativeReadTimeoutAndMetadataCanBeOverriddenIndependently() throws Exception {
        var defaults = OperationOptions.builder().timeout(LONG.timeout()).includeMetadata(true).build();
        var override = Duration.ofSeconds(2);
        try (var client = open(defaults)) {
            assertNotNull(client.read(ADDRESS, KEY, OperationOptions.withTimeout(override)).result().metadata());
            assertRpcTimeout(override);

            var noMetadata = OperationOptions.builder().includeMetadata(false).build();
            assertNull(client.read(ADDRESS, KEY, noMetadata).result().metadata());
            assertRpcTimeout(defaults.timeout());

            assertNotNull(client.read(ADDRESS, KEY).result().metadata());
            assertRpcTimeout(defaults.timeout());
        }
    }

    @Test
    void timedRpcsPreserveCallerCredentialsAndHeaders() throws Exception {
        var credentials = OAuth2Credentials.create(new AccessToken(TEST_TOKEN, null));
        var overrides = new SpannerOptions.CallContextConfigurator() {
            @Override public <Q, R> ApiCallContext configure(ApiCallContext base, Q request, MethodDescriptor<Q, R> method) {
                return base.withCredentials(credentials)
                        .withExtraHeaders(Map.of(CALLER_HEADER.name(), List.of(method.getBareMethodName())))
                        .withTimeout(org.threeten.bp.Duration.ofSeconds(3))
                        .withStreamWaitTimeout(org.threeten.bp.Duration.ofMillis(150));
            }
        };
        Context caller = Context.current().withValue(SpannerOptions.CALL_CONTEXT_CONFIGURATOR_KEY, overrides);
        Context previous = caller.attach();
        try (var client = open(LONG)) {
            delayCompletion = true; // Longer than the caller's stream wait, shorter than the client timeout.
            client.query(ADDRESS, PAGE);
            assertEquals(Boolean.TRUE, receivedCallerSettings.get("ExecuteStreamingSql"), "query credentials and header");
            assertRpcTimeout(LONG.timeout());

            delayCompletion = false;
            var override = Duration.ofSeconds(2);
            client.create(ADDRESS, KEY, DOC, OperationOptions.withTimeout(override));
            assertEquals(Boolean.TRUE, receivedCallerSettings.get("BeginTransaction"), "untargeted RPC credentials and header");
            assertEquals(Boolean.TRUE, receivedCallerSettings.get("Commit"), "commit credentials and header");
            assertRpcTimeout(override);
            assertSame(caller, Context.current());
        } finally {
            caller.detach(previous);
        }
    }

    @Test
    void unsetPreservesTheExistingNativeQueryTimeout() throws Exception {
        var nativeOptions = SpannerOptions.SpannerCallContextTimeoutConfigurator.create()
                .withExecuteQueryTimeout(org.threeten.bp.Duration.ofSeconds(15));
        Context context = Context.current().withValue(SpannerOptions.CALL_CONTEXT_CONFIGURATOR_KEY, nativeOptions);
        Context previous = context.attach();
        try (var client = open(OperationOptions.defaults())) {
            client.query(ADDRESS, PAGE, LONG);
            assertRpcTimeout(LONG.timeout());
            client.query(ADDRESS, PAGE);
            assertRpcTimeout(Duration.ofSeconds(15));
        } finally {
            context.detach(previous);
        }
    }

    @Test
    @Timeout(20)
    void configuredQueryTimeoutFailsDuringStreamIteration() throws Exception {
        try (var client = open(OperationOptions.withTimeout(RPC_TIMEOUT))) {
            client.query(ADDRESS, FILTERED_PAGE, LONG);
            sentPartialRow = false;
            assertNativeExpiry("query", () -> client.query(ADDRESS, FILTERED_PAGE));
            assertTrue(sentPartialRow, "the server sent a row before withholding stream completion");
            assertEquals(List.of(DOC), client.query(ADDRESS, FILTERED_PAGE, LONG).result().items());
        }
    }

    @Test
    @Timeout(20)
    void commitHonorsPerCallOverrideAndRestoresCallerContextOnFailure() throws Exception {
        try (var client = open(LONG)) {
            client.create(ADDRESS, KEY, DOC);
            assertNativeExpiry("create", () -> client.create(ADDRESS, KEY, DOC, OperationOptions.withTimeout(RPC_TIMEOUT)));
            client.create(ADDRESS, KEY, DOC);
            assertRpcTimeout(LONG.timeout());
        }
    }

    private void assertNativeExpiry(String operation, Executable request) {
        Context caller = Context.current().withValue(SpannerOptions.CALL_CONTEXT_CONFIGURATOR_KEY,
                SpannerOptions.SpannerCallContextTimeoutConfigurator.create());
        Context previous = caller.attach();
        try {
            rpcTimeoutMillis = 0;
            delayCompletion = true;
            var failure = assertThrows(MulticloudDbException.class, request);
            assertSame(caller, Context.current(), "the native timeout scope must also detach on failure");
            assertTrue(rpcTimeoutMillis > 0 && rpcTimeoutMillis <= RPC_TIMEOUT.toMillis() + 10,
                    "the delayed RPC received " + rpcTimeoutMillis + " ms");
            assertEquals(MulticloudDbErrorCategory.TIMEOUT, failure.error().category());
            assertFalse(failure.error().retryable());
            var cause = assertInstanceOf(SpannerException.class, failure.getCause());
            assertEquals(ErrorCode.DEADLINE_EXCEEDED, cause.getErrorCode());
            var diagnostics = failure.diagnostics();
            assertEquals(OperationOutcome.FAILURE, diagnostics.outcome());
            assertEquals(ProviderId.SPANNER, diagnostics.provider());
            assertEquals(operation, diagnostics.operation());
            assertEquals(StatusCodeDomain.GRPC, diagnostics.statusCodeDomain());
            assertEquals(4, diagnostics.statusCode());
        } finally {
            caller.detach(previous);
        }
    }

    private MulticloudDbClient open(OperationOptions defaults) {
        return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection("projectId", "test").connection("instanceId", "instance").connection("databaseId", "db")
                .connection("emulatorHost", "127.0.0.1:" + server.getPort()).defaultOptions(defaults).build());
    }

    private void assertRpcTimeout(Duration selected) {
        // The gRPC wire deadline has already spent some time in transit.
        assertTrue(rpcTimeoutMillis > selected.toMillis() / 2 && rpcTimeoutMillis <= selected.toMillis() + 10,
                "wire timeout " + rpcTimeoutMillis + " ms for " + selected);
        rpcTimeoutMillis = 0;
    }

    @AfterEach
    void stop() throws Exception {
        try {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        } finally {
            replies.shutdownNow();
        }
    }
}
