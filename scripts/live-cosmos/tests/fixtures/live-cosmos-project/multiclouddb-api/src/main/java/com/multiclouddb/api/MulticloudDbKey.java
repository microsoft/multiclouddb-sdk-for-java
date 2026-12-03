package com.multiclouddb.api;
public record MulticloudDbKey(String partitionKey) {
 public static MulticloudDbKey of(String partitionKey) { return new MulticloudDbKey(partitionKey); }
}
