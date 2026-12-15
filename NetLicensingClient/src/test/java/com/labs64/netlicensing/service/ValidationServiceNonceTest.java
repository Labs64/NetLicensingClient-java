package com.labs64.netlicensing.service;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class ValidationServiceNonceTest {

    @Test
    public void generatesA128BitHexNonce() {
        assertTrue(ValidationService.newNonce().matches("[0-9a-f]{32}"));
    }

    @Test
    public void generatesADifferentNonceForEveryRequest() {
        assertNotEquals(ValidationService.newNonce(), ValidationService.newNonce());
    }
}
