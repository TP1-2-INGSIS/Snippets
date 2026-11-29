package com.ingsis.snippets.snippet.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Body de {@code POST /snippets} (US 1, 3): nombre, descripción, lenguaje y versión son
 * obligatorios.
 */
public record CreateSnippetRequest(
    @NotBlank String name,
    @NotBlank String description,
    @NotBlank String language,
    @NotBlank String version,
    @NotBlank String content) {}
