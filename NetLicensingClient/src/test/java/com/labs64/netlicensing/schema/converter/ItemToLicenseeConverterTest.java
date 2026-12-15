package com.labs64.netlicensing.schema.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import com.labs64.netlicensing.domain.Constants;
import com.labs64.netlicensing.domain.entity.Licensee;
import com.labs64.netlicensing.schema.context.Item;
import com.labs64.netlicensing.schema.context.Property;

public class ItemToLicenseeConverterTest {

    @Test
    public void nonceIsNotReadAsCustomProperty() throws Exception {
        final Item item = new Item();
        item.setType("Licensee");
        item.getProperty().add(new Property("I-001", Constants.NUMBER));
        item.getProperty().add(new Property("P-001", Constants.Product.PRODUCT_NUMBER));
        item.getProperty().add(new Property("request-nonce", Constants.Validation.NONCE));
        item.getProperty().add(new Property("custom-value", "customProperty"));

        final Licensee licensee = new ItemToLicenseeConverter().convert(item);
        assertFalse(licensee.getProperties().containsKey(Constants.Validation.NONCE));
        assertEquals("custom-value", licensee.getProperties().get("customProperty"));
    }
}
