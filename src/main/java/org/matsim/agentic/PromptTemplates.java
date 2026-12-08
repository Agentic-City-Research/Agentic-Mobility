package org.matsim.agentic;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

final class PromptTemplates {
    private PromptTemplates() {
    }

    static String load(String name) {
        String path = "/prompts/" + name;
        try (var input = PromptTemplates.class.getResourceAsStream(path)) {
            if (input == null) {
                throw new IllegalStateException("Missing prompt template: " + path);
            }
            // Preserve the text blocks' LF endings across Windows checkouts.
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException error) {
            throw new UncheckedIOException("Could not read prompt template: " + path, error);
        }
    }
}
