package com.sync.core.vlm;

/** Produces a location candidate without performing any device action. */
public interface VlmProvider {

    VlmLocateResult locate(VlmLocateRequest request);
}
