package org.aws.springaiamazonbedrock.service;

import java.util.ArrayList;

import org.aws.springaiamazonbedrock.model.ChatRequest;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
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
        if (!request.turns().isEmpty()) {
            instruction += " Use the conversation so far. If a step failed, ask a focused question or suggest a different step.";
        }
        return complete(instruction, request);
    }

    public String summarize(ChatRequest request) {
        return complete("Summarize the support ticket for an agent. Include the issue and any actions already taken. Keep it concise.", request);
    }

    private String complete(String systemInstruction, ChatRequest request) {
        var messages = new ArrayList<Message>();
        messages.add(new SystemMessage(systemInstruction));
        for (var turn : request.turns()) {
            messages.add(new UserMessage(turn.user()));
            messages.add(new AssistantMessage(turn.assistant()));
        }
        messages.add(new UserMessage(request.prompt()));
        try {
            var result = chatModel.call(new Prompt(messages));
            if (result == null || result.getResult() == null || result.getResult().getOutput() == null) {
                throw new IllegalStateException("Bedrock returned no message");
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
