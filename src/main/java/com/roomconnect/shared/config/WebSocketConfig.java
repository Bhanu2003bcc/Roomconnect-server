package com.roomconnect.shared.config;

import com.roomconnect.repositories.ConversationRepository;
import com.roomconnect.services.JwtService;
import com.roomconnect.shared.exception.ForbiddenException;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@Slf4j
@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final String CONVERSATION_TOPIC = "/topic/conversation/";
    private static final String NOTIFICATION_TOPIC = "/topic/notifications/";

    private final JwtService jwtService;
    private final ConversationRepository conversationRepository;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*"); // wildcard matches SecurityConfig
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
                    List<String> authorization = accessor.getNativeHeader("Authorization");
                    if (authorization != null && !authorization.isEmpty()) {
                        String authHeader = authorization.get(0);
                        if (authHeader.startsWith("Bearer ")) {
                            String token = authHeader.substring(7);
                            try {
                                if (jwtService.isTokenValid(token)) {
                                    Claims claims = jwtService.extractAllClaims(token);
                                    String userId = claims.getSubject();
                                    log.info("WebSocket CONNECT authenticated user: {}", userId);
                                    accessor.setUser(new UserPrincipal(userId));
                                } else {
                                    log.warn("Invalid WebSocket CONNECT token.");
                                }
                            } catch (Exception e) {
                                log.error("WebSocket JWT validation error", e);
                            }
                        }
                    }
                }
                if (accessor != null && StompCommand.SUBSCRIBE.equals(accessor.getCommand())
                        && !canSubscribe(accessor.getUser(), accessor.getDestination())) {
                    throw new ForbiddenException("Not allowed to subscribe to this destination");
                }
                // Clients may only send to application handlers, never straight to a broker topic.
                if (accessor != null && StompCommand.SEND.equals(accessor.getCommand())
                        && (accessor.getDestination() == null || !accessor.getDestination().startsWith("/app/"))) {
                    throw new ForbiddenException("Not allowed to send to this destination");
                }
                return message;
            }
        });
    }

    /** Deny by default: the broker accepts wildcard patterns, so only exact topics are allowed. */
    boolean canSubscribe(Principal user, String destination) {
        if (user == null || destination == null) {
            return false;
        }
        UUID userId = UUID.fromString(user.getName());
        if (destination.equals(NOTIFICATION_TOPIC + userId)) {
            return true;
        }
        if (!destination.startsWith(CONVERSATION_TOPIC)) {
            return false;
        }
        UUID conversationId;
        try {
            conversationId = UUID.fromString(destination.substring(CONVERSATION_TOPIC.length()));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return conversationRepository.findById(conversationId)
                .map(c -> userId.equals(c.getOwnerId()) || userId.equals(c.getVisitorId()))
                .orElse(false);
    }

    private static class UserPrincipal implements Principal {
        private final String name;
        public UserPrincipal(String name) {
            this.name = name;
        }
        @Override
        public String getName() {
            return name;
        }
    }
}
