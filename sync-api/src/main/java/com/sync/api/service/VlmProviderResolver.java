package com.sync.api.service;

import com.sync.core.vlm.VlmProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Resolves a provider by its stable configured id without creating single-bean ambiguity. */
@Component
public class VlmProviderResolver {
    private final Map<String, VlmProvider> providers;

    public VlmProviderResolver(Map<String, VlmProvider> providers) {
        this.providers = new LinkedHashMap<>(providers);
    }

    public Optional<VlmProvider> resolve(String providerId) {
        return Optional.ofNullable(providers.get(providerId));
    }
}
