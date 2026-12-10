package com.recallcode.analysis;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name="app.ai.enabled",havingValue="true")
public class AiConfiguration {
    @Bean ChatClient recallCodeChatClient(ChatClient.Builder builder) { return builder.build(); }
}
