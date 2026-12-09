// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.dynamo;

import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.AwsServiceClientConfiguration;
import software.amazon.awssdk.core.SdkServiceClientConfiguration;
import software.amazon.awssdk.core.exception.SdkClientException;

final class DynamoDefaultCredentialsProvider implements AwsCredentialsProvider, AutoCloseable {
    private final DefaultCredentialsProvider delegate;

    private DynamoDefaultCredentialsProvider(DefaultCredentialsProvider delegate) {
        this.delegate = delegate;
    }

    static void wrapDefaultChain(SdkServiceClientConfiguration.Builder config) {
        // Keep the AWS client's resolved profile, credentials cache and lifecycle.
        if (config instanceof AwsServiceClientConfiguration.Builder aws
                && aws.credentialsProvider() instanceof DefaultCredentialsProvider chain) {
            aws.credentialsProvider(new DynamoDefaultCredentialsProvider(chain));
        }
    }

    @Override
    public AwsCredentials resolveCredentials() {
        try {
            return delegate.resolveCredentials();
        } catch (SdkClientException e) {
            // The default chain can fail without a typed cause. AWS may rebuild the
            // outer exception after an attempt, so mark the origin in the cause chain.
            throw e.toBuilder().cause(new ResolutionFailure(e)).build();
        }
    }

    @Override
    public void close() {
        delegate.close();
    }

    static final class ResolutionFailure extends RuntimeException {
        private ResolutionFailure(SdkClientException cause) {
            super(cause);
        }
    }
}
