package com.paylite.merchantaccess.mapper;

import com.paylite.merchantaccess.dto.response.MerchantRegistrationResponse;

import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.User;

import org.springframework.stereotype.Component;

@Component
public class MerchantMapper {

    public MerchantRegistrationResponse toRegistrationResponse(
            Merchant merchant,
            User admin
    ) {

        return new MerchantRegistrationResponse(

                merchant.getId(),

                admin.getId(),

                merchant.getName(),

                merchant.getEmail(),

                merchant.getStatus(),

                merchant.getCreatedAt()
        );
    }
}