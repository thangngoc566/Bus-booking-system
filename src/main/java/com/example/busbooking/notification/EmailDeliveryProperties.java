package com.example.busbooking.notification;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "busbooking.email")
public class EmailDeliveryProperties {
    private String deliveryMode = "sync";
    private String streamKey = "busbooking:stream:email-otp";
    private String dlqStreamKey = "busbooking:stream:email-otp:dlq";
    private String consumerGroup = "email-otp-workers";
    private String consumerName = "worker-1";
    private int maxDeliveryAttempts = 3;
    private long pollIntervalMs = 200;
    private int batchSize = 20;
    private int maxRatePerSecond = 20;

    public String getDeliveryMode() { return deliveryMode; }
    public void setDeliveryMode(String deliveryMode) { this.deliveryMode = deliveryMode; }
    public String getStreamKey() { return streamKey; }
    public void setStreamKey(String streamKey) { this.streamKey = streamKey; }
    public String getDlqStreamKey() { return dlqStreamKey; }
    public void setDlqStreamKey(String dlqStreamKey) { this.dlqStreamKey = dlqStreamKey; }
    public String getConsumerGroup() { return consumerGroup; }
    public void setConsumerGroup(String consumerGroup) { this.consumerGroup = consumerGroup; }
    public String getConsumerName() { return consumerName; }
    public void setConsumerName(String consumerName) { this.consumerName = consumerName; }
    public int getMaxDeliveryAttempts() { return maxDeliveryAttempts; }
    public void setMaxDeliveryAttempts(int maxDeliveryAttempts) { this.maxDeliveryAttempts = maxDeliveryAttempts; }
    public long getPollIntervalMs() { return pollIntervalMs; }
    public void setPollIntervalMs(long pollIntervalMs) { this.pollIntervalMs = pollIntervalMs; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public int getMaxRatePerSecond() { return maxRatePerSecond; }
    public void setMaxRatePerSecond(int maxRatePerSecond) { this.maxRatePerSecond = maxRatePerSecond; }
}
