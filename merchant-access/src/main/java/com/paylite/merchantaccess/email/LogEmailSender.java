package com.paylite.merchantaccess.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

@Component
public class LogEmailSender implements EmailSender {

    private static final Logger emailLogger =
            LoggerFactory.getLogger("paylite.email");


    @Override
    public void send(
            String recipient,
            String subject,
            String body
    ) {

        emailLogger.info(

                "TO={} | SUBJECT={} | BODY={}",

                sanitize(recipient),

                sanitize(subject),

                sanitize(body)
        );
    }


    private String sanitize(String value) {

        if (value == null) {
            return "";
        }

        return value.replaceAll(
                "[\\p{Cntrl}\\p{Zl}\\p{Zp}]",
                " "
        );
    }
}