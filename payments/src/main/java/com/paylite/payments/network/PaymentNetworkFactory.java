package com.paylite.payments.network;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;


//  Resolves payment network implementations by payment method.
@Component
public class PaymentNetworkFactory {

    private final Map<String, PaymentNetwork> networks;

    public PaymentNetworkFactory(List<PaymentNetwork> paymentNetworks) {

        Map<String, PaymentNetwork> registry = new HashMap<>();

        // Register all available payment network implementations.
        for (PaymentNetwork network : paymentNetworks) {

            String method = network.getSupportedMethod();

            // Prevent multiple implementations for the same method.
            if (registry.putIfAbsent(method, network) != null) {
                throw new IllegalStateException(
                        "Duplicate payment network for method: " + method
                );
            }
        }

        // Prevent modifications after initialization.
        this.networks = Map.copyOf(registry);
    }

     // Returns the network supporting the specified payment method.

    public PaymentNetwork getNetwork(String method) {

        PaymentNetwork network = networks.get(method);

        if (network == null) {
            throw new IllegalArgumentException(
                    "Unsupported payment method: " + method
            );
        }

        return network;
    }
}