package org.aws.springaiamazonbedrock.model;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ChatRequest(@NotBlank @Size(max = 4000) String prompt,
                          @Size(max = 20) List<@NotNull @Valid Turn> turns) {
    public ChatRequest {
        turns = turns == null ? List.of() : turns;
    }

    public record Turn(@NotBlank @Size(max = 4000) String user,
                       @NotBlank @Size(max = 8000) String assistant) {}
}
