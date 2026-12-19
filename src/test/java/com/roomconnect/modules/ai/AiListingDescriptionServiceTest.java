package com.roomconnect.modules.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomconnect.dto.GenerateListingDescriptionRequest;
import com.roomconnect.dto.GenerateListingDescriptionResponse;
import com.roomconnect.models.AcType;
import com.roomconnect.models.Category;
import com.roomconnect.models.Listing;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.services.AiGuardrailService;
import com.roomconnect.services.AiListingDescriptionService;
import com.roomconnect.services.AiRateLimiterService;
import com.roomconnect.shared.config.AiProperties;
import com.roomconnect.shared.exception.AppException;
import com.roomconnect.shared.exception.ForbiddenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class AiListingDescriptionServiceTest {

    @Mock
    private ListingRepository listingRepository;

    private MockRestServiceServer server;
    private AiProperties properties;
    private AiListingDescriptionService service;
    private UUID ownerId;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        properties = new AiProperties();
        properties.setEnabled(true);
        properties.setApiUrl("https://api.openai.com/v1/chat/completions");
        properties.setApiKey("test-api-key");
        properties.setModel("gpt-4o-mini");
        properties.setRateLimitPerHour(2);
        properties.setMaxOutputLength(1200);

        AiRateLimiterService rateLimiterService = new AiRateLimiterService(properties);
        AiGuardrailService guardrailService = new AiGuardrailService(properties);
        service = new AiListingDescriptionService(
                properties,
                builder.build(),
                rateLimiterService,
                guardrailService,
                listingRepository,
                new ObjectMapper()
        );
        ownerId = UUID.randomUUID();
    }

    @Test
    void generateDescription_whenDisabled_throwsServiceUnavailable() {
        properties.setEnabled(false);

        AppException ex = assertThrows(AppException.class,
                () -> service.generateDescription(ownerId, validRequest()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatus());
        server.verify();
    }

    @Test
    void generateDescription_whenListingOwnedByAnotherUser_throwsForbidden() {
        UUID listingId = UUID.randomUUID();
        GenerateListingDescriptionRequest req = validRequest();
        req.setListingId(listingId);

        Listing otherOwnersListing = Listing.builder()
                .id(listingId)
                .ownerId(UUID.randomUUID())
                .build();
        when(listingRepository.findById(listingId)).thenReturn(Optional.of(otherOwnersListing));

        assertThrows(ForbiddenException.class, () -> service.generateDescription(ownerId, req));
        server.verify();
    }

    @Test
    void generateDescription_happyPath_returnsSanitizedDescriptionAndHighlights() {
        server.expect(once(), requestTo("https://api.openai.com/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-api-key"))
                .andExpect(content().string(containsString("Sector 62, Noida")))
                .andRespond(withSuccess("""
                        {
                          "choices": [
                            {
                              "message": {
                                "role": "assistant",
                                "content": "{\\"description\\":\\"Well-ventilated AC PG room near Sector 62, Noida with high-speed WiFi and a 30-day notice period.\\",\\"highlights\\":[\\"AC room with attached bathroom\\",\\"High-speed WiFi included\\",\\"30-day notice period\\"]}"
                              }
                            }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        GenerateListingDescriptionResponse res = service.generateDescription(ownerId, validRequest());

        assertTrue(res.description().contains("Sector 62, Noida"));
        assertEquals(3, res.highlights().size());
        assertTrue(res.formattedDescription().contains("Highlights:"));
        assertEquals("gpt-4o-mini", res.model());
        server.verify();
    }

    @Test
    void generateDescription_whenRateLimitExceeded_throwsTooManyRequests() {
        String okBody = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "{\\"description\\":\\"Clean PG room in Noida.\\",\\"highlights\\":[\\"WiFi\\",\\"AC\\",\\"30-day notice\\"]}"
                      }
                    }
                  ]
                }
                """;
        server.expect(once(), requestTo("https://api.openai.com/v1/chat/completions"))
                .andRespond(withSuccess(okBody, MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://api.openai.com/v1/chat/completions"))
                .andRespond(withSuccess(okBody, MediaType.APPLICATION_JSON));

        service.generateDescription(ownerId, validRequest());
        service.generateDescription(ownerId, validRequest());

        AppException ex = assertThrows(AppException.class,
                () -> service.generateDescription(ownerId, validRequest()));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatus());
        server.verify();
    }

    @Test
    void generateDescription_whenTimeout_throwsGatewayTimeout() {
        server.expect(once(), requestTo("https://api.openai.com/v1/chat/completions"))
                .andRespond(req -> {
                    throw new ResourceAccessException("Read timed out");
                });

        AppException ex = assertThrows(AppException.class,
                () -> service.generateDescription(ownerId, validRequest()));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, ex.getStatus());
        server.verify();
    }

    @Test
    void generateDescription_whenUpstream500_throwsBadGateway() {
        server.expect(once(), requestTo("https://api.openai.com/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        AppException ex = assertThrows(AppException.class,
                () -> service.generateDescription(ownerId, validRequest()));
        assertEquals(HttpStatus.BAD_GATEWAY, ex.getStatus());
        server.verify();
    }

    private GenerateListingDescriptionRequest validRequest() {
        GenerateListingDescriptionRequest req = new GenerateListingDescriptionRequest();
        req.setTitle("Sunny AC Room");
        req.setCategory(Category.PG);
        req.setRentAmount(BigDecimal.valueOf(12000));
        req.setDepositAmount(BigDecimal.valueOf(24000));
        req.setNoticePeriodDays(30);
        req.setAc(AcType.AC);
        req.setWifi(true);
        req.setAddressText("Sector 62, Noida");
        return req;
    }
}
