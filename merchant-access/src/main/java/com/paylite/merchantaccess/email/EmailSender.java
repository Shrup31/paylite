package com.paylite.merchantaccess.email;

public interface EmailSender {

    void send(

            String recipient,

            String subject,

            String body
    );
}