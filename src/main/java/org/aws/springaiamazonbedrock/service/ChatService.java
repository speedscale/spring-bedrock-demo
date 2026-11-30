package org.aws.springaiamazonbedrock.service;

import java.util.ArrayList;

import org.aws.springaiamazonbedrock.model.ChatRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;

@Service
public class ChatService {
    private final ChatModel chatModel;

    public ChatService(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    public String chat(ChatRequest request) {
        String instruction = "You are a helpful support assistant. Give concise answers.";
        if (request.turns() != null) {
            instruction += " Give one next step or ask one focused question. Use at most two short sentences and plain text. Account for what the customer already tried.";
        }
        return complete(instruction, request);
    }

    public String summarize(ChatRequest request) {
        return complete("Summarize the support ticket for an agent. Include the issue and any actions already taken. Keep it concise.", request);
    }

    private String complete(String systemInstruction, ChatRequest request) {
        var messages = new ArrayList<Message>();
        messages.add(new SystemMessage(systemInstruction));
        if (request.turns() != null) {
            for (var turn : request.turns()) {
                messages.add(new UserMessage(turn.user()));
                messages.add(new AssistantMessage(turn.assistant()));
            }
        }
        messages.add(new UserMessage(request.prompt()));
        try {
            var prompt = request.turns() == null ? new Prompt(messages)
                    : new Prompt(messages, ChatOptions.builder().maxTokens(2048).build());
            var result = chatModel.call(prompt);
            if (result == null || result.getResult() == null || result.getResult().getOutput() == null) {
                throw new IllegalStateException("Bedrock returned no message");
            }
            if ("max_tokens".equalsIgnoreCase(result.getResult().getMetadata().getFinishReason())) {
                throw new IllegalStateException("Bedrock reached its output limit");
            }
            String text = result.getResult().getOutput().getText();
            if (text == null || text.isBlank()) {
                throw new IllegalStateException("Bedrock returned no text");
            }
            return text;
        } catch (RuntimeException exception) {
            throw new BedrockUnavailableException(exception);
        }
    }
}
