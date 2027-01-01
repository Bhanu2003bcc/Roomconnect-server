package com.roomconnect.shared.config;

import com.roomconnect.models.Conversation;
import com.roomconnect.repositories.ConversationRepository;
import com.roomconnect.services.JwtService;
import org.junit.jupiter.api.Test;

import java.security.Principal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WebSocketSubscriptionTest {

    @Test
    void onlyOwnTopicsAreAllowed() {
        ConversationRepository repository = mock(ConversationRepository.class);
        WebSocketConfig config = new WebSocketConfig(mock(JwtService.class), repository);

        UUID owner = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        when(repository.findById(conversationId)).thenReturn(Optional.of(
                Conversation.builder().ownerId(owner).visitorId(UUID.randomUUID()).build()));

        Principal participant = owner::toString;
        String strangerId = UUID.randomUUID().toString();
        Principal stranger = () -> strangerId;
        String topic = "/topic/conversation/" + conversationId;

        assertTrue(config.canSubscribe(participant, topic));
        assertTrue(config.canSubscribe(participant, "/topic/notifications/" + owner));
        assertFalse(config.canSubscribe(stranger, topic));
        assertFalse(config.canSubscribe(stranger, "/topic/notifications/" + owner));
        assertFalse(config.canSubscribe(null, topic));
        assertFalse(config.canSubscribe(participant, "/topic/**"));
        assertFalse(config.canSubscribe(participant, "/topic/conversation/*"));
    }
}
