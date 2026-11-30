package com.ruoyi.knowledge.clientpreference;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** User identity is deliberately absent from this API. */
public final class ClientPreferenceModels {
    private ClientPreferenceModels() { }
    public record View(String subject, String textbookVersion, String grade, String term, String rowVersion, long updatedAt) { }
    public record Update(@Size(max=40) String subject, @Size(max=40) String textbookVersion,
            @Size(max=4) String grade, @Size(max=10) String term,
            @NotBlank @Pattern(regexp="[0-9]{1,19}") String rowVersion) { }
    public static final class Row {
        public long userId, rowVersion, updatedAt;
        public String subject, textbookVersion, grade, term, workspacePreferencesJson;
    }
}
