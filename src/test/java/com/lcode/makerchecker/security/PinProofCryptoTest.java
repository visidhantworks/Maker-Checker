package com.lcode.makerchecker.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PinProofCryptoTest {
    @Test void matchesRfc7677PublishedVector() {
        String nonce = "rOprNGfwEbeRWgbNEkqO%hvYDpWUa2RaTCAfuxFIlj)hNlF$k0";
        String message = "n=user,r=rOprNGfwEbeRWgbNEkqO,r=" + nonce
                + ",s=W22ZaJ0SNY7soEsUEjb6gQ==,i=4096,c=biws,r=" + nonce;
        byte[] salted = PinProofCrypto.derive("pencil".toCharArray(), PinProofCrypto.decode("W22ZaJ0SNY7soEsUEjb6gQ=="), 4096);
        String stored = PinProofCrypto.encode(PinProofCrypto.hash(PinProofCrypto.hmac(salted, "Client Key")));
        assertTrue(PinProofCrypto.verify("dHzbZapWIk4jUhN+Ute9ytag9zjfMHgsqmmiz7AndVQ=", stored, message));
        assertEquals("6rriTRBi23WpRR/wtup+mMhUZUn/dB5nLTJRsjl95G4=",
                PinProofCrypto.encode(PinProofCrypto.hmac(PinProofCrypto.hmac(salted, "Server Key"), message)));
        assertFalse(PinProofCrypto.verify("dHzbZapWIk4jUhN+Ute9ytag9zjfMHgsqmmiz7AndVQ=", stored, message + "changed"));
        assertFalse(PinProofCrypto.verify("invalid", stored, message));
    }
}
