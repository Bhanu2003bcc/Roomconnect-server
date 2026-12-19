package com.roomconnect.dto;

import java.util.List;

/**
 * Sanitized AI-generated property description and highlights.
 */
public record GenerateListingDescriptionResponse(
        String description,
        List<String> highlights,
        String formattedDescription,
        String model
) {
}
