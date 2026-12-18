package com.cartati.switching.routing;

/** CFL-48 : corps de soumission OTP relayé par le switch (A -> B -> C). L'OTP n'est jamais journalisé. */
public record OtpSubmission(String otp) {

    @Override
    public String toString() {
        return "OtpSubmission[otp redacted]";
    }
}
