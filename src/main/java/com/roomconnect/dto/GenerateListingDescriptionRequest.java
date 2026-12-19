package com.roomconnect.dto;

import com.roomconnect.models.*;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.UUID;

/**
 * Request payload for AI-assisted listing description and highlights generation.
 * Only allowlisted property attributes are accepted; no user PII is permitted.
 */
@Getter
@Setter
public class GenerateListingDescriptionRequest {

    /** Optional listing ID when editing an existing listing; ownership is verified server-side. */
    private UUID listingId;

    @NotBlank(message = "Listing title is required")
    @Size(max = 120, message = "Title must not exceed 120 characters")
    private String title;

    @NotNull(message = "Category is required")
    private Category category;

    @NotNull(message = "Rent amount is required")
    @Positive(message = "Rent amount must be positive")
    private BigDecimal rentAmount;

    @PositiveOrZero(message = "Deposit amount cannot be negative")
    private BigDecimal depositAmount;

    @Min(value = 0, message = "Notice period cannot be negative")
    @Max(value = 365, message = "Notice period cannot exceed 365 days")
    private Integer noticePeriodDays;

    private BathroomType bathroomType;

    @Size(max = 80, message = "Furnishing must not exceed 80 characters")
    private String furnishing;

    private GenderPreference genderPreference = GenderPreference.any;

    private boolean foodIncluded = false;

    private FoodType foodType;

    private LocalTime curfewTime;

    private AcType ac;

    private boolean wifi = false;
    private boolean parking = false;
    private boolean laundry = false;

    @NotBlank(message = "Address is required")
    @Size(max = 200, message = "Address must not exceed 200 characters")
    private String addressText;
}
