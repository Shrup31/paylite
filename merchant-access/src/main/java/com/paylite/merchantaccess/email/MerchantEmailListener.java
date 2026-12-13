package com.paylite.merchantaccess.email;

import com.paylite.merchantaccess.event.MerchantRegisteredEvent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;

import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class MerchantEmailListener {

    private static final Logger logger =
            LoggerFactory.getLogger(
                    MerchantEmailListener.class
            );

    private final EmailSender emailSender;


    public MerchantEmailListener(
            EmailSender emailSender
    ) {

        this.emailSender = emailSender;
    }


    @TransactionalEventListener(
            phase = TransactionPhase.AFTER_COMMIT
    )
    public void onMerchantRegistered(
            MerchantRegisteredEvent event
    ) {

        String subject = "Welcome to PayLite";

        String body =
                "Your merchant account has been registered. "
                        + "Your account is currently PENDING and "
                        + "requires platform administrator approval.";


        try {

            emailSender.send(

                    event.adminEmail(),

                    subject,

                    body
            );

        } catch (RuntimeException exception) {

            logger.error(

                    "Welcome email operation failed for merchantId={}",

                    event.merchantId()
            );
        }
    }
}