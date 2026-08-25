package com.freedom.taskall_v2.common.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

class BedrockClientConfigTest {

    @Test
    void bedrockRuntimeClientBeanIsCreated() {
        BedrockClientConfig config = new BedrockClientConfig();
        BedrockRuntimeClient client = config.bedrockRuntimeClient();
        assertNotNull(client);
        client.close();
    }
}
