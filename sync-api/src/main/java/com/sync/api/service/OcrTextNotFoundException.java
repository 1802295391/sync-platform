package com.sync.api.service;

public class OcrTextNotFoundException extends RuntimeException {
    public OcrTextNotFoundException(String message) {
        super(message);
    }
}
