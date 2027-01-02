package devpilot.backend.services.ai;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import devpilot.backend.dto.ChatMessageResponse;
import devpilot.backend.dto.CitationDto;
import devpilot.backend.entity.ChatMessage;
import devpilot.backend.entity.MessageRole;
import devpilot.backend.repository.ChatMessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Generation step: call OpenAI via Spring AI and stream tokens to the browser over SSE.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChatStreamHandler {

    private final ChatModel chatModel;
    private final ChatMessageRepository chatMessageRepository;
    private final CitationMapper citationMapper;

    public SseEmitter stream(
            UUID sessionId,
            ChatMessageResponse savedUserMessage,
            List<CitationDto> citations,
            String systemPrompt,
            String userPrompt) {

        SseEmitter emitter = new SseEmitter(RagSettings.STREAM_TIMEOUT_MS);
        StringBuilder fullReply = new StringBuilder();
        AtomicBoolean finished = new AtomicBoolean(false);

        emitter.onCompletion(() -> finished.set(true));
        emitter.onTimeout(() -> finished.set(true));
        emitter.onError(err -> finished.set(true));

        try {
            emitter.send(SseEmitter.event()
                    .name("user_message")
                    .data(savedUserMessage));

            ChatClient.builder(chatModel)
                    .build()
                    .prompt()
                    .system(systemPrompt)
                    .user(userPrompt)
                    .stream()
                    .content()
                    .subscribe(
                            token -> appendToken(emitter, finished, fullReply, token),
                            err -> failStream(emitter, finished, err),
                            () -> completeStream(emitter, finished, sessionId, fullReply, citations));
        } catch (Exception ex) {
            failStream(emitter, finished, ex);
        }

        return emitter;
    }

    private void appendToken(
            SseEmitter emitter,
            AtomicBoolean finished,
            StringBuilder fullReply,
            String token) {
        if (finished.get()) {
            return;
        }
        fullReply.append(token);
        try {
            emitter.send(SseEmitter.event()
                    .name("token")
                    .data(token, MediaType.APPLICATION_JSON));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to send SSE token", ex);
        }
    }

    private void completeStream(
            SseEmitter emitter,
            AtomicBoolean finished,
            UUID sessionId,
            StringBuilder fullReply,
            List<CitationDto> citations) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            ChatMessage assistant = chatMessageRepository.save(ChatMessage.builder()
                    .sessionId(sessionId)
                    .role(MessageRole.ASSISTANT)
                    .content(fullReply.toString())
                    .citations(citationMapper.toJson(citations))
                    .build());

            emitter.send(SseEmitter.event()
                    .name("assistant_message")
                    .data(toMessageResponse(assistant)));
            emitter.send(SseEmitter.event().name("done").data("[DONE]"));
            emitter.complete();
        } catch (Exception ex) {
            log.error("Failed to finalize chat stream", ex);
            emitter.complete();
        }
    }

    private void failStream(SseEmitter emitter, AtomicBoolean finished, Throwable err) {
        log.error("Chat stream error", err);
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        Throwable cause = err instanceof CompletionException && err.getCause() != null
                ? err.getCause()
                : err;
        String message = cause.getMessage() != null && !cause.getMessage().isBlank()
                ? cause.getMessage()
                : "Failed to generate response";
        try {
            emitter.send(SseEmitter.event()
                    .name("error")
                    .data(Map.of("message", message), MediaType.APPLICATION_JSON));
        } catch (Exception sendEx) {
            log.debug("Could not send SSE error event", sendEx);
        } finally {
            emitter.complete();
        }
    }

    private ChatMessageResponse toMessageResponse(ChatMessage message) {
        return new ChatMessageResponse(
                message.getId(),
                message.getRole(),
                message.getContent(),
                citationMapper.fromJson(message.getCitations()),
                message.getCreatedAt());
    }
}