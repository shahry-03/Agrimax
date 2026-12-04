package com.agrimax.fintech.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TransactionSerializationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serializesTransactionWithoutTouchingWalletAssociation() throws Exception {
        Wallet uninitializedLikeWallet = new Wallet() {
            @Override
            public BigDecimal getBalance() {
                throw new IllegalStateException("Lazy proxy must not be accessed during serialization");
            }
        };

        Transaction tx = Transaction.builder()
                .id(UUID.randomUUID())
                .wallet(uninitializedLikeWallet)
                .type("CREDIT")
                .amount(new BigDecimal("50000.00"))
                .description("Dev top-up")
                .status("COMPLETED")
                .build();

        String json = objectMapper.writeValueAsString(tx);
        JsonNode node = objectMapper.readTree(json);

        assertFalse(node.has("wallet"), "wallet association must be @JsonIgnore");
        assertEquals("CREDIT", node.get("type").asText());
        assertEquals(0, new BigDecimal("50000.00").compareTo(new BigDecimal(node.get("amount").asText())));
        assertEquals("Dev top-up", node.get("description").asText());
        assertEquals("COMPLETED", node.get("status").asText());
    }
}
