// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance.timeout;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.Empty;
import com.google.protobuf.Timestamp;
import com.google.protobuf.Value;
import com.google.rpc.RetryInfo;
import com.google.spanner.v1.*;
import com.multiclouddb.api.*;
import io.grpc.Context;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SpannerRequestTimeoutTest extends RequestTimeoutContract {
    private final ScheduledExecutorService replies = Executors.newSingleThreadScheduledExecutor();
    private final AtomicInteger sessionIds = new AtomicInteger();
    private final BlockingQueue<Long> wireBudgets = new LinkedBlockingQueue<>();
    private volatile int sessionDelayMillis;
    private Server server;

    @BeforeEach
    void start() throws Exception {
        server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                .addService(new SpannerGrpc.SpannerImplBase() {
                    @Override public void batchCreateSessions(BatchCreateSessionsRequest req, StreamObserver<BatchCreateSessionsResponse> out) {
                        var result = BatchCreateSessionsResponse.newBuilder();
                        for (int i = 0; i < req.getSessionCount(); i++) result.addSession(session(req.getDatabase()));
                        replies.schedule(() -> finish(out, result.build()), sessionDelayMillis, TimeUnit.MILLISECONDS);
                    }
                    @Override public void createSession(CreateSessionRequest req, StreamObserver<Session> out) {
                        replies.schedule(() -> finish(out, session(req.getDatabase())), sessionDelayMillis, TimeUnit.MILLISECONDS);
                    }
                    @Override public void deleteSession(DeleteSessionRequest req, StreamObserver<Empty> out) {
                        finish(out, Empty.getDefaultInstance());
                    }
                    @Override public void beginTransaction(BeginTransactionRequest req, StreamObserver<Transaction> out) {
                        finish(out, Transaction.newBuilder().setId(ByteString.copyFromUtf8("tx")).build());
                    }
                    @Override public void rollback(RollbackRequest req, StreamObserver<Empty> out) {
                        finish(out, Empty.getDefaultInstance());
                    }
                    @Override public void executeStreamingSql(ExecuteSqlRequest req, StreamObserver<PartialResultSet> out) {
                        var type = StructType.newBuilder().addFields(StructType.Field.newBuilder().setName("name")
                                .setType(Type.newBuilder().setCode(TypeCode.STRING)));
                        out.onNext(PartialResultSet.newBuilder().setMetadata(ResultSetMetadata.newBuilder().setRowType(type)).build());
                        var row = Value.newBuilder().setStringValue("value");
                        var data = PartialResultSet.newBuilder().addValues(row);
                        if (firstPage) data.addValues(row);
                        delayed(out, data.build());
                    }
                    @Override public void commit(CommitRequest req, StreamObserver<CommitResponse> out) {
                        delayed(out, CommitResponse.newBuilder().setCommitTimestamp(Timestamp.getDefaultInstance()).build());
                    }
                }).build().start();
    }

    private Session session(String db) {
        return Session.newBuilder().setName(db + "/sessions/" + sessionIds.incrementAndGet()).build();
    }

    private static <T> void finish(StreamObserver<T> out, T result) {
        out.onNext(result);
        out.onCompleted();
    }

    private <T> void delayed(StreamObserver<T> out, T response) {
        Context context = Context.current();
        wireBudgets.add(context.getDeadline() == null ? Long.MAX_VALUE :
                context.getDeadline().timeRemaining(TimeUnit.MILLISECONDS));
        Reply reply = nextReply();
        replies.schedule(() -> {
            if (context.isCancelled()) return;
            if (reply.retry()) {
                var retry = RetryInfo.newBuilder().setRetryDelay(com.google.protobuf.Duration.newBuilder().setNanos(1_000_000));
                out.onError(StatusProto.toStatusRuntimeException(com.google.rpc.Status.newBuilder()
                        .setCode(Status.Code.ABORTED.value()).addDetails(Any.pack(retry.build())).build()));
            } else {
                finish(out, response);
            }
        }, reply.delayMillis(), TimeUnit.MILLISECONDS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "read"})
    void sessionAcquisitionCannotOutliveTheCallBudget(String operation) throws Exception {
        sessionDelayMillis = 1500;
        try (var client = open(OperationOptions.defaults())) {
            var options = OperationOptions.withTimeout(SHORT);
            var failure = timeout(client, operation, SHORT, () -> {
                if (operation.equals("create")) client.create(ADDRESS, KEY, DOC, options);
                else client.read(ADDRESS, KEY, options);
            });
            assertNull(failure.diagnostics().statusCode(), "no data RPC was sent");
            assertNotNull(client.read(ADDRESS, KEY, LONG).result());
            assertEquals(1, attempts.get(), "only the subsequent read may reach the data transport");
        }
    }

    @Test
    void streamedReadCarriesThePortableDeadlineToTheGrpcServer() throws Exception {
        try (var client = open(OperationOptions.defaults())) {
            client.read(ADDRESS, KEY);
            wireBudgets.clear();
            delayMillis = 1500;
            timeout(client, "read", SHORT, () -> client.read(ADDRESS, KEY, OperationOptions.withTimeout(SHORT)));
            Long remaining = wireBudgets.poll(1, TimeUnit.SECONDS);
            assertNotNull(remaining);
            assertTrue(remaining <= SHORT.toMillis() + 10, "gRPC received " + remaining + " ms");
        }
    }

    @Override void retriedCall(MulticloudDbClient client, OperationOptions options) {
        client.create(ADDRESS, KEY, DOC, options);
    }

    @Override String retriedOperation() { return OperationNames.CREATE; }

    @Override @Test
    void nativeRetryUsesWhatRemainsOfTheOriginalBudget() throws Exception {
        super.nativeRetryUsesWhatRemainsOfTheOriginalBudget();
        wireBudgets.remove(); // warm-up
        long first = wireBudgets.remove();
        long second = wireBudgets.remove();
        assertTrue(second < first - 200, "commit RPC budgets: " + first + " then " + second);
    }

    @AfterEach
    void stop() throws Exception {
        replies.shutdownNow();
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Override
    MulticloudDbClient open(OperationOptions defaults) {
        return MulticloudDbClientFactory.create(MulticloudDbClientConfig.builder().provider(ProviderId.SPANNER)
                .connection("projectId", "test").connection("instanceId", "instance").connection("databaseId", "db")
                .connection("emulatorHost", "127.0.0.1:" + server.getPort()).defaultOptions(defaults).build());
    }
}
